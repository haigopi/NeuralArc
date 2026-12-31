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
        assertEquals(List.of("C", "B"), plan.decisions().stream()
                .map(decision -> decision.candidate().symbol()).toList(), "every loser is listed; the winner is not");
        assertEquals(LossHarvestPlanner.Action.SMALL, plan.decisions().get(1).action());
        assertEquals(List.of("C"), LossHarvestPlanner.losingSymbols(candidates("A:12", "B:7.51", "C:7.50")),
                "small losses are not worth analysing");
    }

    @Test
    void aSmallLoserTheOperatorTickedIsSold() {
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.replanChosen(
                new BigDecimal("100"), candidates("B:9"), Set.of("B-id"), java.util.Map.of());

        assertEquals(List.of("B"), symbols(plan));
    }

    @Test
    void replanChosenOnlyConsidersTheChosenRowsAndStaysInsideTheGains() {
        List<ThresholdSellCandidates.Candidate> all = candidates("A:5", "B:6", "C:7");

        LossHarvestPlanner.Plan plan = LossHarvestPlanner.replanChosen(
                new BigDecimal("75"), all, Set.of("B-id", "C-id"), java.util.Map.of());

        // B 40 + C 30 = 70 fits in 75; A (50) was not chosen so it is never added
        assertEquals(List.of("B", "C"), symbols(plan));
        assertEquals(new BigDecimal("70.00"), plan.harvested());
    }

    private static java.util.Map<String, com.neuralarc.analytics.HoldConviction.Assessment> scores(Object... symbolScore) {
        java.util.Map<String, com.neuralarc.analytics.HoldConviction.Assessment> map = new java.util.HashMap<>();
        for (int i = 0; i < symbolScore.length; i += 2) {
            String symbol = (String) symbolScore[i];
            int score = (Integer) symbolScore[i + 1];
            com.neuralarc.analytics.HoldConviction.Level level = score >= com.neuralarc.analytics.HoldConviction.HIGH_AT
                    ? com.neuralarc.analytics.HoldConviction.Level.HIGH
                    : score <= com.neuralarc.analytics.HoldConviction.LOW_AT
                    ? com.neuralarc.analytics.HoldConviction.Level.LOW
                    : com.neuralarc.analytics.HoldConviction.Level.MEDIUM;
            map.put(symbol, new com.neuralarc.analytics.HoldConviction.Assessment(symbol, score, level,
                    List.of(new com.neuralarc.analytics.HoldConviction.Factor(score - 50, symbol + " signal")), 250));
        }
        return map;
    }

    @Test
    void sellsLowestConvictionFirstEvenWhenAStrongerStockHasTheBiggerLoss() {
        // losses: A 50 (score 55), B 30 (score 20), C 40 (score 35); gains 70
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("70"),
                candidates("A:5", "B:7", "C:6"), scores("A", 55, "B", 20, "C", 35));

        assertEquals(List.of("B", "C"), symbols(plan), "weakest first; A no longer fits in the $0 left");
        assertEquals(new BigDecimal("70.00"), plan.harvested());
        assertEquals(LossHarvestPlanner.Action.TOO_BIG, plan.decisions().get(2).action());
        assertTrue(plan.decisions().get(0).reason().startsWith("Sell: low conviction (20/100)"),
                plan.decisions().get(0).reason());
    }

    @Test
    void keepsHighConvictionLosersAndExplainsWhy() {
        // GOOD has the biggest loss but scores high: kept; WEAK sold instead.
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("100"),
                candidates("GOOD:4", "WEAK:6"), scores("GOOD", 80, "WEAK", 25));

        assertEquals(List.of("WEAK"), symbols(plan));
        assertEquals(1, plan.kept().size());
        LossHarvestPlanner.Decision kept = plan.kept().get(0);
        assertEquals("GOOD", kept.candidate().symbol());
        assertTrue(kept.reason().startsWith("Keep: high conviction (80/100)"), kept.reason());
        assertTrue(kept.reason().contains("GOOD signal"), kept.reason());
        assertTrue(plan.rationale().contains("keeps GOOD"), plan.rationale());
        assertTrue(plan.rationale().contains("(WEAK)"), plan.rationale());
    }

    @Test
    void whenEveryLoserIsHighConvictionNothingIsSoldAndTheRationaleSaysSo() {
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("100"),
                candidates("A:5", "B:6"), scores("A", 75, "B", 90));

        assertTrue(plan.isEmpty());
        assertEquals(2, plan.kept().size());
        assertTrue(plan.rationale().contains("None of your 2 losers is worth selling now"), plan.rationale());
    }

    @Test
    void aHighConvictionLoserTheOperatorTicksIsHonouredButStillCappedByTheGains() {
        java.util.Map<String, com.neuralarc.analytics.HoldConviction.Assessment> scores = scores("GOOD", 80, "WEAK", 25);

        LossHarvestPlanner.Plan confirmed = LossHarvestPlanner.replanChosen(new BigDecimal("100"),
                candidates("GOOD:4", "WEAK:6"), Set.of("GOOD-id", "WEAK-id"), scores);

        assertEquals(List.of("WEAK", "GOOD"), symbols(confirmed));
        assertTrue(confirmed.decisions().get(1).reason().startsWith("Sell (your choice)"));

        LossHarvestPlanner.Plan capped = LossHarvestPlanner.replanChosen(new BigDecimal("60"),
                candidates("GOOD:4", "WEAK:6"), Set.of("GOOD-id", "WEAK-id"), scores);
        assertEquals(List.of("WEAK"), symbols(capped), "GOOD's $60 loss no longer fits after WEAK's $40");
    }

    @Test
    void losingSymbolsListsOnlyLossesWorthAnalysing() {
        assertEquals(Set.of("A", "C"), Set.copyOf(LossHarvestPlanner.losingSymbols(candidates("A:5", "B:9", "C:6", "D:12"))));
    }
}
