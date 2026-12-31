package com.neuralarc.ui;

import com.neuralarc.model.PauseReason;
import com.neuralarc.model.Position;
import com.neuralarc.model.ProfitHoldType;
import com.neuralarc.model.StopLossType;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.StrategyStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanUpGridsSelectionTest {
    private static ManagedStrategy row(String symbol, StrategyStatus status, StrategyLifecycleState state) {
        Strategy strategy = new Strategy(symbol + "-id", symbol + " Strategy", symbol, StrategyMode.LIVE, status, state,
                new BigDecimal("8.00"), 10, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, false, StopLossType.FIXED_PRICE,
                BigDecimal.ZERO, BigDecimal.ZERO, false, BigDecimal.ZERO, false, BigDecimal.ZERO, BigDecimal.ZERO,
                false, false, ProfitHoldType.PERCENT_TRAILING, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                false, 25, new BigDecimal("300.00"), 2, Instant.now(), Instant.now());
        return new ManagedStrategy(strategy);
    }

    private static ManagedStrategy withShares(ManagedStrategy entry, int shares) {
        Position position = new Position(entry.strategy.symbol());
        position.applyBuy(shares, new BigDecimal("8.00"));
        entry.setCachedPosition(position);
        return entry;
    }

    @Test
    void anActiveRowRecordedAsBoughtThatHoldsNothingIsCleanable() {
        // MOVE / SMX / WFF / ONEN / PPCB: "No shares held at the broker (recorded as Base Buy Filled)".
        ManagedStrategy ghost = row("MOVE", StrategyStatus.ACTIVE, StrategyLifecycleState.BASE_BUY_FILLED);

        assertEquals(Optional.of(CleanUpGridsSelection.Kind.NOTHING_HELD), CleanUpGridsSelection.classify(ghost));
    }

    @Test
    void aRowThatHoldsSharesIsNeverCleanable() {
        for (StrategyLifecycleState state : List.of(StrategyLifecycleState.BASE_BUY_FILLED,
                StrategyLifecycleState.STOP_LOSS_ACTIVE, StrategyLifecycleState.PROFIT_HOLD_ACTIVE)) {
            ManagedStrategy held = withShares(row("NVDA", StrategyStatus.ACTIVE, state), 10);

            assertEquals(Optional.empty(), CleanUpGridsSelection.classify(held), state.name());
        }
    }

    @Test
    void aRowWaitingOnAnOrderIsNeverCleanable() {
        for (StrategyLifecycleState state : List.of(StrategyLifecycleState.BASE_BUY_PLACED,
                StrategyLifecycleState.BUY_LIMIT_1_PLACED, StrategyLifecycleState.SELL_PLACED)) {
            assertEquals(Optional.empty(),
                    CleanUpGridsSelection.classify(row("AAPL", StrategyStatus.ACTIVE, state)), state.name());
        }
    }

    @Test
    void aCompletedTradeHoldingNothingIsFinishedButOneHoldingSharesIsNot() {
        ManagedStrategy done = row("AMZN", StrategyStatus.COMPLETED, StrategyLifecycleState.COMPLETED);
        ManagedStrategy stillHeld = withShares(row("ZS", StrategyStatus.COMPLETED, StrategyLifecycleState.COMPLETED), 5);

        assertEquals(Optional.of(CleanUpGridsSelection.Kind.FINISHED), CleanUpGridsSelection.classify(done));
        assertEquals(Optional.empty(), CleanUpGridsSelection.classify(stillHeld), "shares are open exposure");
    }

    @Test
    void aFailedRowHoldingNothingIsFinished() {
        assertEquals(Optional.of(CleanUpGridsSelection.Kind.FINISHED),
                CleanUpGridsSelection.classify(row("CRDO", StrategyStatus.FAILED, StrategyLifecycleState.FAILED)));
    }

    @Test
    void aRowTheOperatorCancelledNeverReachedTheBrokerAndIsDeleted() {
        ManagedStrategy cancelled = row("WFF", StrategyStatus.PAUSED, StrategyLifecycleState.PAUSED);
        cancelled.strategy.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);

        assertEquals(Optional.of(CleanUpGridsSelection.Kind.NEVER_PLACED), CleanUpGridsSelection.classify(cancelled));
        assertTrue(CleanUpGridsSelection.Kind.NEVER_PLACED.deletes());
        assertTrue(CleanUpGridsSelection.Kind.NOTHING_HELD.deletes());
        assertTrue(!CleanUpGridsSelection.Kind.FINISHED.deletes(), "finished trades keep their history");
    }

    @Test
    void aPositionThePausedOperatorStillHoldsIsNotArchivedOutFromUnderThem() {
        // The old Remove Inactive List archived any user-paused row, even one holding a position.
        ManagedStrategy paused = withShares(row("NVDA", StrategyStatus.PAUSED, StrategyLifecycleState.PAUSED), 10);
        paused.strategy.setPauseReason(PauseReason.USER_PAUSED);

        assertEquals(Optional.empty(), CleanUpGridsSelection.classify(paused));
    }

    @Test
    void anArchivedRowIsNotClutterAgain() {
        assertEquals(Optional.empty(),
                CleanUpGridsSelection.classify(row("OLD", StrategyStatus.ARCHIVED, StrategyLifecycleState.STOPPED)));
    }

    @Test
    void eachRowFallsInAtMostOneKindAndCountsMatchWhatATickWillTouch() {
        List<ManagedStrategy> rows = List.of(
                row("MOVE", StrategyStatus.ACTIVE, StrategyLifecycleState.BASE_BUY_FILLED),
                row("SMX", StrategyStatus.ACTIVE, StrategyLifecycleState.BASE_BUY_FILLED),
                row("AMZN", StrategyStatus.COMPLETED, StrategyLifecycleState.COMPLETED),
                withShares(row("NVDA", StrategyStatus.ACTIVE, StrategyLifecycleState.BASE_BUY_FILLED), 10));

        Map<CleanUpGridsSelection.Kind, List<ManagedStrategy>> byKind = CleanUpGridsSelection.group(rows);
        Map<CleanUpGridsSelection.Kind, Integer> counts = CleanUpGridsSelection.counts(byKind);

        assertEquals(2, counts.get(CleanUpGridsSelection.Kind.NOTHING_HELD));
        assertEquals(1, counts.get(CleanUpGridsSelection.Kind.FINISHED));
        assertEquals(0, counts.get(CleanUpGridsSelection.Kind.NEVER_PLACED));
        assertEquals(3, byKind.values().stream().mapToInt(List::size).sum(), "the held position is in no kind");
    }

    @Test
    void staleTicksForEmptyKindsAreDropped() {
        Map<CleanUpGridsSelection.Kind, Integer> counts = Map.of(
                CleanUpGridsSelection.Kind.FINISHED, 2, CleanUpGridsSelection.Kind.NOTHING_HELD, 0,
                CleanUpGridsSelection.Kind.NEVER_PLACED, 0);

        assertEquals(EnumSet.of(CleanUpGridsSelection.Kind.FINISHED),
                CleanUpGridsSelection.effective(EnumSet.allOf(CleanUpGridsSelection.Kind.class), counts));
        assertEquals(EnumSet.noneOf(CleanUpGridsSelection.Kind.class), CleanUpGridsSelection.effective(null, counts));
    }
}
