package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import com.neuralarc.model.ProfitHoldType;
import com.neuralarc.model.StopLossType;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.StrategyStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DetailSectionTitlesTest {
    @Test
    void bothSectionHeadingsNameThePositionSoTheyCanBeMatchedToItsRow() {
        assertEquals("Position - NVDA", DetailSectionTitles.position("NVDA"));
        assertEquals("Rules Triggered - NVDA", DetailSectionTitles.rules("NVDA"));
        assertEquals("Rules Triggered - BRK.B", DetailSectionTitles.rules(" brk.b "));
    }

    @Test
    void withNoRowSelectedTheHeadingsArePlain() {
        assertEquals("Position", DetailSectionTitles.position(null));
        assertEquals("Position", DetailSectionTitles.position("  "));
        assertEquals("Rules Triggered", DetailSectionTitles.rules(null));
    }

    @Test
    void theTextBelowTheHeadingNoLongerRepeatsTheSymbol() {
        String figures = DetailSectionTitles.figures(10, new BigDecimal("210.00"), new BigDecimal("200.00"),
                new BigDecimal("2100.00"), new BigDecimal("2000.00"), BigDecimal.ZERO, new BigDecimal("100.00"));

        assertEquals("Shares=10 | Stock Price=210.00 | Avg Cost=200.00 | MarketValue=2100.00 | Invested=2000.00 | Realized=0 | Unrealized=100.00", figures);
        assertFalse(figures.startsWith("["));
        assertFalse(DetailSectionTitles.waitingFill("NEW", new BigDecimal("8.00")).startsWith("["));
        assertFalse(DetailSectionTitles.BROKER_NOT_CONNECTED.startsWith("["));
    }

    @Test
    void aPendingEntryShowsItsStatusAndPrice() {
        assertEquals("Waiting Fill — order submitted to Alpaca (status: NEW, Stock Price=8.00)",
                DetailSectionTitles.waitingFill("NEW", new BigDecimal("8.00")));
        assertEquals("Waiting Fill — order submitted to Alpaca (status: PENDING, Stock Price=-)",
                DetailSectionTitles.waitingFill("PENDING", BigDecimal.ZERO));
    }

    private static Strategy strategy(String id, String name, String symbol, StrategyMode mode, StrategyStatus status) {
        return new Strategy(id, name, symbol, mode, status, StrategyLifecycleState.BASE_BUY_FILLED,
                new BigDecimal("10.00"), 1, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, false, StopLossType.FIXED_PRICE,
                BigDecimal.ZERO, BigDecimal.ZERO, false, BigDecimal.ZERO, false, BigDecimal.ZERO,
                BigDecimal.valueOf(100), true, false, false, ProfitHoldType.PERCENT_TRAILING,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false,
                10, new BigDecimal("1000.00"), 60, Instant.now(), Instant.now());
    }

    @Test
    void thePositionNamesTheStrategyAndItsWorkspace() {
        Strategy edry = strategy("1", "HISTORY_REENTRY: EDRY Live", "EDRY", StrategyMode.LIVE, StrategyStatus.ACTIVE);
        edry.setWorkspaceId("w1");

        String note = DetailSectionTitles.strategyNote(edry, List.of(edry), id -> "Comeback Picks");

        assertEquals("Strategy: HISTORY_REENTRY: EDRY Live (Comeback Picks)", note);
    }

    @Test
    void otherStrategiesHoldingTheSameSymbolAreListedSoTheyAreNotTakenForOnePosition() {
        Strategy a = strategy("1", "Strategy A", "EDRY", StrategyMode.LIVE, StrategyStatus.ACTIVE);
        Strategy b = strategy("2", "Strategy B", "edry", StrategyMode.LIVE, StrategyStatus.COMPLETED);
        Strategy otherSymbol = strategy("3", "Other", "AAPL", StrategyMode.LIVE, StrategyStatus.ACTIVE);
        Strategy otherMode = strategy("4", "Paper one", "EDRY", StrategyMode.PAPER, StrategyStatus.ACTIVE);
        Strategy archived = strategy("5", "Old", "EDRY", StrategyMode.LIVE, StrategyStatus.ARCHIVED);

        String note = DetailSectionTitles.strategyNote(a, List.of(a, b, otherSymbol, otherMode, archived), id -> null);

        assertEquals("Strategy: Strategy A | Same symbol also in: Strategy B [COMPLETED]", note);
    }

    @Test
    void aLongListOfOtherStrategiesIsCut() {
        Strategy a = strategy("1", "A", "EDRY", StrategyMode.LIVE, StrategyStatus.ACTIVE);
        List<Strategy> all = new java.util.ArrayList<>(List.of(a));
        for (int i = 2; i <= 6; i++) {
            all.add(strategy(String.valueOf(i), "S" + i, "EDRY", StrategyMode.LIVE, StrategyStatus.ACTIVE));
        }

        String note = DetailSectionTitles.strategyNote(a, all, id -> null);

        assertTrue(note.endsWith("+2 more"), note);
        assertFalse(note.contains("S5"), "only the first three are named");
    }

    @Test
    void noStrategyMeansNoNote() {
        assertEquals("", DetailSectionTitles.strategyNote(null, List.of(), id -> null));
    }
}
