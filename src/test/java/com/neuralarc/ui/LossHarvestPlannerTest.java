package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static com.neuralarc.ui.AverageDownTestEntries.position;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LossHarvestPlannerTest {
    private static List<ThresholdSellCandidates.Candidate> candidates(String... specs) {
        // each spec: symbol:lastPrice, ten shares bought at $10
        List<com.neuralarc.ui.ManagedStrategy> rows = new java.util.ArrayList<>();
        for (String spec : specs) {
            String[] parts = spec.split(":");
            rows.add(position(parts[0], 10, "10", parts[1]));
        }
        return ThresholdSellCandidates.collect(rows, id -> "");
    }

    private static List<String> symbols(LossHarvestPlanner.Plan plan) {
        return plan.sales().stream().map(ThresholdSellCandidates.Candidate::symbol).toList();
    }

    @Test
    void harvestsBiggestLossesFirstUntilTheGainsAreCovered() {
        // losses: A 50, B 30, C 40
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("90"),
                candidates("A:5", "B:7", "C:6"));

        assertEquals(List.of("A", "C"), symbols(plan));
        assertEquals(new BigDecimal("90.00"), plan.harvested());
        assertEquals(new BigDecimal("0.00"), plan.remaining());
    }

    @Test
    void neverHarvestsMoreThanTheRealizedGains() {
        // A 50 fits in 60; B 40 would reach 90; C 30 fits in the 10 left? no (needs 30 > 10)
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("60"),
                candidates("A:5", "B:6", "C:7"));

        assertEquals(List.of("A"), symbols(plan));
        assertTrue(plan.harvested().compareTo(plan.target()) <= 0);
        assertEquals(2, plan.skippedLosers());
        assertEquals(new BigDecimal("10.00"), plan.remaining());
    }

    @Test
    void aTooBigLoserIsSkippedButSmallerOnesStillFit() {
        // gains 70: A 60 fits (10 left); B 50 too big; C 25 too big; D would be 5 but under the minimum
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("70"),
                candidates("A:4", "B:5", "C:7.5"));
        assertEquals(List.of("A"), symbols(plan));

        // gains 85: A 60 fits, B 50 does not, C 25 fits exactly
        LossHarvestPlanner.Plan second = LossHarvestPlanner.plan(new BigDecimal("85"),
                candidates("A:4", "B:5", "C:7.5"));
        assertEquals(List.of("A", "C"), symbols(second));
        assertEquals(new BigDecimal("85.00"), second.harvested());
    }

    @Test
    void noGainsOrNegativeGainsHarvestNothing() {
        assertTrue(LossHarvestPlanner.plan(BigDecimal.ZERO, candidates("A:5")).isEmpty());
        assertTrue(LossHarvestPlanner.plan(new BigDecimal("-100"), candidates("A:5")).isEmpty());
        assertTrue(LossHarvestPlanner.plan(null, candidates("A:5")).isEmpty());
        assertEquals(new BigDecimal("0.00"), LossHarvestPlanner.plan(new BigDecimal("-100"), candidates("A:5")).target());
    }

    @Test
    void ignoresWinnersAndLossesUnderTheMinimum() {
        // A is up, B loses $24.90 (under $25), C loses exactly $25
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("1000"),
                candidates("A:12", "B:7.51", "C:7.50"));

        assertEquals(List.of("C"), symbols(plan));
    }

    @Test
    void replanChosenOnlyConsidersTheChosenRowsAndStaysInsideTheGains() {
        List<ThresholdSellCandidates.Candidate> all = candidates("A:5", "B:6", "C:7");

        LossHarvestPlanner.Plan plan = LossHarvestPlanner.replanChosen(
                new BigDecimal("75"), all, Set.of("B-id", "C-id"));

        // B 40 + C 30 = 70 fits in 75; A (50) was not chosen so it is never added
        assertEquals(List.of("B", "C"), symbols(plan));
        assertEquals(new BigDecimal("70.00"), plan.harvested());
    }
}
