package com.neuralarc.api;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Whether broker / market-data calls are running right now, for the footer's activity spinner.
 *
 * <p>Calls are made from background threads and read on the Swing EDT, so the state is two atomic
 * counters: calls on the wire, and calls held back by the {@link RequestThrottle}.
 */
public final class ApiActivity {
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger();
    private static final AtomicInteger THROTTLED = new AtomicInteger();

    private ApiActivity() {
    }

    /** Marks a call as started; pair with {@link #end()} in a finally block. */
    public static void begin() {
        IN_FLIGHT.incrementAndGet();
    }

    public static void end() {
        IN_FLIGHT.updateAndGet(current -> Math.max(0, current - 1));
    }

    static void throttleWaiting(int delta) {
        THROTTLED.updateAndGet(current -> Math.max(0, current + delta));
    }

    public static int inFlight() {
        return IN_FLIGHT.get();
    }

    public static int throttled() {
        return THROTTLED.get();
    }

    /** True while any call is running or queued behind the throttle. */
    public static boolean isBusy() {
        return IN_FLIGHT.get() > 0 || THROTTLED.get() > 0;
    }

    /** Clears both counters; for tests. */
    public static void reset() {
        IN_FLIGHT.set(0);
        THROTTLED.set(0);
    }
}
