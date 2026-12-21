package com.neuralarc.service;

import com.neuralarc.model.AiProviderType;
import com.neuralarc.model.AiRecommendationRequest;
import com.neuralarc.model.AiRecommendationSettings;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The OpenAI provider stops sending requests once the account is out of credit. */
class OpenAiRecommendationProviderCreditTest {
    private static final String QUOTA = "{\"error\":{\"message\":\"You exceeded your current quota.\","
            + "\"type\":\"insufficient_quota\",\"code\":\"insufficient_quota\"}}";
    private static final AiRecommendationSettings SETTINGS = new AiRecommendationSettings(
            AiProviderType.OPENAI, "", 0, "", Duration.ofSeconds(1), Duration.ofSeconds(1),
            "sk-test-credit", "gpt-test", Duration.ofSeconds(5));

    private final OpenAiCreditBreakerTest.MutableClock clock =
            new OpenAiCreditBreakerTest.MutableClock(Instant.parse("2026-12-21T15:00:00Z"));
    private final OpenAiCreditBreaker breaker = new OpenAiCreditBreaker(clock, OpenAiCreditBreaker.COOL_DOWN);
    private final FakeHttpClient http = new FakeHttpClient();
    private final OpenAiRecommendationProvider provider = new OpenAiRecommendationProvider(SETTINGS, http, breaker);

    @Test
    void outOfCreditOpensTheBreakerAndLaterCallsSendNothing() {
        http.respond(429, QUOTA);

        AiRecommendationException first = failure();
        assertTrue(first instanceof AiQuotaExhaustedException, first.toString());
        assertTrue(first.getMessage().contains("insufficient_quota"), first.getMessage());
        assertEquals(1, http.sent, "an empty account is not retried");

        AiRecommendationException second = failure();
        AiRecommendationException third = failure();
        assertTrue(second instanceof AiQuotaExhaustedException);
        assertTrue(third.getMessage().contains("paused"), third.getMessage());
        assertEquals(1, http.sent, "no request leaves the app while the breaker is open");
    }

    @Test
    void afterTheCoolDownAProbeIsSentAndOtherFailuresDoNotOpenTheBreaker() {
        http.respond(429, QUOTA);
        failure();
        clock.advance(OpenAiCreditBreaker.COOL_DOWN);

        http.respond(400, "{\"error\":{\"code\":\"invalid_request\",\"message\":\"bad\"}}");
        AiRecommendationException probe = failure();
        assertFalse(probe instanceof AiQuotaExhaustedException, probe.toString());
        assertEquals(2, http.sent, "the probe was sent");

        http.respond(400, "{\"error\":{\"code\":\"invalid_request\",\"message\":\"bad\"}}");
        failure();
        assertEquals(3, http.sent, "an unrelated failure leaves the breaker letting calls through");
    }

    @Test
    void theHealthCheckReportsThePauseWithoutCallingOpenAi() {
        http.respond(429, QUOTA);
        failure();

        var status = provider.healthCheck();

        assertFalse(status.healthy());
        assertTrue(status.statusText().startsWith("OpenAI: Out of Credit"), status.statusText());
        assertEquals(1, http.sent);
    }

    @Test
    void billingHardLimitAlsoOpensTheBreaker() {
        http.respond(400, "{\"error\":{\"code\":\"billing_hard_limit_reached\",\"message\":\"limit\"}}");
        assertTrue(failure() instanceof AiQuotaExhaustedException);
        assertTrue(breaker.pausedUntil(SETTINGS.openAiApiKey()).isPresent());
    }

    private AiRecommendationException failure() {
        try {
            provider.analyzeStock(request());
        } catch (AiRecommendationException ex) {
            return ex;
        }
        throw new AssertionError("expected the call to fail");
    }

    private static AiRecommendationRequest request() {
        return new AiRecommendationRequest("AAA", new BigDecimal("10"), Instant.parse("2026-12-21T15:00:00Z"),
                "Test", new AiRecommendationRequest.CurrentAnalysis("", BigDecimal.ONE, BigDecimal.TEN, "", "", ""), "");
    }

    /** Answers every request with the queued status and body; counts what was sent. */
    private static final class FakeHttpClient extends HttpClient {
        private final Deque<Map.Entry<Integer, String>> answers = new ArrayDeque<>();
        private int sent;

        void respond(int status, String body) {
            answers.add(Map.entry(status, body));
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
            sent++;
            Map.Entry<Integer, String> answer = answers.isEmpty() ? Map.entry(500, "") : answers.poll();
            return (HttpResponse<T>) new FakeResponse(request, answer.getKey(), answer.getValue());
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                                                                HttpResponse.PushPromiseHandler<T> push) {
            throw new UnsupportedOperationException();
        }

        @Override public Optional<CookieHandler> cookieHandler() { return Optional.empty(); }
        @Override public Optional<Duration> connectTimeout() { return Optional.empty(); }
        @Override public Redirect followRedirects() { return Redirect.NEVER; }
        @Override public Optional<ProxySelector> proxy() { return Optional.empty(); }
        @Override public SSLContext sslContext() { return null; }
        @Override public SSLParameters sslParameters() { return null; }
        @Override public Optional<Authenticator> authenticator() { return Optional.empty(); }
        @Override public Version version() { return Version.HTTP_1_1; }
        @Override public Optional<Executor> executor() { return Optional.empty(); }
    }

    private record FakeResponse(HttpRequest request, int statusCode, String body) implements HttpResponse<String> {
        @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public URI uri() { return request.uri(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }
}
