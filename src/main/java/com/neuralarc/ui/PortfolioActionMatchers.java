package com.neuralarc.ui;

import com.neuralarc.model.PauseReason;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyStatus;
import com.neuralarc.util.BrokerOrderStatusUtil;

/**
 * Row predicates behind the portfolio bulk actions: which strategies a given action is allowed to
 * touch. Split out of {@link PortfolioActionsSupport} to keep that file within the class-size limit.
 */
final class PortfolioActionMatchers {
    private PortfolioActionMatchers() {
    }

    /**
     * A position just added whose entry limit buy has not filled at all: nothing held yet, its first buy
     * still working. Cancelling it only withdraws that entry.
     */
    static boolean hasUnfilledEntryBuy(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null || entry.strategy.status() != StrategyStatus.ACTIVE) {
            return false;
        }
        return entry.cachedPosition().getTotalShares() == 0
                && entry.strategy.currentState() == StrategyLifecycleState.BASE_BUY_PLACED;
    }

    /**
     * A position already held with a loss-level (averaging-down) buy working below it. Cancelling it
     * keeps the shares and their stop loss; only the extra buy is withdrawn.
     */
    static boolean hasPendingLossLevelBuy(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null || entry.strategy.status() != StrategyStatus.ACTIVE
                || entry.cachedPosition().getTotalShares() <= 0) {
            return false;
        }
        StrategyLifecycleState state = entry.strategy.currentState();
        return state == StrategyLifecycleState.BUY_LIMIT_1_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED;
    }

    /**
     * A live strategy whose downside protection can still fire: stop-loss monitoring armed, or a
     * stop-loss sell already working at the broker. Archived and completed rows have nothing to
     * cancel, and a row with no position has nothing to protect.
     */
    static boolean hasCancelableStopLoss(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        StrategyStatus status = entry.strategy.status();
        if (status != StrategyStatus.ACTIVE && status != StrategyStatus.PAUSED) {
            return false;
        }
        return entry.strategy.automatedStopLossEnabled()
                || entry.strategy.currentState() == StrategyLifecycleState.STOP_LOSS_ACTIVE;
    }

    static boolean hasCancelablePendingLimitBuy(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null || entry.strategy.status() != StrategyStatus.ACTIVE) {
            return false;
        }
        StrategyLifecycleState state = entry.strategy.currentState();
        return state == StrategyLifecycleState.BASE_BUY_PLACED
                || state == StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED;
    }

    static boolean hasCancelablePendingLimitSell(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null || entry.strategy.status() != StrategyStatus.ACTIVE) {
            return false;
        }
        StrategyLifecycleState state = entry.strategy.currentState();
        return state == StrategyLifecycleState.SELL_PLACED
                || state == StrategyLifecycleState.SELL_PARTIALLY_FILLED;
    }

    /**
     * A row the operator can clear off the grid in one sweep: a scanner recommendation whose base buy
     * was never placed, or a row cancelled by the user and waiting for a manual restart. Both are
     * inert - no shares, no working broker order - so removing them loses nothing still in play.
     *
     * <p>A user-paused row is deliberately excluded. Pausing is not abandoning, and such a row can
     * still hold a position; Clean Up Grids archives those once they hold nothing.
     */
    static boolean isCleanableGridRow(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        boolean pendingPlacement = PendingBaseBuyPlacementSupport.isPendingBaseBuyPlacement(entry.strategy);
        boolean cancelledByUser = entry.strategy.status() == StrategyStatus.PAUSED
                && entry.strategy.pauseReason() == PauseReason.MANUAL_LIMIT_BUY_CANCELED;
        if (!pendingPlacement && !cancelledByUser) {
            return false;
        }
        if (entry.cachedPosition().getTotalShares() != 0) {
            return false;
        }
        return !isPendingOrderState(entry.strategy.currentState());
    }

    static boolean isRemovableInactive(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        StrategyStatus status = entry.strategy.status();
        if (status == StrategyStatus.COMPLETED) {
            return true;
        }
        if (status == StrategyStatus.PAUSED) {
            PauseReason pauseReason = entry.strategy.pauseReason();
            return pauseReason == PauseReason.MANUAL_LIMIT_BUY_CANCELED
                    || pauseReason == PauseReason.USER_PAUSED;
        }
        return false;
    }

    /**
     * A trade that has finished: nothing is held any more and no broker order is still working.
     * These rows only clutter the active grids - their fills stay in trade history after archiving.
     */
    static boolean isClosedPosition(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        StrategyStatus status = entry.strategy.status();
        if (status == StrategyStatus.ARCHIVED) {
            return false;
        }
        // Any shares at all, long or short, are open exposure: never "closed".
        if (entry.cachedPosition().getTotalShares() != 0) {
            return false;
        }
        if (isPendingOrderState(entry.strategy.currentState())) {
            return false;
        }
        // A failed strategy that holds nothing is shown as "Position Closed" in the grid and is just as
        // finished; leaving it out made the action report "no closed positions" beside those rows.
        // Any buy it still has working is cancelled before it is archived.
        return status == StrategyStatus.COMPLETED
                || status == StrategyStatus.STOPPED
                || status == StrategyStatus.FAILED
                || entry.strategy.currentState() == StrategyLifecycleState.COMPLETED;
    }

    static boolean isResumeEligible(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        return entry.strategy.status() == StrategyStatus.PAUSED;
    }

    static boolean isEligibleForManualSell(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        StrategyStatus status = entry.strategy.status();
        if (status == StrategyStatus.COMPLETED
                || status == StrategyStatus.FAILED
                || status == StrategyStatus.STOPPED
                || status == StrategyStatus.ARCHIVED) {
            return false;
        }
        StrategyLifecycleState state = entry.strategy.currentState();
        if (isCanceledSellState(entry)) {
            return true;
        }
        return state != StrategyLifecycleState.COMPLETED
                && state != StrategyLifecycleState.FAILED
                && state != StrategyLifecycleState.STOPPED
                && state != StrategyLifecycleState.SELL_PLACED
                && state != StrategyLifecycleState.SELL_PARTIALLY_FILLED;
    }

    /**
     * A position whose working exit is the strategy's own target sell. Buying into it is safe: once
     * the buy fills, the engine resizes that sell to the new share count and reprices it from the new
     * average cost. Any other working exit — a manual, loss or close-position sell — is a deliberate
     * exit in progress and still blocks a buy.
     */
    static boolean isAverageDownIntoTargetSell(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        StrategyStatus status = entry.strategy.status();
        if (status != StrategyStatus.ACTIVE && status != StrategyStatus.PAUSED) {
            return false;
        }
        if (entry.strategy.currentState() != StrategyLifecycleState.SELL_PLACED) {
            return false;
        }
        StrategyTablePresenter.PendingOrderSummary sell = entry.cachedPendingLimitSell();
        return sell != null && sell.targetSell();
    }

    static boolean isCanceledSellState(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        StrategyLifecycleState state = entry.strategy.currentState();
        if (state != StrategyLifecycleState.SELL_PLACED && state != StrategyLifecycleState.SELL_PARTIALLY_FILLED) {
            return false;
        }
        String normalized = BrokerOrderStatusUtil.normalize(entry.strategy.latestOrderStatus());
        return "canceled".equals(normalized) || "cancelled".equals(normalized);
    }

    static boolean isExpired(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        if (!"expired".equals(BrokerOrderStatusUtil.normalize(entry.strategy.latestOrderStatus()))) {
            return false;
        }
        if (entry.strategy.status() == StrategyStatus.FAILED) {
            return true;
        }
        return entry.strategy.status() == StrategyStatus.ACTIVE && isPendingOrderState(entry.strategy.currentState());
    }

    static boolean isInvalidLocalRecord(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        String normalized = BrokerOrderStatusUtil.normalize(entry.strategy.latestOrderStatus());
        return entry.strategy.status() == StrategyStatus.FAILED
                && ("invalid".equals(normalized) || "invalid_local".equals(normalized));
    }

    static boolean isPendingOrderState(StrategyLifecycleState state) {
        return state == StrategyLifecycleState.BASE_BUY_PLACED
                || state == StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED
                || state == StrategyLifecycleState.SELL_PLACED
                || state == StrategyLifecycleState.SELL_PARTIALLY_FILLED;
    }

    static boolean isTradeHistoryRecord(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return false;
        }
        StrategyStatus status = entry.strategy.status();
        return status == StrategyStatus.ARCHIVED
                || status == StrategyStatus.COMPLETED
                || status == StrategyStatus.FAILED
                || status == StrategyStatus.STOPPED;
    }

    /**
     * A finished trade that holds nothing: the old "closed position", "inactive" and "expired" rows in one
     * definition. A paused row only counts once it is empty, so a position the operator paused is never
     * archived out from under them.
     */
    static boolean isFinishedAndEmpty(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null || entry.strategy.status() == StrategyStatus.ARCHIVED) {
            return false;
        }
        if (entry.cachedPosition().getTotalShares() != 0 || isPendingOrderState(entry.strategy.currentState())) {
            return false;
        }
        return isClosedPosition(entry)
                || isExpired(entry)
                || (isRemovableInactive(entry));
    }

    /**
     * A row that is active in name and recorded as having bought, while the broker holds no shares for it
     * and no order of its own is working. Nothing is being monitored: its status reads "No shares held at
     * the broker". Rows waiting on an order, or still showing shares, are never included.
     */
    static boolean isHoldingNothing(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null || entry.strategy.status() != StrategyStatus.ACTIVE) {
            return false;
        }
        if (entry.cachedPosition().getTotalShares() != 0) {
            return false;
        }
        StrategyLifecycleState state = entry.strategy.currentState();
        boolean recordedAsHolding = state == StrategyLifecycleState.BASE_BUY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_1_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_FILLED
                || state == StrategyLifecycleState.STOP_LOSS_ACTIVE
                || state == StrategyLifecycleState.PROFIT_HOLD_ACTIVE;
        return recordedAsHolding && entry.cachedPendingLimitSell() == null && entry.cachedPendingManualBuy() == null;
    }
}
