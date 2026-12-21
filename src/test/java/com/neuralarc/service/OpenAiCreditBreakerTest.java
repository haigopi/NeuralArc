package com.neuralarc.service;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiCreditBreakerTest {
    private static final String KEY = "sk-test-one";
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-21T15:00:00Z"));
    private final OpenAiCreditBreaker breaker = new OpenAiCreditBreaker(clock, Duration.ofMinutes(30));

    @Test
    void closedBreakerLetsEveryCallThrough() throws Exception {
        breaker.beforeCall(KEY);
        breaker.beforeCall(KEY);
        assertTrue(breaker.pausedUntil(KEY).isEmpty());
    }

    @Test
    void outOfCreditRefusesCallsUntilTheCoolDownEnds() throws Exception {
        breaker.beforeCall(KEY);
        breaker.recordOutOfCredit(KEY);

        AiQuotaExhaustedException refused = refused(KEY);
        assertTrue(refused.getMessage().contains("no remaining credit"), refused.getMessage());
        assertTrue(refused.getMessage().contains("3:30 PM"), "names when it will check again: " + refused.getMessage());
        assertEquals(Instant.parse("2026-12-21T15:30:00Z"), breaker.pausedUntil(KEY).orElseThrow());

        clock.advance(Duration.ofMinutes(29));
        refused(KEY);
    }

    @Test
    void afterTheCoolDownOneProbeGoesThroughAndSuccessCloses() throws Exception {
        breaker.recordOutOfCredit(KEY);
        clock.advance(Duration.ofMinutes(30));

        breaker.beforeCall(KEY);                // the probe
        refused(KEY);                            // a second caller waits for the probe's answer
        breaker.recordSuccess(KEY);

        breaker.beforeCall(KEY);
        breaker.beforeCall(KEY);
        assertTrue(breaker.pausedUntil(KEY).isEmpty());
    }

    @Test
    void aProbeThatIsStillOutOfCreditReopensForAFreshCoolDown() throws Exception {
        breaker.recordOutOfCredit(KEY);
        clock.advance(Duration.ofMinutes(31));
        breaker.beforeCall(KEY);
        breaker.recordOutOfCredit(KEY);

        assertEquals(clock.instant().plus(Duration.ofMinutes(30)), breaker.pausedUntil(KEY).orElseThrow());
        refused(KEY);
    }

    @Test
    void aProbeThatFailsForAnotherReasonLetsTheNextCallProbe() throws Exception {
        breaker.recordOutOfCredit(KEY);
        clock.advance(Duration.ofMinutes(31));
        breaker.beforeCall(KEY);
        breaker.recordInconclusive(KEY);         // a timeout says nothing about credit

        breaker.beforeCall(KEY);                 // so another probe may go
    }

    @Test
    void aDifferentKeyIsNotBlockedByTheEmptyAccount() throws Exception {
        breaker.recordOutOfCredit(KEY);

        breaker.beforeCall("sk-test-two");
        assertTrue(breaker.pausedUntil("sk-test-two").isEmpty());
        assertFalse(breaker.pausedUntil(KEY).isEmpty());
    }

    @Test
    void resetResumesCallsAtOnce() throws Exception {
        breaker.recordOutOfCredit(KEY);
        breaker.reset();

        breaker.beforeCall(KEY);
        assertTrue(breaker.pausedUntil(KEY).isEmpty());
    }

    @Test
    void theKeyIsOnlyKeptAsAFingerprint() {
        String fingerprint = OpenAiCreditBreaker.fingerprint(KEY);
        assertEquals(64, fingerprint.length());
        assertFalse(fingerprint.contains("sk-"));
        assertEquals(fingerprint, OpenAiCreditBreaker.fingerprint(" " + KEY + " "));
    }

    private AiQuotaExhaustedException refused(String key) {
        try {
            breaker.beforeCall(key);
        } catch (AiQuotaExhaustedException ex) {
            assertNotNull(ex.getMessage());
            return ex;
        }
        throw new AssertionError("expected the call to be refused");
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
