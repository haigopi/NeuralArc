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

    @Test
    void judgingOnEveryGroupIsTheDefault() {
        List<MarketBar> history = bars(i -> 100 - 0.1 * i);

        HoldConviction.Assessment all = HoldConviction.assess("X", history, HoldConviction.ALL_GROUPS);

        assertEquals(HoldConviction.assess("X", history).score(), all.score());
        assertEquals(HoldConviction.assess("X", history).factors(), all.factors());
    }

    @Test
    void groupMaximaAddUpToTheSignalsTheyCover() {
        assertEquals(78, HoldConviction.ALL_GROUPS.stream().mapToInt(HoldConviction.Group::maxPoints).sum());
        // A stock that maxes out every signal reaches exactly 100 from 50 only if the maxima are right.
        HoldConviction.Assessment strong = HoldConviction.assess("S", bars(i -> 100 + 0.35 * i));
        strong.factors().forEach(factor -> assertTrue(
                Math.abs(factor.points()) <= factor.group().maxPoints(), factor.toString()));
    }

    @Test
    void aDipBuyerLeavingOutTimingIsNotMarkedDownForTheDip() {
        // Long uptrend, then a sharp two-week drop: timing signals are negative, the trend is not.
        List<MarketBar> dip = bars(i -> {
            double trend = 100 + 0.3 * Math.min(i, SESSIONS - 12);
            return i < SESSIONS - 12 ? trend : trend * (1 - 0.012 * (i - (SESSIONS - 12)));
        });
        java.util.Set<HoldConviction.Group> dipBuyer = java.util.EnumSet.of(
                HoldConviction.Group.LONG_TERM, HoldConviction.Group.MEDIUM_TERM, HoldConviction.Group.RISK);

        HoldConviction.Assessment withoutTiming = HoldConviction.assess("D", dip, dipBuyer);

        assertTrue(withoutTiming.factors().stream().noneMatch(f -> f.group() == HoldConviction.Group.TIMING),
                withoutTiming.toString());
        assertEquals(HoldConviction.Level.HIGH, withoutTiming.level(), withoutTiming.toString());
    }

    @Test
    void aSubsetScoreIsStretchedOntoTheFullScale() {
        // A steady decline, judged on risk alone: steady volatility is its only signal (+4 of 8),
        // which stretched to the full 78-point range reads as 50 + 4 * 78 / 8 = 89.
        HoldConviction.Assessment riskOnly = HoldConviction.assess("R", bars(i -> 100 - 0.05 * i),
                java.util.EnumSet.of(HoldConviction.Group.RISK));

        assertEquals(1, riskOnly.factors().size(), riskOnly.toString());
        assertEquals(89, riskOnly.score());
    }

    @Test
    void reasonsThatAreNotSignalsHaveNoGroup() {
        HoldConviction.Assessment unknown = HoldConviction.assess("N", List.of(), java.util.EnumSet.of(HoldConviction.Group.RISK));
        assertEquals(null, unknown.factors().get(0).group());
    }
}
