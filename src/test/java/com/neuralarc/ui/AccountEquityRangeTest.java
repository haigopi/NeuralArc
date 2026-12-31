package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AccountEquityRangeTest {
    @Test
    void offersADayAWeekEveryMonthUpToAYearAndAll() {
        assertEquals("1D 1W 1M 2M 3M 4M 5M 6M 7M 8M 9M 10M 11M 12M All",
                String.join(" ", Arrays.stream(AccountEquityRange.values()).map(AccountEquityRange::label).toList()));
    }

    @Test
    void eachRangeStartsItsOwnDistanceBack() {
        LocalDate today = LocalDate.of(2026, 3, 31);
        assertEquals(LocalDate.of(2026, 3, 24), AccountEquityRange.W1.startDay(today));
        assertEquals(LocalDate.of(2026, 2, 28), AccountEquityRange.M1.startDay(today));
        assertEquals(LocalDate.of(2025, 3, 31), AccountEquityRange.M12.startDay(today));
        assertNull(AccountEquityRange.ALL.startDay(today));
        assertEquals("past 3 months", AccountEquityRange.M3.description());
    }
}
