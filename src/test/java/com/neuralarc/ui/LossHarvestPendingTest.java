package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LossHarvestPendingTest {
    private static ManagedStrategy waiting(boolean harvest) {
        ManagedStrategy entry = AverageDownTestEntries.withWorkingSell(
                AverageDownTestEntries.position("CURI", 2, "100.00", "50.00"));
        entry.setTradeSnapshot(BigDecimal.ZERO, BigDecimal.ZERO, null,
                new StrategyTablePresenter.PendingOrderSummary(
                        new BigDecimal("2.55"), new BigDecimal("2"), false, false, harvest));
        return entry;
    }

    @Test
    void aLoserWithAnUnfilledSellIsListedUnticked() {
        ManagedStrategy entry = waiting(true);
        assertTrue(ThresholdSellCandidates.isHarvestable(entry));

        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("500"),
                ThresholdSellCandidates.collectForHarvest(List.of(entry)));

        assertTrue(plan.sales().isEmpty());
        assertEquals(LossHarvestPlanner.Action.HARVEST_PENDING, plan.decisions().getFirst().action());
        assertEquals("Pending Loss Harvest Fill", plan.decisions().getFirst().action().label());
    }

    @Test
    void anotherWorkingSellIsNotCalledAHarvest() {
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("500"),
                ThresholdSellCandidates.collectForHarvest(List.of(waiting(false))));

        assertEquals(LossHarvestPlanner.Action.SELL_PENDING, plan.decisions().getFirst().action());
    }

    @Test
    void aRestingTargetSellIsNotAWaitingSell() {
        assertFalse(ThresholdSellCandidates.isSellWaiting(AverageDownTestEntries.withWorkingTargetSell(
                AverageDownTestEntries.position("CURI", 2, "100.00", "50.00"))));
    }
}
