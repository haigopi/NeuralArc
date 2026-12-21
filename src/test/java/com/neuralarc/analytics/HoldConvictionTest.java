package com.neuralarc.analytics;

import com.neuralarc.model.MarketBar;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.IntToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HoldConvictionTest {
    private static final int SESSIONS = 300;

    /** Daily bars from a price path, with a small deterministic wiggle so indicators have texture. */
    private static List<MarketBar> bars(IntToDoubleFunction path) {
        List<MarketBar> bars = new ArrayList<>();
        LocalDate day = LocalDate.of(2025, 10, 1);
        for (int i = 0; i < SESSIONS; i++) {
            double close = path.applyAsDouble(i) * (1 + 0.004 * Math.sin(i * 1.7));
            bars.add(new MarketBar("TEST", day.plusDays(i).toString() + "T05:00:00Z",
                    price(close), price(close * 1.01), price(close * 0.99), price(close), new BigDecimal("1000000")));
        }
        return bars;
    }

    private static BigDecimal price(double value) {
        return BigDecimal.valueOf(value).setScale(4, java.math.RoundingMode.HALF_UP);
    }

    @Test
    void aStockInALongUptrendThatHasOnlyDippedIsHighConviction() {
        // 100 -> 200 over the year, then an 8% pullback in the last ten sessions.
        HoldConviction.Assessment strong = HoldConviction.assess("STRONG", bars(i -> {
            double trend = 100 + 100.0 * Math.min(i, SESSIONS - 10) / (SESSIONS - 10);
            return i < SESSIONS - 10 ? trend : trend * (1 - 0.008 * (i - (SESSIONS - 10)));
        }));

        assertEquals(HoldConviction.Level.HIGH, strong.level(), strong.toString());
        assertTrue(strong.score() >= HoldConviction.HIGH_AT);
        assertTrue(strong.summary().contains("200-day"), strong.summary());
        assertTrue(strong.factors().stream().anyMatch(f -> f.reason().contains("above its 200-day average")));
    }

    @Test
    void aStockInASustainedDeclineIsLowConviction() {
        HoldConviction.Assessment weak = HoldConviction.assess("WEAK", bars(i -> 100 - 60.0 * i / SESSIONS));

        assertEquals(HoldConviction.Level.LOW, weak.level(), weak.toString());
        assertTrue(weak.score() <= HoldConviction.LOW_AT);
        assertTrue(weak.factors().stream().anyMatch(f -> f.reason().contains("below its 1-year high")), weak.toString());
        assertTrue(weak.factors().stream().anyMatch(f -> f.reason().contains("trend is down")), weak.toString());
    }

    @Test
    void theStrongerStockAlwaysOutscoresTheWeaker() {
        int rising = HoldConviction.assess("A", bars(i -> 50 + 0.1 * i)).score();
        int sliding = HoldConviction.assess("B", bars(i -> 80 - 0.1 * i)).score();
        assertTrue(rising > sliding, rising + " vs " + sliding);
    }

    @Test
    void tooLittleHistoryIsUnknownAndNeutral() {
        HoldConviction.Assessment unknown = HoldConviction.assess("NEW", bars(i -> 10).subList(0, 20));

        assertEquals(HoldConviction.Level.UNKNOWN, unknown.level());
        assertEquals(50, unknown.score());
        assertTrue(unknown.summary().contains("too few"), unknown.summary());
        assertEquals("Unknown", unknown.label());
        assertEquals(HoldConviction.Level.UNKNOWN, HoldConviction.assess("NONE", null).level());
    }

    @Test
    void barsOutOfOrderAreSortedAndEveryFactorExplainsItself() {
        List<MarketBar> shuffled = new ArrayList<>(bars(i -> 100 - 0.1 * i));
        HoldConviction.Assessment ordered = HoldConviction.assess("X", shuffled);
        Collections.reverse(shuffled);

        assertEquals(ordered.score(), HoldConviction.assess("X", shuffled).score());
        ordered.factors().forEach(factor -> assertFalse(factor.reason().isBlank()));
        assertTrue(ordered.label().contains(String.valueOf(ordered.score())));
    }
}
