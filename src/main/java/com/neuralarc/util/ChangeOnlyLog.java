package com.neuralarc.util;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Lets a condition that repeats every poll be logged once, then again only when it changes.
 *
 * <p>A strategy polled every few seconds used to write the same "skipped: no open position" lines
 * thousands of times a day, burying the one line that mattered. Callers ask {@link #changed} and log
 * at INFO when it says yes, at FINE when it says no, so nothing is lost for a debugging session but
 * the normal log shows transitions. Thread-safe; the key set is bounded so it cannot grow forever.
 */
public final class ChangeOnlyLog {
    private static final int DEFAULT_MAX_KEYS = 5_000;

    private final ConcurrentHashMap<String, String> last = new ConcurrentHashMap<>();
    private final int maxKeys;

    public ChangeOnlyLog() {
        this(DEFAULT_MAX_KEYS);
    }

    public ChangeOnlyLog(int maxKeys) {
        this.maxKeys = Math.max(1, maxKeys);
    }

    /** @return true when {@code value} differs from the last one seen for {@code key} (or none was seen) */
    public boolean changed(String key, String value) {
        if (last.size() >= maxKeys && !last.containsKey(key)) {
            last.clear();
        }
        return !value.equals(last.put(key, value));
    }

    /** The condition ended; its next appearance is news again. */
    public void clear(String key) {
        last.remove(key);
    }
}
