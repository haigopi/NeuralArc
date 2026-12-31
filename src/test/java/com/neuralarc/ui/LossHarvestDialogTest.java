package com.neuralarc.ui;

import com.neuralarc.model.SellSubmissionType;
import com.neuralarc.model.TaxBracket;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static com.neuralarc.ui.AverageDownTestEntries.position;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LossHarvestDialogTest {
    private static LossHarvestPlanner.Plan plan() {
        return LossHarvestPlanner.plan(new BigDecimal("200"), ThresholdSellCandidates.collect(List.of(
                position("AAA", 10, "10", "5"),     // -50
                position("BBB", 10, "10", "7")), id -> "")); // -30
    }

    @Test
    void listsEveryPlannedLoserTickedAndTheButtonStatesTheHarvest() {
        LossHarvestDialog dialog = new LossHarvestDialog(plan(), "All Stocks · Live");

        assertEquals(2, dialog.model().getRowCount());
        assertEquals(2, dialog.model().selectedCount());
        assertEquals(new BigDecimal("80.00"), dialog.model().selectedLoss());
        assertEquals("Harvest $80.00 · Sell 2 Positions", dialog.proceedText());
        assertTrue(dialog.proceedEnabled());
        assertTrue(dialog.summaryText().contains("$200.00"), dialog.summaryText());
        assertTrue(dialog.summaryText().contains("$120.00"), "gains left after harvesting: " + dialog.summaryText());
    }

    @Test
    void untickingARowShrinksTheHarvestAndTheSelection() {
        LossHarvestDialog dialog = new LossHarvestDialog(plan(), "");

        dialog.model().setValueAt(false, 0, LossHarvestTableModel.INCLUDE);

        assertEquals(Set.of("BBB-id"), dialog.selection().strategyIds());
        assertEquals("Harvest $30.00 · Sell 1 Position", dialog.proceedText());
    }

    @Test
    void clearingEverythingDisablesTheButton() {
        LossHarvestDialog dialog = new LossHarvestDialog(plan(), "");

        dialog.model().clearSelection();

        assertFalse(dialog.proceedEnabled());
        assertTrue(dialog.selection().strategyIds().isEmpty());

        dialog.model().selectAll();
        assertTrue(dialog.proceedEnabled());
    }

    @Test
    void sellsAtALimitUnlessMarketIsChosen() {
        LossHarvestDialog dialog = new LossHarvestDialog(plan(), "");
        assertEquals(SellSubmissionType.LIMIT, dialog.selection().submissionType());

        dialog.chooseMarketOrder();

        assertEquals(SellSubmissionType.MARKET, dialog.selection().submissionType());
    }

    @Test
    void tableShowsLossAsAPositiveDollarFigureWithPercent() {
        LossHarvestDialog dialog = new LossHarvestDialog(plan(), "");
        LossHarvestTableModel model = dialog.model();

        assertEquals("AAA", model.getValueAt(0, 1));
        assertEquals("Unknown", model.getValueAt(0, 2));
        assertEquals("Sell", model.getValueAt(0, 3));
        assertEquals("-$50.00 (-50.00%)", model.getValueAt(0, 7));
        assertEquals("$50.00", model.getValueAt(0, 8));
    }

    @Test
    void keptHighConvictionRowsStartUntickedAndExplainThemselves() {
        com.neuralarc.analytics.HoldConviction.Assessment strong = new com.neuralarc.analytics.HoldConviction.Assessment(
                "AAA", 81, com.neuralarc.analytics.HoldConviction.Level.HIGH,
                List.of(new com.neuralarc.analytics.HoldConviction.Factor(12, "12.0% above its 200-day average"),
                        new com.neuralarc.analytics.HoldConviction.Factor(-4, "MACD below its signal line")), 260);
        com.neuralarc.analytics.HoldConviction.Assessment weak = new com.neuralarc.analytics.HoldConviction.Assessment(
                "BBB", 22, com.neuralarc.analytics.HoldConviction.Level.LOW,
                List.of(new com.neuralarc.analytics.HoldConviction.Factor(-12, "8.0% below its 200-day average")), 260);
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(new BigDecimal("200"), ThresholdSellCandidates.collect(List.of(
                position("AAA", 10, "10", "5"),
                position("BBB", 10, "10", "7")), id -> ""), java.util.Map.of("AAA", strong, "BBB", weak));

        LossHarvestDialog dialog = new LossHarvestDialog(plan, "");

        assertEquals(2, dialog.model().getRowCount());
        assertEquals(Set.of("BBB-id"), dialog.selection().strategyIds(), "only the weak stock is ticked");
        assertEquals("Low · 22", dialog.model().getValueAt(0, 2));
        assertEquals("Keep", dialog.model().getValueAt(1, 3));
        assertTrue(dialog.whyText().contains("BBB"), dialog.whyText());
        dialog.selectRow(1);
        assertTrue(dialog.whyText().contains("Keep: high conviction (81/100)"), dialog.whyText());
        assertTrue(dialog.whyText().contains("+12 12.0% above its 200-day average"), dialog.whyText());
    }

    @Test
    void aSetBracketShowsOneSavingsFigureThatFollowsTheTicks() {
        LossHarvestDialog dialog = new LossHarvestDialog(plan(), "", TaxBracket.SHORT_24);

        assertTrue(dialog.savingsText().contains("saves you about $19.20"), dialog.savingsText());
        assertTrue(dialog.savingsText().contains("$28.80 owed if you harvest, $48.00 if you don't"), dialog.savingsText());

        dialog.model().clearSelection();

        assertTrue(dialog.savingsText().contains("saves you about $0.00"), dialog.savingsText());
    }

    @Test
    void theZeroLongTermBracketSavesNothing() {
        LossHarvestDialog dialog = new LossHarvestDialog(plan(), "", TaxBracket.LONG_0);

        assertTrue(dialog.savingsText().contains("saves you about $0.00"), dialog.savingsText());
    }

    @Test
    void showsTaxWithAndWithoutHarvestingAndUpdatesAsRowsAreUnticked() {
        LossHarvestDialog dialog = new LossHarvestDialog(plan(), "");

        // $200 of gains, $80 of losses ticked
        assertEquals("$48.00", dialog.taxCell(0, "24%"));
        assertEquals("$28.80", dialog.taxCell(1, "24%"));
        assertEquals("$19.20", dialog.taxCell(2, "24%"));
        assertTrue(dialog.savingsText().contains("$8.00 to $29.60"), dialog.savingsText());

        dialog.model().clearSelection();

        assertEquals("$48.00", dialog.taxCell(1, "24%"));
        assertEquals("$0.00", dialog.taxCell(2, "24%"));
        assertTrue(dialog.savingsText().startsWith("Nothing ticked"), dialog.savingsText());
    }

    @Test
    void tickingPastTheGainsIsCarriedInTheSelection() {
        LossHarvestDialog within = new LossHarvestDialog(plan(), "");
        assertFalse(within.selection().pastGains());

        LossHarvestDialog past = new LossHarvestDialog(LossHarvestPlanner.plan(new BigDecimal("60"),
                ThresholdSellCandidates.collect(List.of(
                        position("AAA", 10, "10", "5"),
                        position("BBB", 10, "10", "7")), id -> "")), "");
        assertFalse(past.selection().pastGains());

        past.model().selectAll();

        assertTrue(past.selection().pastGains());
        assertEquals(2, past.selection().strategyIds().size());
    }
}
