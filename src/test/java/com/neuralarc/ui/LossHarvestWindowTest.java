package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LossHarvestWindowTest {
    @Test
    void isOpenOnlyFromTheTwentyFifthOfDecember() {
        assertFalse(LossHarvestWindow.isOpen(LocalDate.of(2026, 12, 24)));
        assertTrue(LossHarvestWindow.isOpen(LocalDate.of(2026, 12, 25)));
        assertTrue(LossHarvestWindow.isOpen(LocalDate.of(2026, 12, 31)));
        assertFalse(LossHarvestWindow.isOpen(LocalDate.of(2027, 1, 1)));
        assertFalse(LossHarvestWindow.isOpen(LocalDate.of(2026, 11, 28)));
        assertFalse(LossHarvestWindow.isOpen(null));
    }

    @Test
    void isDueOncePerDayInsideTheWindow() {
        AtomicReference<LocalDate> last = new AtomicReference<>();
        LossHarvestWindow window = new LossHarvestWindow(last::get, last::set);
        LocalDate day = LocalDate.of(2026, 12, 28);

        assertTrue(window.isDue(day));
        window.markPrompted(day);
        assertFalse(window.isDue(day));
        assertTrue(window.isDue(day.plusDays(1)));
        assertEquals(day, last.get());
    }

    @Test
    void isNeverDueOutsideTheWindow() {
        LossHarvestWindow window = new LossHarvestWindow(() -> null, day -> { });

        assertFalse(window.isDue(LocalDate.of(2026, 6, 15)));
    }
}
