package com.neuralarc.ui;

import com.neuralarc.analytics.HoldConviction;
import com.neuralarc.model.MarketBar;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LossHarvestAnalysisTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 28);

    private static List<MarketBar> falling() {
        List<MarketBar> bars = new ArrayList<>();
        for (int i = 0; i < 280; i++) {
            BigDecimal close = BigDecimal.valueOf(100 - 0.2 * i);
            bars.add(new MarketBar("X", TODAY.minusDays(280 - i) + "T05:00:00Z", close, close, close, close, BigDecimal.TEN));
        }
        return bars;
    }

    @Test
    void readsAYearOfBarsForEachSymbolAndScoresIt() {
        List<String> asked = new ArrayList<>();
        List<String> progress = new ArrayList<>();

        Map<String, HoldConviction.Assessment> result = LossHarvestAnalysis.assessAll(List.of("aaa", "BBB"),
                (symbol, start, end) -> {
                    asked.add(symbol + " " + start + ".." + end);
                    return falling();
                },
                TODAY, (symbol, index, total) -> progress.add(symbol + " " + index + "/" + total), new AtomicBoolean());

        assertEquals(List.of("AAA", "BBB"), List.copyOf(result.keySet()));
        assertEquals("AAA " + TODAY.minusDays(HoldConviction.LOOKBACK_CALENDAR_DAYS) + ".." + TODAY, asked.get(0));
        assertEquals(List.of("AAA 1/2", "BBB 2/2"), progress);
        assertEquals(HoldConviction.Level.LOW, result.get("AAA").level());
    }

    @Test
    void aFailedReadOrNoConnectionRanksTheStockNeutralAndSaysWhy() {
        Map<String, HoldConviction.Assessment> failed = LossHarvestAnalysis.assessAll(List.of("AAA"),
                (symbol, start, end) -> {
                    throw new IllegalStateException("HTTP 429");
                }, TODAY, (s, i, t) -> { }, new AtomicBoolean());
        assertEquals(HoldConviction.Level.UNKNOWN, failed.get("AAA").level());
        assertTrue(failed.get("AAA").summary().contains("HTTP 429"));

        Map<String, HoldConviction.Assessment> offline =
                LossHarvestAnalysis.assessAll(List.of("AAA"), null, TODAY, (s, i, t) -> { }, new AtomicBoolean());
        assertTrue(offline.get("AAA").summary().contains("Not connected"));
    }

    @Test
    void skippingStopsReadingTheRest() {
        AtomicBoolean cancelled = new AtomicBoolean();
        List<String> asked = new ArrayList<>();

        Map<String, HoldConviction.Assessment> result = LossHarvestAnalysis.assessAll(List.of("AAA", "BBB", "CCC"),
                (symbol, start, end) -> {
                    asked.add(symbol);
                    cancelled.set(true);
                    return falling();
                }, TODAY, (s, i, t) -> { }, cancelled);

        assertEquals(List.of("AAA"), asked);
        assertEquals(3, result.size());
        assertTrue(result.get("CCC").summary().contains("skipped"));
    }
}
