package com.neuralarc.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Circuit breaker for OpenAI calls when the account is out of credit.
 *
 * <p>Once OpenAI answers {@code insufficient_quota}, every further call with the same API key fails
 * the same way until someone adds billing, so sending them only adds failed requests and log noise on
 * every scan. The breaker opens on that answer and refuses calls locally for {@link #COOL_DOWN}. After
 * that it lets a single probe call through (half-open): success closes the breaker, another
 * out-of-credit answer reopens it for a fresh cool-down, and any other failure (timeout, network)
 * says nothing about credit, so the next call may probe again.
 *
 * <p>Providers are created per scan and per panel, so one breaker is shared by the whole app
 * ({@link #shared()}). It is keyed by a SHA-256 fingerprint of the API key, never the key itself, so a
 * new key is not blocked by the old key's empty account. Testing the OpenAI connection in Settings
 * {@linkplain #reset() resets} it, which is the operator's way to say "I added credit, try now".
 * State is in memory only: after a restart the first call probes again, which costs one refused call.
 */
public final class OpenAiCreditBreaker {
    /** How long calls are refused locally before one probe is allowed through. */
    public static final Duration COOL_DOWN = Duration.ofMinutes(30);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a");
    private static final OpenAiCreditBreaker SHARED = new OpenAiCreditBreaker(Clock.systemDefaultZone(), COOL_DOWN);

    private final Clock clock;
    private final Duration coolDown;
    private String trippedFingerprint;
    private Instant openedAt;
    private boolean probeInFlight;

    OpenAiCreditBreaker(Clock clock, Duration coolDown) {
        this.clock = clock;
        this.coolDown = coolDown;
    }

    public static OpenAiCreditBreaker shared() {
        return SHARED;
    }

    /**
     * Lets a call through, or refuses it while the breaker is open for this key. In the half-open
     * state exactly one caller becomes the probe; the caller must then report the outcome with
     * {@link #recordSuccess}, {@link #recordOutOfCredit} or {@link #recordInconclusive}.
     */
    synchronized void beforeCall(String apiKey) throws AiQuotaExhaustedException {
        if (!isTrippedFor(apiKey)) {
            return;
        }
        Instant retryAt = openedAt.plus(coolDown);
        if (clock.instant().isBefore(retryAt)) {
            throw new AiQuotaExhaustedException(pausedMessage(retryAt));
        }
        if (probeInFlight) {
            throw new AiQuotaExhaustedException("OpenAI calls are paused: the account had no remaining credit, "
                    + "and a check is already in progress.");
        }
        probeInFlight = true;
    }

    /** OpenAI accepted a call with this key: there is credit, so the breaker closes. */
    synchronized void recordSuccess(String apiKey) {
        if (isTrippedFor(apiKey)) {
            clear();
        }
    }

    /** OpenAI reported this key's account out of credit: refuse calls for a fresh cool-down. */
    synchronized void recordOutOfCredit(String apiKey) {
        trippedFingerprint = fingerprint(apiKey);
        openedAt = clock.instant();
        probeInFlight = false;
    }

    /** The call failed for a reason unrelated to credit: release the probe slot, change nothing else. */
    synchronized void recordInconclusive(String apiKey) {
        if (isTrippedFor(apiKey)) {
            probeInFlight = false;
        }
    }

    /** Forgets any trip, so the next call goes to OpenAI. */
    public synchronized void reset() {
        clear();
    }

    /** When calls with this key will be tried again, if they are currently refused. */
    public synchronized Optional<Instant> pausedUntil(String apiKey) {
        if (!isTrippedFor(apiKey)) {
            return Optional.empty();
        }
        Instant retryAt = openedAt.plus(coolDown);
        return clock.instant().isBefore(retryAt) ? Optional.of(retryAt) : Optional.empty();
    }

    /** "Paused until 10:15 AM" for this key, in local time, when calls are refused. */
    public Optional<String> pausedUntilText(String apiKey) {
        return pausedUntil(apiKey).map(this::localTime);
    }

    String pausedMessage(Instant retryAt) {
        return "OpenAI calls are paused: the account has no remaining credit. NeuralArc will check again at "
                + localTime(retryAt) + ". Add billing at platform.openai.com, then click Test OpenAI Connection "
                + "in Settings to resume now, or switch AI provider.";
    }

    private String localTime(Instant instant) {
        ZoneId zone = clock.getZone();
        return TIME.format(instant.atZone(zone));
    }

    private boolean isTrippedFor(String apiKey) {
        return trippedFingerprint != null && trippedFingerprint.equals(fingerprint(apiKey));
    }

    private void clear() {
        trippedFingerprint = null;
        openedAt = null;
        probeInFlight = false;
    }

    static String fingerprint(String apiKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((apiKey == null ? "" : apiKey.strip()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
