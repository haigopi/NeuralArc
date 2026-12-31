package com.neuralarc.ui;

import com.neuralarc.model.PauseReason;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Puts a strategy back to work when the broker proves it still has something to manage.
 *
 * <p>Two states strand a live position: a stale {@code FAILED}, and a {@code PAUSED} carrying
 * {@link PauseReason#SYSTEM_ERROR} — the app's own poll error, not a decision anyone made. Either way
 * the shares are still at the broker and nothing is watching their stop loss, which is the worst
 * state for a position to sit in. An operator's own pause is never touched.
 *
 * <p>A row the broker itself refused is different: recovering it sends the same order again. A symbol the
 * broker no longer trades is left failed; any other rejection is retried at most once per
 * {@link #REJECTION_RETRY_GAP}, so a refusal can never turn into a stream of orders.
 */
final class FailedStrategyExposureRecovery {
    static final Duration REJECTION_RETRY_GAP = Duration.ofMinutes(15);
    private static final Map<String, Instant> LAST_REJECTION_RETRY = new ConcurrentHashMap<>();

    private FailedStrategyExposureRecovery() {
    }

    /**
     * Whether a row is parked as failed (or a system-error pause) while the screen already knows it
     * holds shares. Such a row is excluded from polling, so nothing would ever clear the state on its
     * own; the periodic tick uses this to recover it from the position it is already displaying.
     */
    static boolean strandedWithShares(Strategy strategy, int cachedShares) {
        if (strategy == null || cachedShares <= 0 || refusedAsUntradable(strategy)) {
            return false;
        }
        return strategy.status() == StrategyStatus.FAILED
                || strategy.currentState() == StrategyLifecycleState.FAILED
                || (strategy.status() == StrategyStatus.PAUSED && strategy.pauseReason() == PauseReason.SYSTEM_ERROR);
    }

    /** The broker will not trade this symbol at all, so no order for it can succeed. */
    static boolean refusedAsUntradable(Strategy strategy) {
        String error = strategy == null || strategy.lastError() == null
                ? ""
                : strategy.lastError().toLowerCase(Locale.ROOT);
        return error.startsWith("broker rejected")
                && (error.contains("is not active") || error.contains("not tradable"));
    }

    static boolean recover(
            Strategy strategy,
            boolean hasPosition,
            boolean hasOpenOrder,
            String brokerOrderStatus
    ) {
        return recover(strategy, hasPosition, hasOpenOrder, brokerOrderStatus, Instant.now());
    }

    static boolean recover(
            Strategy strategy,
            boolean hasPosition,
            boolean hasOpenOrder,
            String brokerOrderStatus,
            Instant now
    ) {
        if (strategy == null || (!hasPosition && !hasOpenOrder)) {
            return false;
        }
        boolean staleFailedStatus = strategy.status() == StrategyStatus.FAILED;
        boolean staleFailedState = strategy.currentState() == StrategyLifecycleState.FAILED;
        // A system-error pause is the app's own failure, not the operator's choice, so a position that
        // survived it should go back to being managed rather than sit unwatched behind "System Error".
        boolean systemErrorPause = strategy.status() == StrategyStatus.PAUSED
                && strategy.pauseReason() == PauseReason.SYSTEM_ERROR;
        if (!staleFailedStatus && !staleFailedState && !systemErrorPause) {
            return false;
        }
        if (refusedAsUntradable(strategy) || retriedTooRecently(strategy, now)) {
            return false;
        }
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setPauseReason(PauseReason.NONE);
        if (staleFailedState || systemErrorPause) {
            strategy.setCurrentState(hasPosition ? StrategyLifecycleState.BASE_BUY_FILLED : StrategyLifecycleState.BASE_BUY_PLACED);
        }
        if (brokerOrderStatus != null && !brokerOrderStatus.isBlank()) {
            strategy.setLatestOrderStatus(brokerOrderStatus);
        } else if (hasPosition) {
            strategy.setLatestOrderStatus("filled");
        }
        strategy.clearLastError();
        strategy.setLastEvent(systemErrorPause
                ? "Resumed after a poll error: the broker still holds this position"
                : "Recovered active exposure from broker snapshot");
        return true;
    }

    /** Claims this window's one retry for a broker-rejected row. */
    private static boolean retriedTooRecently(Strategy strategy, Instant now) {
        if (strategy.lastError() == null || !strategy.lastError().startsWith("Broker rejected")) {
            return false;
        }
        Instant last = LAST_REJECTION_RETRY.get(strategy.id());
        if (last != null && now.isBefore(last.plus(REJECTION_RETRY_GAP))) {
            return true;
        }
        LAST_REJECTION_RETRY.put(strategy.id(), now);
        return false;
    }
}

