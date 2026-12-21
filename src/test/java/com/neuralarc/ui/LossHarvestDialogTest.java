package com.neuralarc.ui;

import com.neuralarc.model.SellSubmissionType;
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
        assertEquals("-$50.00 (-50.00%)", model.getValueAt(0, 5));
        assertEquals("$50.00", model.getValueAt(0, 6));
    }
}
