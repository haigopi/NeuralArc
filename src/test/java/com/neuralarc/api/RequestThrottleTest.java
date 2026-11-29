package com.neuralarc.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestThrottleTest {
    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final List<Long> sleeps = new ArrayList<>();

    @BeforeEach
    void clean() {
        ApiActivity.reset();
    }

    private RequestThrottle throttle(int reads, int writes) {
        return new RequestThrottle(reads, writes, 60_000L, now::get, millis -> {
            sleeps.add(millis);
            now.addAndGet(millis);
        });
    }

    @Test
    void callsUnderTheLimitNeverWait() {
        RequestThrottle throttle = throttle(3, 5);

        for (int i = 0; i < 3; i++) {
            assertTrue(throttle.acquire(false));
        }
        assertTrue(sleeps.isEmpty());
    }

    @Test
    void aBurstOverTheLimitWaitsForTheWindowToFreeASlot() {
        RequestThrottle throttle = throttle(2, 5);
        throttle.acquire(false);
        now.addAndGet(1_000L);
        throttle.acquire(false);
        now.addAndGet(1_000L);

        // Third read: the oldest call leaves the window 58s from now, past the read wait budget.
        boolean withinLimit = throttle.acquire(false);

        assertFalse(withinLimit, "the wait budget ran out, so it was let through rather than wedged");
        assertEquals(RequestThrottle.MAX_READ_WAIT_MILLIS, sleeps.stream().mapToLong(Long::longValue).sum());
    }

    @Test
    void aSlotFreedWithinTheBudgetIsWaitedFor() {
        RequestThrottle throttle = throttle(1, 5);
        throttle.acquire(false);
        now.addAndGet(55_000L);

        assertTrue(throttle.acquire(false));
        assertEquals(List.of(5_000L), sleeps);
    }

    @Test
    void writesHaveHeadroomAboveReads() {
        RequestThrottle throttle = throttle(1, 3);
        throttle.acquire(false);

        assertTrue(throttle.acquire(true), "an order is not queued behind position reads");
        assertTrue(throttle.acquire(true));
        assertTrue(sleeps.isEmpty());
    }

    @Test
    void theWindowSlidesSoOldCallsStopCounting() {
        RequestThrottle throttle = throttle(1, 5);
        throttle.acquire(false);
        now.addAndGet(60_000L);

        assertTrue(throttle.acquire(false));
        assertTrue(sleeps.isEmpty());
    }

    @Test
    void waitingIsReportedAsActivityAndClearedAfterwards() {
        List<Boolean> busyWhileWaiting = new ArrayList<>();
        RequestThrottle throttle = new RequestThrottle(1, 5, 60_000L, now::get, millis -> {
            busyWhileWaiting.add(ApiActivity.isBusy());
            now.addAndGet(millis);
        });
        throttle.acquire(false);
        now.addAndGet(58_000L);

        throttle.acquire(false);

        assertEquals(List.of(true), busyWhileWaiting);
        assertFalse(ApiActivity.isBusy(), "idle again once nothing is waiting");
    }

    @Test
    void activityTracksCallsInFlight() {
        assertFalse(ApiActivity.isBusy());
        ApiActivity.begin();
        ApiActivity.begin();
        assertEquals(2, ApiActivity.inFlight());
        ApiActivity.end();
        assertTrue(ApiActivity.isBusy());
        ApiActivity.end();
        ApiActivity.end();
        assertFalse(ApiActivity.isBusy(), "never goes negative");
    }
}
