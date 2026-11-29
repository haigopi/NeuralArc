package com.neuralarc.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangeOnlyLogTest {
    @Test
    void theFirstOccurrenceIsNewsAndARepeatIsNot() {
        ChangeOnlyLog log = new ChangeOnlyLog();

        assertTrue(log.changed("NVDA", "no open position"));
        assertFalse(log.changed("NVDA", "no open position"));
        assertFalse(log.changed("NVDA", "no open position"));
    }

    @Test
    void aDifferentMessageForTheSameKeyIsNewsAgain() {
        ChangeOnlyLog log = new ChangeOnlyLog();
        log.changed("NVDA", "no open position");

        assertTrue(log.changed("NVDA", "10 shares held"));
        assertTrue(log.changed("NVDA", "no open position"), "flipping back is a change too");
    }

    @Test
    void keysAreIndependent() {
        ChangeOnlyLog log = new ChangeOnlyLog();
        log.changed("A", "x");

        assertTrue(log.changed("B", "x"));
    }

    @Test
    void clearingAKeyMakesItsNextOccurrenceNewsAgain() {
        ChangeOnlyLog log = new ChangeOnlyLog();
        log.changed("A", "x");
        log.clear("A");

        assertTrue(log.changed("A", "x"));
    }

    @Test
    void theKeySetIsBounded() {
        ChangeOnlyLog log = new ChangeOnlyLog(3);
        for (int i = 0; i < 100; i++) {
            log.changed("k" + i, "v");
        }

        // Still working after many distinct keys, and an old key simply reads as new again.
        assertTrue(log.changed("k0", "v"));
        assertFalse(log.changed("k0", "v"));
    }
}
