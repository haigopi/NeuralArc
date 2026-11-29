package com.neuralarc.service;

import com.neuralarc.model.MarketBar;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VolatilityScaleTest {
    private static MarketBar bar(String low, String high, String close) {
        return new MarketBar("X", "2026-11-01", new BigDecimal(close), new BigDecimal(high), new BigDecimal(low),
                new BigDecimal(close), new BigDecimal("1000"));
    }

    private static List<MarketBar> days(int count, String low, String high, String close) {
        return IntStream.range(0, count).mapToObj(i -> bar(low, high, close)).toList();
    }

    @Test
    void aCalmStockKeepsTheBaseBands() {
        // A 2% daily range is under the typical 3%.
        assertEquals(0, BigDecimal.ONE.compareTo(VolatilityScale.multiplier(days(14, "99", "101", "100"))));
    }

    @Test
    void aTypicalStockKeepsTheBaseBands() {
        assertEquals(0, BigDecimal.ONE.compareTo(VolatilityScale.multiplier(days(14, "98.5", "101.5", "100"))));
    }

    @Test
    void aVolatileStockWidensTheBandsInProportion() {
        // 6% daily range is twice the typical 3%.
        assertEquals(0, new BigDecimal("2.00").compareTo(VolatilityScale.multiplier(days(14, "97", "103", "100"))));
    }

    @Test
    void theWideningIsCapped() {
        assertEquals(0, new BigDecimal("3").compareTo(VolatilityScale.multiplier(days(14, "80", "120", "100"))));
    }

    @Test
    void onlyTheMostRecentBarsCount() {
        List<MarketBar> bars = new ArrayList<>(days(30, "80", "120", "100"));   // old, wild
        bars.addAll(days(14, "99", "101", "100"));                              // recent, calm

        assertEquals(0, BigDecimal.ONE.compareTo(VolatilityScale.multiplier(bars)));
    }

    @Test
    void missingOrBrokenDataMeansTheBaseBands() {
        assertEquals(BigDecimal.ONE, VolatilityScale.multiplier(null));
        assertEquals(BigDecimal.ONE, VolatilityScale.multiplier(List.of()));
        assertEquals(BigDecimal.ONE, VolatilityScale.multiplier(List.of(bar("90", "110", "0"))));
        assertEquals(BigDecimal.ONE, VolatilityScale.multiplier(List.of(bar("110", "90", "100"))), "high below low is bad data");
    }
}
