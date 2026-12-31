package com.neuralarc.ui;

import com.neuralarc.model.Position;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyStatus;
import com.neuralarc.util.Monetary;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Every open position the threshold sell could act on, before any rule is applied.
 *
 * <p>A position qualifies on the same rule the plain sell actions use: it holds shares and has no
 * sell already working or finished. The dialog filters this list by the operator's rule as they
 * type, so the grid always shows exactly what the rule would sell.
 */
final class ThresholdSellCandidates {
    private ThresholdSellCandidates() {
    }

    record Candidate(ManagedStrategy entry, String workspaceLabel) {
        Candidate {
            workspaceLabel = workspaceLabel == null ? "" : workspaceLabel;
        }

        String strategyId() {
            return entry.strategy.id();
        }

        String symbol() {
            return entry.strategy.symbol();
        }

        Position position() {
            return entry.cachedPosition();
        }

        int shares() {
            return position().getTotalShares();
        }

        BigDecimal averageCost() {
            return Monetary.round(position().getAverageCost());
        }

        BigDecimal lastPrice() {
            return Monetary.round(position().getLastPrice());
        }

        BigDecimal unrealizedPnl() {
            return Monetary.round(position().unrealizedPnl());
        }

        BigDecimal pnlPercent() {
            BigDecimal invested = position().totalInvested();
            if (invested == null || invested.signum() <= 0) {
                return Monetary.zero();
            }
            return unrealizedPnl().multiply(BigDecimal.valueOf(100)).divide(invested, 2, RoundingMode.HALF_UP);
        }

        /** What the shares are worth at the last price, i.e. what a fill near the market would raise. */
        BigDecimal estimatedProceeds() {
            return Monetary.round(position().getLastPrice().multiply(BigDecimal.valueOf(shares())));
        }
    }

    /** @return sellable open positions, biggest winner first, so the grid reads top-down by P&amp;L. */
    static List<Candidate> collect(List<ManagedStrategy> scope, Function<String, String> workspaceLabel) {
        return collect(scope, workspaceLabel, ThresholdSellCandidates::isSellable);
    }

    /** As {@link #collect}, but also the positions resting on their own target sell: see {@link #isHarvestable}. */
    static List<Candidate> collectForHarvest(List<ManagedStrategy> scope) {
        return collect(scope, id -> "", ThresholdSellCandidates::isHarvestable);
    }

    private static List<Candidate> collect(
            List<ManagedStrategy> scope,
            Function<String, String> workspaceLabel,
            Predicate<ManagedStrategy> eligible
    ) {
        if (scope == null) {
            return List.of();
        }
        return scope.stream()
                .filter(eligible)
                .map(entry -> new Candidate(
                        entry,
                        workspaceLabel == null ? "" : workspaceLabel.apply(entry.strategy.workspaceId())))
                .sorted(Comparator.comparing(Candidate::unrealizedPnl).reversed().thenComparing(Candidate::symbol))
                .toList();
    }

    /**
     * What a loss harvest may sell. A position whose only working sell is its own resting target is not
     * on its way out: that order sits above the price, and selling cancels it first. Other working sells
     * (manual, loss or close-position) are deliberate exits already in progress and stay out.
     */
    static boolean isHarvestable(ManagedStrategy entry) {
        return isSellable(entry)
                || (PortfolioActionMatchers.isAverageDownIntoTargetSell(entry)
                        && entry.cachedPosition().getTotalShares() > 0)
                || isSellWaiting(entry);
    }

    /** A sell other than the resting target that has not filled, on shares still held: it can be sent again. */
    static boolean isSellWaiting(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null || entry.cachedPendingLimitSell() == null
                || entry.cachedPendingLimitSell().targetSell()) {
            return false;
        }
        StrategyStatus status = entry.strategy.status();
        StrategyLifecycleState state = entry.strategy.currentState();
        return (status == StrategyStatus.ACTIVE || status == StrategyStatus.PAUSED)
                && (state == StrategyLifecycleState.SELL_PLACED || state == StrategyLifecycleState.SELL_PARTIALLY_FILLED)
                && entry.cachedPosition().getTotalShares() > 0;
    }

    static boolean isSellable(ManagedStrategy entry) {
        return PortfolioActionMatchers.isEligibleForManualSell(entry)
                && entry.cachedPosition().getTotalShares() > 0;
    }
}
