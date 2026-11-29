package com.neuralarc.ui;

import com.neuralarc.model.StrategyMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModeActivityTest {
    @Test
    void withLiveSelectedNothingRunsForPaper() {
        assertFalse(ModeActivity.runsFor(StrategyMode.PAPER, StrategyMode.LIVE));
        assertTrue(ModeActivity.runsFor(StrategyMode.LIVE, StrategyMode.LIVE));
    }

    @Test
    void liveKeepsRunningWhilePaperIsViewedSoItsStopsAreNeverUnwatched() {
        assertTrue(ModeActivity.runsFor(StrategyMode.PAPER, StrategyMode.PAPER));
        assertTrue(ModeActivity.runsFor(StrategyMode.LIVE, StrategyMode.PAPER));
    }

    @Test
    void paperIsNotCalledInLiveViewWhenLiveKeysAreSaved() {
        assertFalse(ModeActivity.runsFor(StrategyMode.PAPER, StrategyMode.LIVE, true));
    }

    @Test
    void paperRunsInPaperViewWhetherOrNotLiveKeysAreSaved() {
        assertTrue(ModeActivity.runsFor(StrategyMode.PAPER, StrategyMode.PAPER, true));
        assertTrue(ModeActivity.runsFor(StrategyMode.PAPER, StrategyMode.PAPER, false));
    }

    @Test
    void withNoLiveKeysPaperIsTheOnlyAccountSoItKeepsRunningInEitherView() {
        assertTrue(ModeActivity.runsFor(StrategyMode.PAPER, StrategyMode.LIVE, false));
    }

    @Test
    void liveAlwaysRunsRegardlessOfKeysOrView() {
        for (StrategyMode view : StrategyMode.values()) {
            assertTrue(ModeActivity.runsFor(StrategyMode.LIVE, view, true));
            assertTrue(ModeActivity.runsFor(StrategyMode.LIVE, view, false));
        }
    }
}
