package com.neuralarc.api;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Paces outbound broker calls so a burst cannot exceed Alpaca's per-minute allowance.
 *
 * <p>The app made about 80 calls a minute at rest but 500+ when a stream reconnect or a refresh
 * fired a poll for every strategy at once. Alpaca allows roughly 200 a minute, so the excess came
 * back as HTTP 429. A sliding one-minute window now spreads such a burst out instead.
 *
 * <p>Reads stop at a lower ceiling than writes, so an order submission is never queued behind a pile
 * of position reads. A caller waits at most {@code maxWaitMillis}; after that it proceeds anyway, so
 * the throttle can slow work down but never wedge it.
 */
final class RequestThrottle {
    static final int READS_PER_WINDOW = 150;
    static final int WRITES_PER_WINDOW = 190;
    static final long WINDOW_MILLIS = 60_000L;
    static final long MAX_READ_WAIT_MILLIS = 8_000L;
    static final long MAX_WRITE_WAIT_MILLIS = 20_000L;

    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private static final Map<String, RequestThrottle> SHARED = new ConcurrentHashMap<>();

    private final int readLimit;
    private final int writeLimit;
    private final long windowMillis;
    private final LongSupplier clock;
    private final Sleeper sleeper;
    private final ArrayDeque<Long> stamps = new ArrayDeque<>();

    RequestThrottle(int readLimit, int writeLimit, long windowMillis, LongSupplier clock, Sleeper sleeper) {
        this.readLimit = readLimit;
        this.writeLimit = writeLimit;
        this.windowMillis = windowMillis;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /** One throttle per account and host, shared by every client instance that talks to it. */
    static RequestThrottle shared(String key) {
        return SHARED.computeIfAbsent(key, ignored -> new RequestThrottle(
                READS_PER_WINDOW, WRITES_PER_WINDOW, WINDOW_MILLIS, System::currentTimeMillis, Thread::sleep));
    }

    /**
     * Blocks until a call may go out.
     *
     * @return true when it went out within the limit, false when the wait budget ran out and it was let through anyway
     */
    boolean acquire(boolean write) {
        long budget = write ? MAX_WRITE_WAIT_MILLIS : MAX_READ_WAIT_MILLIS;
        long waited = 0L;
        boolean counted = false;
        try {
            while (true) {
                long wait = tryTake(write);
                if (wait == 0L) {
                    return true;
                }
                if (!counted) {
                    counted = true;
                    ApiActivity.throttleWaiting(1);
                }
                long pause = Math.min(wait, budget - waited);
                if (pause <= 0L) {
                    record();
                    return false;
                }
                try {
                    sleeper.sleep(pause);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    record();
                    return false;
                }
                waited += pause;
            }
        } finally {
            if (counted) {
                ApiActivity.throttleWaiting(-1);
            }
        }
    }

    /** @return 0 when a slot was taken, otherwise how long until one frees up */
    private synchronized long tryTake(boolean write) {
        long now = clock.getAsLong();
        while (!stamps.isEmpty() && now - stamps.peekFirst() >= windowMillis) {
            stamps.pollFirst();
        }
        int limit = write ? writeLimit : readLimit;
        if (stamps.size() < limit) {
            stamps.addLast(now);
            return 0L;
        }
        // The call that frees a slot is the one at this position from the oldest end.
        int index = stamps.size() - limit;
        long expiresAt = stamps.stream().skip(index).findFirst().orElse(now) + windowMillis;
        return Math.max(1L, expiresAt - now);
    }

    private synchronized void record() {
        stamps.addLast(clock.getAsLong());
    }
}
