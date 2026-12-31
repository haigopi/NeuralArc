package com.neuralarc.ui;

import com.neuralarc.model.FundsWaitStatus;
import com.neuralarc.model.PauseReason;
import com.neuralarc.model.Position;
import com.neuralarc.model.ProfitControlMode;
import com.neuralarc.model.ProfitHoldType;
import com.neuralarc.model.StopLossType;
import com.neuralarc.analytics.PlannedEntryPrice;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyEntrySource;
import com.neuralarc.service.ProfitHoldExitPricing;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyStatus;
import com.neuralarc.model.ThresholdType;
import com.neuralarc.util.BrokerOrderStatusUtil;
import com.neuralarc.util.Monetary;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

public final class StrategyTablePresenter {
    /** Broker shares a strategy's own orders cannot explain; zero unless the frame wires it up. */
    private final java.util.function.ToIntFunction<Strategy> untrackedSharesResolver;

    public StrategyTablePresenter() {
        this(strategy -> 0);
    }

    public StrategyTablePresenter(java.util.function.ToIntFunction<Strategy> untrackedSharesResolver) {
        this.untrackedSharesResolver = untrackedSharesResolver == null ? strategy -> 0 : untrackedSharesResolver;
    }

    /** Resolves a workspace id to its name, or null; set by the frame so Smart Picks rows name their workspace. */
    private java.util.function.Function<String, String> workspaceNames = ignored -> null;

    public void setWorkspaceNameLookup(java.util.function.Function<String, String> lookup) {
        this.workspaceNames = lookup == null ? ignored -> null : lookup;
    }
    public String formatLifecycleStateForDisplay(StrategyLifecycleState state) {
        if (state == null) {
            return "";
        }
        return switch (state) {
            case CREATED -> "Created";
            case VALIDATED -> "Validated";
            case BASE_BUY_PLACED -> "Limit Base Buy Placed";
            case BASE_BUY_PARTIALLY_FILLED -> "Limit Base Buy Partially Filled";
            case BASE_BUY_FILLED -> "Base Buy Filled";
            case BUY_LIMIT_1_PLACED -> "Limit Buy 1 Placed";
            case BUY_LIMIT_1_PARTIALLY_FILLED -> "Limit Buy 1 Partially Filled";
            case BUY_LIMIT_1_FILLED -> "Buy Limit 1 Filled";
            case BUY_LIMIT_2_PLACED -> "Limit Buy 2 Placed";
            case BUY_LIMIT_2_PARTIALLY_FILLED -> "Limit Buy 2 Partially Filled";
            case BUY_LIMIT_2_FILLED -> "Buy Limit 2 Filled";
            case STOP_LOSS_ACTIVE -> "Stop Loss Active";
            case PROFIT_HOLD_ACTIVE -> "Profit Hold Active";
            case SELL_PLACED -> "Limit Sell Placed";
            case SELL_PARTIALLY_FILLED -> "Limit Sell Partially Filled";
            case QUEUED_FOR_OPEN -> "Queued For Open";
            case COMPLETED -> "Completed";
            case PAUSED -> "Canceled";
            case FAILED -> "Position Closed";
            case STOPPED -> "Stopped";
        };
    }

    public String displayStatusLabel(
            Strategy strategy,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError
    ) {
        return displayStatusLabel(strategy, null, marketClosedSuppressed, waitingForFill, queueableSessionError);
    }

    public String displayStatusLabel(
            Strategy strategy,
            Position position,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError
    ) {
        return displayStatusLabel(strategy, position, marketClosedSuppressed, waitingForFill, queueableSessionError, true);
    }

    public String displayStatusLabel(
            Strategy strategy,
            Position position,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError,
            boolean brokerUnavailableActive
    ) {
        return displayStatusLabel(
                strategy,
                position,
                marketClosedSuppressed,
                waitingForFill,
                queueableSessionError,
                brokerUnavailableActive,
                null,
                (PendingOrderSummary) null
        );
    }

    public String displayStatusLabel(
            Strategy strategy,
            Position position,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError,
            boolean brokerUnavailableActive,
            BigDecimal realizedPnl
    ) {
        return displayStatusLabel(
                strategy,
                position,
                marketClosedSuppressed,
                waitingForFill,
                queueableSessionError,
                brokerUnavailableActive,
                realizedPnl,
                null,
                null
        );
    }

    /**
     * The base buy a waiting recommendation would be placed at. The stored price was fixed when the
     * scan ran; if the market has since dropped under it, the order is placed under the market, so the
     * label never advertises a buy above the current price.
     */
    private static BigDecimal displayedBaseBuy(Strategy strategy, Position position) {
        BigDecimal stored = strategy.baseBuyLimitPrice();
        BigDecimal last = position == null ? null : position.getLastPrice();
        if (last == null || last.signum() <= 0 || StrategyEntrySource.isManuallyAdded(strategy)) {
            return stored;
        }
        return PlannedEntryPrice.belowMarket(stored, last);
    }

    public String displayStatusLabel(
            Strategy strategy,
            Position position,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError,
            boolean brokerUnavailableActive,
            BigDecimal realizedPnl,
            BigDecimal lastSellPrice
    ) {
        return displayStatusLabel(
                strategy,
                position,
                marketClosedSuppressed,
                waitingForFill,
                queueableSessionError,
                brokerUnavailableActive,
                realizedPnl,
                lastSellPrice,
                null
        );
    }

    public String displayStatusLabel(
            Strategy strategy,
            Position position,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError,
            boolean brokerUnavailableActive,
            BigDecimal realizedPnl,
            PendingOrderSummary pendingManualBuy
    ) {
        return displayStatusLabel(
                strategy,
                position,
                marketClosedSuppressed,
                waitingForFill,
                queueableSessionError,
                brokerUnavailableActive,
                realizedPnl,
                null,
                pendingManualBuy
        );
    }

    public String displayStatusLabel(
            Strategy strategy,
            Position position,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError,
            boolean brokerUnavailableActive,
            BigDecimal realizedPnl,
            BigDecimal lastSellPrice,
            PendingOrderSummary pendingManualBuy
    ) {
        return displayStatusLabel(
                strategy,
                position,
                marketClosedSuppressed,
                waitingForFill,
                queueableSessionError,
                brokerUnavailableActive,
                realizedPnl,
                lastSellPrice,
                pendingManualBuy,
                null
        );
    }

    public String displayStatusLabel(
            Strategy strategy,
            Position position,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError,
            boolean brokerUnavailableActive,
            BigDecimal realizedPnl,
            BigDecimal lastSellPrice,
            PendingOrderSummary pendingLimitBuy,
            PendingOrderSummary pendingLimitSell
    ) {
        String label = statusLabelBeforeFundsNote(strategy, position, marketClosedSuppressed, waitingForFill,
                queueableSessionError, brokerUnavailableActive, realizedPnl, lastSellPrice, pendingLimitBuy, pendingLimitSell);
        if (strategy == null || strategy.status() != StrategyStatus.ACTIVE || !FundsWaitStatus.isWaiting(strategy)) {
            return label;
        }
        // A held position keeps its normal status (exits are still being watched) with the wait added; a
        // strategy with nothing bought yet has no other status worth showing, so the wait is the status.
        return position != null && position.getTotalShares() > 0
                ? label + " | Buy waiting for funds"
                : "Waiting for funds - the buy is placed automatically once buying power allows";
    }

    private String statusLabelBeforeFundsNote(
            Strategy strategy,
            Position position,
            boolean marketClosedSuppressed,
            boolean waitingForFill,
            boolean queueableSessionError,
            boolean brokerUnavailableActive,
            BigDecimal realizedPnl,
            BigDecimal lastSellPrice,
            PendingOrderSummary pendingLimitBuy,
            PendingOrderSummary pendingLimitSell
    ) {
        if (strategy == null) {
            return "";
        }
        // An unfilled harvest sell says so whatever else the row is doing: its loss is not booked yet.
        if (pendingLimitSell != null && pendingLimitSell.lossHarvest()
                && (strategy.status() == StrategyStatus.ACTIVE || strategy.status() == StrategyStatus.PAUSED)) {
            return prependHeldPosition(position, limitSellPendingLabel(pendingLimitSell));
        }
        if (StrategyRecommendationMarkers.isScannerRecommendationRow(strategy)) {
            return "Base buy pending to place order @ $" + displayedBaseBuy(strategy, position).toPlainString();
        }
        if ("QUEUED_FOR_OPEN".equalsIgnoreCase(strategy.latestOrderStatus())) {
            return "Queued For Open";
        }
        if (strategy.status() == StrategyStatus.ARCHIVED) {
            return "Archived";
        }
        if (strategy.status() == StrategyStatus.ACTIVE
                && strategy.pauseReason() == PauseReason.MANUAL_MARKET_CLOSED_OVERRIDE
                && marketClosedSuppressed) {
            return formatLifecycleStateForDisplay(strategy.currentState()) + " (Market Closed)";
        }
        if (strategy.status() == StrategyStatus.PAUSED
                && strategy.pauseReason() == PauseReason.AUTO_MARKET_CLOSED
                && marketClosedSuppressed) {
            return "Auto Paused (Market Closed)";
        }
        if (strategy.status() == StrategyStatus.PAUSED && strategy.pauseReason() == PauseReason.USER_PAUSED) {
            return "Canceled";
        }
        if (strategy.status() == StrategyStatus.PAUSED
                && strategy.pauseReason() == PauseReason.MANUAL_LIMIT_BUY_CANCELED) {
            return "Cancelled by user. Waiting for manual restart.";
        }
        if (strategy.status() == StrategyStatus.PAUSED && strategy.pauseReason() == PauseReason.SYSTEM_ERROR) {
            // Naming the error is the difference between "something went wrong" and knowing whether to
            // wait for a rate limit to pass or to go and look at the symbol.
            String reason = strategy.lastError() == null ? "" : strategy.lastError().trim();
            return reason.isEmpty() ? "Paused (System Error)" : "Paused (System Error: " + reason + ")";
        }
        if (strategy.status() == StrategyStatus.FAILED && queueableSessionError) {
            return "Queued For Open";
        }
        if (strategy.status() == StrategyStatus.FAILED) {
            String normalized = BrokerOrderStatusUtil.normalize(strategy.latestOrderStatus());
            if ("invalid".equals(normalized) || "invalid_local".equals(normalized)) {
                return "Invalid - not found at broker";
            }
            if ("expired".equals(normalized)) {
                return expiredStatusLabel(strategy);
            }
        }
        if ((strategy.status() == StrategyStatus.FAILED || strategy.currentState() == StrategyLifecycleState.FAILED)
                && position != null && position.getTotalShares() > 0) {
            // The broker still holds shares, so "Position Closed" would be untrue; recovery restores the row.
            return FailedStrategyExposureRecovery.refusedAsUntradable(strategy)
                    ? "Position Held (Not Tradable at Broker)"
                    : "Position Held (Recovering)";
        }
        String completedLabel = completedBookedStatusLabel(strategy, realizedPnl, lastSellPrice);
        if (!completedLabel.isBlank()) {
            return completedLabel;
        }
        String lifecycle = appendPlacedQuantity(
                formatLifecycleStateForDisplay(strategy.currentState()),
                strategy,
                position
        );
        String normalizedStatus = BrokerOrderStatusUtil.normalize(strategy.latestOrderStatus());
        if (strategy.status() == StrategyStatus.ACTIVE
                && brokerUnavailableActive
                && isBrokerUnavailableStatus(normalizedStatus)) {
            return lifecycle + " (Retrying: Unable to reach broker)";
        }
        if (strategy.status() == StrategyStatus.ACTIVE
                && waitingForFill
                && strategy.latestOrderStatus() != null
                && !strategy.latestOrderStatus().isBlank()
                && (isManualBuyLatest(strategy) || pendingLimitBuy != null)
                && !isBrokerUnavailableStatus(normalizedStatus)) {
            String pendingLabel = manualBuyPendingLabel(strategy, pendingLimitBuy)
                    + " (" + BrokerOrderStatusUtil.displayLabel(strategy.latestOrderStatus()) + ")";
            return prependHeldPosition(position, pendingLabel);
        }
        if (strategy.status() == StrategyStatus.ACTIVE
                && hasOpenPosition(position)
                && pendingLimitBuy != null
                && pendingLimitSell != null) {
            // Both orders are working: lead with the side the trend points at. Under the average cost the
            // next move is the loss buy; at or above it, the sell.
            BigDecimal last = position.getLastPrice();
            BigDecimal average = position.getAverageCost();
            if (!pendingLimitBuy.manualBuy() && last != null && average != null && last.signum() > 0 && average.signum() > 0) {
                return prependHeldPosition(position, last.compareTo(average) < 0
                        ? combinedPendingBuyLabel(pendingLimitBuy)
                        : limitSellPendingLabel(pendingLimitSell));
            }
            return prependHeldPosition(
                    position,
                    limitSellPendingLabel(pendingLimitSell) + " + " + combinedPendingBuyLabel(pendingLimitBuy)
            );
        }
        if (strategy.status() == StrategyStatus.ACTIVE
                && waitingForFill
                && strategy.latestOrderStatus() != null
                && !strategy.latestOrderStatus().isBlank()
                && !isBrokerUnavailableStatus(normalizedStatus)) {
            return lifecycle + " (" + BrokerOrderStatusUtil.displayLabel(strategy.latestOrderStatus()) + ")";
        }
        if (strategy.status() == StrategyStatus.ACTIVE && isWaitingForNextRule(strategy.currentState())) {
            String activeRule = resolveActiveRuleLabel(strategy, position);
            // A row recorded as holding shares while the broker snapshot shows none must not read as a live
            // position being watched: its records and the broker disagree, and the label says so.
            boolean knownEmpty = position != null && position.getTotalShares() <= 0;
            String monitoring = activeRule.isBlank()
                    ? (knownEmpty
                    ? "No shares held at the broker (recorded as " + lifecycle + ")"
                    : lifecycle + " - Monitoring next configured rule")
                    : activeRule;
            return monitoring + averagedInDescription(strategy, position)
                    + UntrackedShares.note(untrackedSharesResolver.applyAsInt(strategy));
        }
        return lifecycle;
    }

    /**
     * The blended price an averaged-down position is now carried at. Only shown once the position
     * holds more than the base buy quantity — i.e. a loss buy, manual buy, or average-down actually
     * added to it. For an un-averaged entry the average cost is just the entry price, so repeating
     * it next to every active rule would be noise.
     */
    private String averagedInDescription(Strategy strategy, Position position) {
        if (strategy == null || position == null || position.getTotalShares() <= 0) {
            return "";
        }
        if (position.getTotalShares() <= Math.max(0, strategy.baseBuyQuantity())) {
            return "";
        }
        BigDecimal averageCost = position.getAverageCost();
        if (averageCost == null || averageCost.compareTo(BigDecimal.ZERO) <= 0) {
            return "";
        }
        return " | Averaged in @ $" + Monetary.round(averageCost).toPlainString()
                + " x" + position.getTotalShares();
    }

    private String completedBookedStatusLabel(Strategy strategy, BigDecimal realizedPnl, BigDecimal lastSellPrice) {
        if (strategy == null
                || strategy.status() != StrategyStatus.COMPLETED
                || strategy.currentState() != StrategyLifecycleState.COMPLETED) {
            return "";
        }
        BigDecimal booked = realizedPnl == null ? BigDecimal.ZERO : Monetary.round(realizedPnl);
        String sellPrice = bookedSellPriceDescription(lastSellPrice);
        String completedPrefix = completedPrefix(strategy);
        if (booked.compareTo(BigDecimal.ZERO) > 0) {
            return completedPrefix + "Profit Booked $" + booked.toPlainString() + sellPrice;
        }
        if (booked.compareTo(BigDecimal.ZERO) < 0) {
            return completedPrefix + "Loss Booked $" + booked.abs().toPlainString() + sellPrice;
        }
        return "Completed";
    }

    private String completedPrefix(Strategy strategy) {
        String rule = strategy == null ? null : strategy.lastTriggeredRuleType();
        if ("TARGET_SELL".equalsIgnoreCase(rule) || "SELL_RULE".equalsIgnoreCase(rule)) {
            return "Sell Trigger Completed - ";
        }
        return "Completed - ";
    }

    private String bookedSellPriceDescription(BigDecimal lastSellPrice) {
        if (lastSellPrice == null || lastSellPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return "";
        }
        return " @ $" + Monetary.round(lastSellPrice).toPlainString();
    }

    private String expiredStatusLabel(Strategy strategy) {
        String waitingRule = expiredWaitingRuleLabel(strategy);
        String autoExtension = expiredAutoExtensionLabel(strategy);
        String rulesSuffix = rulesSetSuffix(strategy);
        if (waitingRule.isBlank()) {
            return "Expired for @" + priceExample(strategy.baseBuyLimitPrice()) + " - " + autoExtension + rulesSuffix;
        }
        return "Expired (" + waitingRule + " - waiting to fill) - " + autoExtension + rulesSuffix;
    }

    private String rulesSetSuffix(Strategy strategy) {
        String summary = configuredRulesSummary(strategy);
        return summary.isBlank() ? "" : " | Rules: " + summary;
    }

    /** Every rule configured on the strategy, for display alongside a terminal/expired status where the pending order alone doesn't explain the full setup. */
    private String configuredRulesSummary(Strategy strategy) {
        List<String> parts = new ArrayList<>();
        if (strategy.baseBuyQuantity() > 0 && strategy.baseBuyLimitPrice().compareTo(BigDecimal.ZERO) > 0) {
            parts.add("Base Buy " + strategy.baseBuyQuantity() + " @ $" + strategy.baseBuyLimitPrice().toPlainString());
        }
        if (hasConfiguredBuyLimit1(strategy)) {
            parts.add("Buy Limit 1 " + strategy.buyLimit1Quantity() + " @ $" + strategy.buyLimit1Price().toPlainString());
        }
        if (hasConfiguredBuyLimit2(strategy)) {
            parts.add("Buy Limit 2 " + strategy.buyLimit2Quantity() + " @ $" + strategy.buyLimit2Price().toPlainString());
        }
        if (strategy.automatedStopLossEnabled()) {
            parts.add("Stop Loss" + stopLossDescription(strategy));
        }
        if (strategy.targetSellEnabled()) {
            parts.add("Target Sell" + priceDescription(" @ $", strategy.targetSellPrice()));
        }
        if (strategy.profitHoldEnabled()) {
            parts.add("Profit Hold" + profitHoldDescription(strategy));
        }
        if (strategy.profitControlMode() == ProfitControlMode.AUTOMATIC_STOP_SELL) {
            parts.add("Automatic Stop Sell" + automaticStopSellThresholdDescription(strategy));
        }
        return String.join("; ", parts);
    }

    private String expiredAutoExtensionLabel(Strategy strategy) {
        if (strategy.resubmitOnExpiryEnabled()) {
            return "auto extension enabled; after polling or closed-market refresh detects expiry, "
                    + "a guarded base limit buy can be reposted. Example: base "
                    + priceExample(strategy.baseBuyLimitPrice())
                    + " is kept when quote/previous close/yesterday low are above it; weak indicators reduce it by "
                    + percentExample(strategy.baseBuyRepostReductionPercent())
                    + " and it is never increased automatically";
        }
        return "no auto extension set; manual reposition required";
    }

    private String priceExample(BigDecimal value) {
        BigDecimal rounded = Monetary.round(value);
        if (rounded.compareTo(BigDecimal.ZERO) <= 0) {
            return "price";
        }
        return "$" + rounded.toPlainString();
    }

    private String percentExample(BigDecimal value) {
        BigDecimal rounded = Monetary.round(value);
        if (rounded.compareTo(BigDecimal.ZERO) <= 0) {
            rounded = new BigDecimal("2.00");
        }
        return rounded.toPlainString() + "%";
    }

    private String expiredWaitingRuleLabel(Strategy strategy) {
        StrategyLifecycleState state = strategy.currentState();
        if (isPendingOrderState(state)) {
            return formatLifecycleStateForDisplay(state);
        }
        String rule = strategy.lastTriggeredRuleType() == null
                ? ""
                : strategy.lastTriggeredRuleType().trim().toUpperCase();
        return switch (rule) {
            case "BUY_RULE", "BASE_BUY" -> formatLifecycleStateForDisplay(StrategyLifecycleState.BASE_BUY_PLACED);
            case "LOSS_BUY_RULE", "BUY_LIMIT_1" -> formatLifecycleStateForDisplay(StrategyLifecycleState.BUY_LIMIT_1_PLACED);
            case "LOSS_INVESTMENT_BUY_RULE", "BUY_LIMIT_2" -> formatLifecycleStateForDisplay(StrategyLifecycleState.BUY_LIMIT_2_PLACED);
            case "SELL_RULE", "TARGET_SELL" -> formatLifecycleStateForDisplay(StrategyLifecycleState.SELL_PLACED);
            case "STOP_LOSS_RULE", "STOP_LOSS" -> "Stop Loss Sell";
            case "PROFIT_EXIT", "ALPACA_TRAILING_STOP" -> "Profit Exit Sell";
            case "LOSS_EXIT" -> "Loss Exit Sell";
            case "MANUAL_BUY" -> "Manual Market Buy";
            case "MANUAL_EXIT", "CLOSE_POSITION" -> "Manual Exit Sell";
            default -> "";
        };
    }

    /** Keep an already-filled position visible alongside a separate pending limit-buy order on the same row. */
    private String prependHeldPosition(Position position, String label) {
        int shares = position == null ? 0 : position.getTotalShares();
        if (shares > 0) {
            return "Position: " + shares + " filled — " + label;
        }
        return label;
    }

    private boolean isManualBuyLatest(Strategy strategy) {
        return strategy.lastTriggeredRuleType() != null
                && "MANUAL_BUY".equalsIgnoreCase(strategy.lastTriggeredRuleType().trim());
    }

    private String manualBuyPendingLabel(Strategy strategy, PendingOrderSummary pendingManualBuy) {
        String event = strategy.lastEvent() == null ? "" : strategy.lastEvent().toLowerCase();
        String orderDetails = pendingOrderDetails(pendingManualBuy);
        if (event.contains("limit")) {
            return "Manual Limit Buy Pending Fill" + orderDetails;
        }
        if (event.contains("market")) {
            return "Manual Market Buy Pending Fill" + orderDetails;
        }
        return "Manual Buy Pending Fill" + orderDetails;
    }

    private String limitBuyPendingLabel(PendingOrderSummary pendingOrder) {
        return "Limit Buy Pending" + pendingOrderDetails(pendingOrder);
    }

    private String combinedPendingBuyLabel(PendingOrderSummary pendingOrder) {
        if (pendingOrder == null) {
            return "";
        }
        if (pendingOrder.manualBuy()) {
            return "Manual Limit Buy Pending Fill" + pendingOrderDetails(pendingOrder);
        }
        return limitBuyPendingLabel(pendingOrder);
    }

    private String limitSellPendingLabel(PendingOrderSummary pendingOrder) {
        return (pendingOrder != null && pendingOrder.lossHarvest() ? "Pending Loss Harvest Fill" : "Limit Sell Pending")
                + pendingOrderDetails(pendingOrder);
    }

    private String pendingOrderDetails(PendingOrderSummary pendingOrder) {
        if (pendingOrder == null) {
            return "";
        }
        BigDecimal price = pendingOrder.limitPrice();
        BigDecimal quantity = pendingOrder.quantity();
        String quantityText = quantity != null && quantity.compareTo(BigDecimal.ZERO) > 0
                ? "/" + quantity.stripTrailingZeros().toPlainString()
                : "";
        if (price != null && price.compareTo(BigDecimal.ZERO) > 0) {
            return " - @ $" + price.toPlainString() + quantityText;
        }
        if (!quantityText.isBlank()) {
            return " - Qty " + quantityText.substring(1);
        }
        return "";
    }

    private boolean isPendingOrderState(StrategyLifecycleState state) {
        return state == StrategyLifecycleState.BASE_BUY_PLACED
                || state == StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED             || state == StrategyLifecycleState.SELL_PLACED
                || state == StrategyLifecycleState.SELL_PARTIALLY_FILLED;
    }

    private boolean hasOpenPosition(Position position) {
        return position != null && position.getTotalShares() > 0;
    }

    private String resolveActiveRuleLabel(Strategy strategy, Position position) {
        if (!isProfitablePosition(position) && (position == null || position.getTotalShares() <= 0)) {
            return configuredActiveRuleLabel(strategy, position);
        }
        // Trading below the average entry, the next move is the loss buy level that is armed, not the
        // profit exit: a profit rule can't fire until price climbs back above cost.
        if (isLosingPosition(position)) {
            String lossBuy = nextLossBuyLabel(strategy);
            if (!lossBuy.isBlank()) {
                return lossBuy + currentPriceDescription(position);
            }
        }
        if (strategy.profitControlMode() == ProfitControlMode.PROFIT_HOLD && strategy.profitHoldEnabled()) {
            return profitHoldStatusLabel(strategy, position) + currentPriceDescription(position);
        }
        if (isProfitablePosition(position) && strategy.targetSellEnabled()) {
            return "Sell trigger active"
                    + priceDescription(" @ $", strategy.targetSellPrice())
                    + " - monitoring for sell trigger";
        }
        if (strategy.automatedStopLossEnabled()) {
            return "Stop loss active"
                    + priceDescription(" @ $", strategy.stopLossPrice())
                    + " - monitoring downside protection";
        }
        return configuredActiveRuleLabel(strategy, position);
    }

    private String configuredActiveRuleLabel(Strategy strategy, Position position) {
        String configured = configuredRuleLabel(strategy);
        if (configured.isBlank()) {
            return configured;
        }
        // An exit rule with nothing to exit is worth saying out loud: a row that sold out, or whose
        // shares sit on another row for the same symbol, otherwise reads as a live position being
        // watched. The rule is still set, so the label keeps it and names what is missing.
        //
        // Only when a position was actually supplied: callers that ask for a label without one (the
        // strategy dialog, the tooltips) know nothing about holdings, and must not be made to claim
        // there are none.
        boolean knownEmpty = position != null && position.getTotalShares() <= 0;
        return isExitRuleLabel(configured) && knownEmpty && !isOpeningPosition(strategy)
                ? configured.replace(" - monitoring", " (no shares held) - monitoring")
                : configured;
    }

    private String configuredRuleLabel(Strategy strategy) {
        String sellTriggerOnly = sellTriggerOnlyLabel(strategy);
        if (!sellTriggerOnly.isBlank()) {
            return sellTriggerOnly;
        }
        return switch (strategy.currentState()) {
            case BASE_BUY_FILLED -> hasConfiguredBuyLimit1(strategy)
                    ? buyLimitActiveLabel("Buy limit 1", strategy.buyLimit1Price())
                    : configuredExitRuleLabel(strategy);
            case BUY_LIMIT_1_FILLED -> hasConfiguredBuyLimit2(strategy)
                    ? buyLimitActiveLabel("Buy limit 2", strategy.buyLimit2Price())
                    : configuredExitRuleLabel(strategy);
            case BUY_LIMIT_2_FILLED, STOP_LOSS_ACTIVE, PROFIT_HOLD_ACTIVE -> configuredExitRuleLabel(strategy);
            default -> "";
        };
    }

    /** True for the labels that describe getting out of a position rather than into one. */
    private static boolean isExitRuleLabel(String label) {
        return label.startsWith("Sell trigger active")
                || label.startsWith("Stop loss active")
                || label.startsWith("Automatic stop sell active")
                || label.startsWith("Profit Hold");
    }

    /**
     * An entry that is working or queued: the row is on its way into a position, not out of one.
     *
     * <p>Keyed on the lifecycle state rather than the status, because an entry can be working while
     * the strategy is paused — a manual cancel awaiting restart still has a price worth showing.
     */
    private static boolean isOpeningPosition(Strategy strategy) {
        if (strategy == null) {
            return false;
        }
        return switch (strategy.currentState()) {
            case BASE_BUY_PLACED, BASE_BUY_PARTIALLY_FILLED, QUEUED_FOR_OPEN,
                 BUY_LIMIT_1_PLACED, BUY_LIMIT_1_PARTIALLY_FILLED,
                 BUY_LIMIT_2_PLACED, BUY_LIMIT_2_PARTIALLY_FILLED -> true;
            default -> false;
        };
    }

    private String configuredExitRuleLabel(Strategy strategy) {
        if (strategy.currentState() == StrategyLifecycleState.STOP_LOSS_ACTIVE && strategy.automatedStopLossEnabled()) {
            return "Stop loss active" + stopLossDescription(strategy) + " - monitoring downside protection";
        }
        if (strategy.profitControlMode() == ProfitControlMode.PROFIT_HOLD && strategy.profitHoldEnabled()) {
            return profitHoldStatusLabel(strategy, null);
        }
        if (strategy.profitControlMode() == ProfitControlMode.AUTOMATIC_STOP_SELL) {
            return "Automatic stop sell active"
                    + automaticStopSellThresholdDescription(strategy)
                    + " - monitoring profit threshold";
        }
        if (strategy.targetSellEnabled()) {
            return "Sell trigger active"
                    + priceDescription(" @ $", strategy.targetSellPrice())
                    + " - monitoring for sell trigger";
        }
        return "";
    }

    private boolean hasConfiguredBuyLimit1(Strategy strategy) {
        return strategy.lossBuyLevelsEnabled()
                && strategy.buyLimit1Quantity() > 0
                && strategy.buyLimit1Price().compareTo(BigDecimal.ZERO) > 0;
    }

    private boolean hasConfiguredBuyLimit2(Strategy strategy) {
        return strategy.lossBuyLevelsEnabled()
                && strategy.buyLimit2Quantity() > 0
                && strategy.buyLimit2Price().compareTo(BigDecimal.ZERO) > 0;
    }

    private String buyLimitActiveLabel(String label, BigDecimal price) {
        return "Loss " + label.toLowerCase() + " active"
                + priceDescription(" @ $", price)
                + " - monitoring loss buy";
    }

    private String stopLossDescription(Strategy strategy) {
        if (strategy.stopLossType() == StopLossType.PERCENT_BELOW_AVERAGE_COST) {
            return amountDescription(" at ", strategy.stopLossPercent(), "% below average cost");
        }
        return priceDescription(" @ $", strategy.stopLossPrice());
    }

    private String automaticStopSellThresholdDescription(Strategy strategy) {
        if (strategy.automaticStopSellThresholdType() == ThresholdType.PERCENTAGE) {
            return amountDescription(" after ", strategy.automaticStopSellThreshold(), "% profit");
        }
        return amountDescription(" after $", strategy.automaticStopSellThreshold(), " profit");
    }

    private boolean hasLossPreventionRules(Strategy strategy) {
        return hasConfiguredBuyLimit1(strategy)
                || hasConfiguredBuyLimit2(strategy)
                || strategy.automatedStopLossEnabled();
    }

    private String sellTriggerOnlyLabel(Strategy strategy) {
        ProfitControlMode profitControlMode = strategy.profitControlMode();
        boolean sellTriggerMode = profitControlMode == null
                || profitControlMode == ProfitControlMode.NONE
                || profitControlMode == ProfitControlMode.SELL_TRIGGER;
        if (hasLossPreventionRules(strategy) || !sellTriggerMode || !strategy.targetSellEnabled()) {
            return "";
        }
        return "Sell trigger active"
                + priceDescription(" @ $", strategy.targetSellPrice())
                + " - monitoring for sell trigger";
    }

    /**
     * What the profit hold is actually doing, not just how it is configured.
     *
     * <p>"Profit Hold active by $2.00/$385.00" read the same whether the hold had armed or was still
     * waiting, which is how a hold that never armed looked like one that was working. Armed rows now
     * name the peak they are trailing and the price their resting sell sits at.
     */
    String profitHoldStatusLabel(Strategy strategy, Position position) {
        String configured = "Profit Hold" + profitHoldDescription(strategy);
        BigDecimal peak = strategy.highestObservedPriceAfterTarget();
        boolean armed = strategy.currentState() == StrategyLifecycleState.PROFIT_HOLD_ACTIVE
                || (peak != null && peak.compareTo(BigDecimal.ZERO) > 0);
        if (!armed) {
            return configured + " - waiting for the threshold, arms on the first print at or above it";
        }
        if (peak == null || peak.compareTo(BigDecimal.ZERO) <= 0) {
            // Armed by an older build that never recorded a peak: the next price check sets one.
            return configured + " ARMED - exit price set on the next price check";
        }
        BigDecimal averageCost = position == null ? BigDecimal.ZERO : position.getAverageCost();
        ProfitHoldExitPricing.Plan plan = ProfitHoldExitPricing.plan(peak, strategy.profitHoldType(),
                strategy.profitHoldAmount(), strategy.profitHoldPercent(), averageCost);
        String exit = plan.limitPrice().compareTo(BigDecimal.ZERO) > 0
                ? " - selling at $" + plan.limitPrice().toPlainString()
                        + (plan.flooredToCost() ? " (held at average cost to stay in profit)" : "")
                : " - working out the exit price";
        return configured + " ARMED @ peak $" + Monetary.round(peak).toPlainString() + exit;
    }

    private String profitHoldDescription(Strategy strategy) {
        String base = strategy.profitHoldType() == ProfitHoldType.FIXED_AMOUNT_TRAILING
                ? amountDescription(" by $", strategy.profitHoldAmount())
                : amountDescription(" by ", strategy.profitHoldPercent(), "%");
        if (base.isBlank()) {
            return base;
        }
        return base + profitActivationThresholdSuffix(strategy);
    }

    private String profitActivationThresholdSuffix(Strategy strategy) {
        BigDecimal threshold = strategy.automaticStopSellThreshold();
        if (threshold == null || threshold.compareTo(BigDecimal.ZERO) <= 0) {
            return "";
        }
        String formatted = strategy.automaticStopSellThresholdType() == ThresholdType.PERCENTAGE
                ? threshold.toPlainString() + "%"
                : "$" + threshold.toPlainString();
        return "/" + formatted;
    }

    private String currentPriceDescription(Position position) {
        if (position == null || position.getLastPrice().compareTo(BigDecimal.ZERO) <= 0) {
            return "";
        }
        return " | Current $" + position.getLastPrice().toPlainString();
    }

    private String priceDescription(String prefix, BigDecimal value) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            return "";
        }
        return prefix + value.toPlainString();
    }

    private String amountDescription(String prefix, BigDecimal value) {
        return amountDescription(prefix, value, "");
    }

    private String amountDescription(String prefix, BigDecimal value, String suffix) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            return "";
        }
        return prefix + value.toPlainString() + suffix;
    }

    private boolean isLosingPosition(Position position) {
        return position != null
                && position.getTotalShares() > 0
                && position.unrealizedPnl().compareTo(BigDecimal.ZERO) < 0;
    }

    /** The loss buy level that is armed for the current lifecycle state, or blank when none is. */
    private String nextLossBuyLabel(Strategy strategy) {
        return switch (strategy.currentState()) {
            case BASE_BUY_FILLED -> hasConfiguredBuyLimit1(strategy)
                    ? buyLimitActiveLabel("Buy limit 1", strategy.buyLimit1Price())
                    : "";
            case BUY_LIMIT_1_FILLED -> hasConfiguredBuyLimit2(strategy)
                    ? buyLimitActiveLabel("Buy limit 2", strategy.buyLimit2Price())
                    : "";
            default -> "";
        };
    }

    private boolean isProfitablePosition(Position position) {
        return position != null
                && position.getTotalShares() > 0
                && position.unrealizedPnl().compareTo(BigDecimal.ZERO) > 0;
    }

    private boolean isWaitingForNextRule(StrategyLifecycleState state) {
        return state == StrategyLifecycleState.BASE_BUY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_1_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_FILLED
                || state == StrategyLifecycleState.STOP_LOSS_ACTIVE
                || state == StrategyLifecycleState.PROFIT_HOLD_ACTIVE;
    }

    private boolean isBrokerUnavailableStatus(String normalizedStatus) {
        return "failed_transport".equals(normalizedStatus) || "api_error".equals(normalizedStatus);
    }

    private String appendPlacedQuantity(String lifecycle, Strategy strategy, Position position) {
        int quantity = placedQuantity(strategy, position);
        if (quantity <= 0 || lifecycle == null || lifecycle.isBlank()) {
            return lifecycle;
        }
        BigDecimal price = placedPrice(strategy);
        if (price != null && price.compareTo(BigDecimal.ZERO) > 0) {
            return lifecycle + " - @ $" + price.toPlainString() + "/" + quantity;
        }
        return lifecycle + " - Qty " + quantity;
    }

    private BigDecimal placedPrice(Strategy strategy) {
        if (strategy == null || strategy.currentState() == null) {
            return BigDecimal.ZERO;
        }
        return switch (strategy.currentState()) {
            case BASE_BUY_PLACED, BASE_BUY_PARTIALLY_FILLED, QUEUED_FOR_OPEN -> strategy.baseBuyLimitPrice();
            case BUY_LIMIT_1_PLACED, BUY_LIMIT_1_PARTIALLY_FILLED -> strategy.buyLimit1Price();
            case BUY_LIMIT_2_PLACED, BUY_LIMIT_2_PARTIALLY_FILLED -> strategy.buyLimit2Price();
            case SELL_PLACED, SELL_PARTIALLY_FILLED -> strategy.targetSellPrice();
            default -> BigDecimal.ZERO;
        };
    }

    private int placedQuantity(Strategy strategy, Position position) {
        if (strategy == null || strategy.currentState() == null) {
            return 0;
        }
        return switch (strategy.currentState()) {
            case BASE_BUY_PLACED, BASE_BUY_PARTIALLY_FILLED, QUEUED_FOR_OPEN -> Math.max(0, strategy.baseBuyQuantity());
            case BUY_LIMIT_1_PLACED, BUY_LIMIT_1_PARTIALLY_FILLED -> Math.max(0, strategy.buyLimit1Quantity());
            case BUY_LIMIT_2_PLACED, BUY_LIMIT_2_PARTIALLY_FILLED -> Math.max(0, strategy.buyLimit2Quantity());
            case SELL_PLACED, SELL_PARTIALLY_FILLED -> placedSellQuantity(strategy, position);
            default -> 0;
        };
    }

    private int placedSellQuantity(Strategy strategy, Position position) {
        int positionShares = position == null ? 0 : position.getTotalShares();
        if (positionShares <= 0) {
            return 0;
        }
        BigDecimal targetQuantity = strategy.targetSellQuantity(BigDecimal.valueOf(positionShares));
        if (targetQuantity.compareTo(BigDecimal.ZERO) <= 0) {
            return positionShares;
        }
        return Math.max(1, targetQuantity.intValue());
    }

    public Object valueAt(
            Strategy strategy,
            Position position,
            BigDecimal lastSellPrice,
            BigDecimal realizedPnl,
            int columnIndex,
            String statusLabel
    ) {
        return valueAt(strategy, position, lastSellPrice, realizedPnl, columnIndex, statusLabel, DayPrices.EMPTY);
    }

    public Object valueAt(
            Strategy strategy,
            Position position,
            BigDecimal lastSellPrice,
            BigDecimal realizedPnl,
            int columnIndex,
            String statusLabel,
            DayPrices dayPrices
    ) {
        DayPrices prices = dayPrices == null ? DayPrices.EMPTY : dayPrices;
        switch (columnIndex) {
            case 12 -> {
                return positivePriceOrDash(prices.baseBuyExecutedPrice());
            }
            case 13 -> {
                return positivePriceOrDash(prices.open());
            }
            case 14 -> {
                return positivePriceOrDash(prices.low());
            }
            case 15 -> {
                return positivePriceOrDash(prices.high());
            }
            case 16 -> {
                return displayPnlPercent(position);
            }
            default -> { }
        }
        if (columnIndex >= 2 && columnIndex <= 6) {
            return switch (columnIndex) {
                case 2 -> displayQuantity(strategy, position);
                case 3 -> {
                    // Avg Entry: the average cost of shares actually held. Before a position opens, the
                    // executed base-buy price stands in so the column is not blank while an entry works.
                    // Once the shares are gone that price is history, and showing it beside a share count
                    // of 0 read as a position held at that price — which is how a sold-out row looked open.
                    BigDecimal avgCost = position.getAverageCost();
                    if (avgCost != null && avgCost.compareTo(java.math.BigDecimal.ZERO) > 0) {
                        yield avgCost.toPlainString();
                    }
                    yield isOpeningPosition(strategy)
                            ? positivePriceOrDash(prices.baseBuyExecutedPrice())
                            : "-";
                }
                case 4 -> displayPrice(position, lastSellPrice);
                case 5 -> position.getTotalShares() != 0 ? position.marketValue().toPlainString() : "-";
                case 6 -> displayPnl(position);
                default -> "";
            };
        }
        return switch (columnIndex) {
            case 0 -> strategy.symbol();
            case 1 -> statusLabel;
            case 7 -> strategy.pollingIntervalSeconds();
            case 8 -> timeInForceWithAge(strategy);
            case 9 -> entrySource(strategy);
            case 10 -> exitSource(strategy, realizedPnl);
            case 11 -> statusLabel;
            default -> "";
        };
    }

    // Backward-compatible overload used by older tests/call sites; broker mode is no longer a grid column.
    public Object valueAt(
            Strategy strategy,
            Position position,
            BigDecimal lastSellPrice,
            BigDecimal realizedPnl,
            int columnIndex,
            String statusLabel,
            String brokerModeLabel
    ) {
        return valueAt(strategy, position, lastSellPrice, realizedPnl, columnIndex, statusLabel);
    }


    private String entrySource(Strategy strategy) {
        if (strategy == null) {
            return "";
        }
        String name = normalizedText(strategy.name());
        String event = normalizedText(strategy.lastEvent());
        String combined = name + " " + event;
        if (StrategyRecommendationMarkers.isScannerRecommendationRow(strategy)) {
            String source = StrategyRecommendationMarkers.sourceLabel(strategy);
            if (!source.isBlank()) {
                return source;
            }
        }
        if (name.contains("gap_rocket")) {
            return "Gap and go strategy";
        }
        if (name.contains("orb_engine")) {
            return "ORB Engine strategy";
        }
        if (name.contains("swing_vault")) {
            return "Swing Vault strategy";
        }
        if (name.contains("vwap_desk")) {
            return "VWAP Desk strategy";
        }
        if (name.contains("range_rider")) {
            return "Range Rider strategy";
        }
        if (name.contains("dip_hunter")) {
            return "Dip Hunter strategy";
        }
        if (name.contains("profit_shield")) {
            return "Profit Shield strategy";
        }
        if (name.contains("earnings_hunter")) {
            return "Earnings Hunter strategy";
        }
        if (name.contains("history_reentry")) {
            return "Re-entry from History";
        }
        if (StrategyEntrySource.isSmartPicks(combined)) {
            return smartPicksEntrySource(strategy, name, combined);
        }
        if (StrategyEntrySource.isBrokerSynced(combined)) {
            return "Broker Synced";
        }
        if (StrategyEntrySource.isPromotedLive(combined)) {
            return "Promoted Live";
        }
        return "Manually Added";
    }

    private String normalizedText(String value) {
        return value == null ? "" : value.toLowerCase();
    }

    /**
     * A Smart Picks row names the workspace it was placed into — "High Volatility Movers - Losers",
     * "Diversified Leaders" — with the mover side appended when the pick came from the gainers or losers.
     * The side is read from the strategy's name, which keeps it; the last event is overwritten as orders
     * move. A row outside any workspace keeps the generic "Picks [...]" label.
     */
    private String smartPicksEntrySource(Strategy strategy, String name, String combined) {
        String workspaceId = strategy.workspaceId();
        String workspaceName = workspaceId == null || workspaceId.isBlank() ? null : workspaceNames.apply(workspaceId);
        if (workspaceName == null || workspaceName.isBlank()) {
            return smartPicksEntrySource(combined);
        }
        if (name.contains("smart_picks_gainers")) {
            return workspaceName + " - Gainers";
        }
        if (name.contains("smart_picks_losers")) {
            return workspaceName + " - Losers";
        }
        return workspaceName;
    }

    private String smartPicksEntrySource(String combined) {
        if (combined.contains("gainer")) {
            return "Picks [Gainers]";
        }
        if (combined.contains("loser")) {
            return "Picks [Losers]";
        }
        if (combined.contains("weekend_rebound") || combined.contains("weekend rebound")) {
            return "Picks [Weekend Rebound]";
        }
        if (combined.contains("reviewed")) {
            return "Picks [Reviewed]";
        }
        return "Picks";
    }

    private String exitSource(Strategy strategy, BigDecimal realizedPnl) {
        if (strategy == null) {
            return "";
        }
        if (!isSellCompleted(strategy)) {
            return "";
        }
        String rule = strategy.lastTriggeredRuleType();
        if (rule == null || rule.isBlank()) {
            String event = strategy.lastEvent() == null ? "" : strategy.lastEvent().toLowerCase();
            if (event.contains("synced from alpaca remote state")) {
                return "Broker Direct";
            }
            String pnlFallback = exitSourceFromRealizedPnl(realizedPnl);
            if (!pnlFallback.isBlank()) {
                return pnlFallback;
            }
            return "";
        }
        if (isBuyRule(rule)) {
            return "";
        }
        if ("MANUAL_EXIT".equalsIgnoreCase(rule)) {
            return "Manual - User Exit";
        }
        if ("STOP_LOSS".equalsIgnoreCase(rule) || "STOP_LOSS_RULE".equalsIgnoreCase(rule)) {
            return "Autonomous - Stop Loss";
        }
        if ("TARGET_SELL".equalsIgnoreCase(rule) || "SELL_RULE".equalsIgnoreCase(rule)) {
            return "Autonomous - Sell Trigger";
        }
        if ("PROFIT_EXIT".equalsIgnoreCase(rule) || "ALPACA_TRAILING_STOP".equalsIgnoreCase(rule)) {
            return "Autonomous - Profit Exit";
        }
        if ("LOSS_EXIT".equalsIgnoreCase(rule)) {
            return "Autonomous - Loss Exit";
        }
        if ("REMOTE_SYNC".equalsIgnoreCase(rule)) {
            return "Broker Direct";
        }
        return "System - Exit (" + rule + ")";
    }

    private String exitSourceFromRealizedPnl(BigDecimal realizedPnl) {
        if (realizedPnl == null || realizedPnl.compareTo(BigDecimal.ZERO) == 0) {
            return "";
        }
        return realizedPnl.compareTo(BigDecimal.ZERO) < 0 ? "Autonomous - Loss Exit" : "Autonomous - Profit Exit";
    }

    private boolean isSellCompleted(Strategy strategy) {
        return strategy.status() == StrategyStatus.COMPLETED
                || strategy.currentState() == StrategyLifecycleState.COMPLETED;
    }

    private boolean isBuyRule(String rule) {
        return "BASE_BUY".equalsIgnoreCase(rule)
                || "BUY_LIMIT_1".equalsIgnoreCase(rule)
                || "BUY_LIMIT_2".equalsIgnoreCase(rule);
    }

    private Object displayQuantity(Strategy strategy, Position position) {
        if (position.getTotalShares() != 0) {
            return position.getTotalShares();
        }
        if (strategy == null || strategy.status() != StrategyStatus.ACTIVE) {
            return 0;
        }
        return switch (strategy.currentState()) {
            case BASE_BUY_PLACED, BASE_BUY_PARTIALLY_FILLED, QUEUED_FOR_OPEN -> Math.max(0, strategy.baseBuyQuantity());
            case BUY_LIMIT_1_PLACED, BUY_LIMIT_1_PARTIALLY_FILLED -> Math.max(0, strategy.buyLimit1Quantity());
            case BUY_LIMIT_2_PLACED, BUY_LIMIT_2_PARTIALLY_FILLED -> Math.max(0, strategy.buyLimit2Quantity());
            default -> 0;
        };
    }

    private String displayPrice(Position position, BigDecimal lastSellPrice) {
        if (position.getLastPrice().compareTo(BigDecimal.ZERO) > 0) {
            return position.getLastPrice().toPlainString();
        }
        if (lastSellPrice != null && lastSellPrice.compareTo(BigDecimal.ZERO) > 0) {
            return lastSellPrice.toPlainString();
        }
        return "-";
    }

    /**
     * Open P&L while shares are held, blank otherwise. A stock with no shares and no average entry has
     * no position to measure: a figure beside it is a past exit's realized result, which read as P&L on a
     * stock the operator may since have re-entered or no longer owns. Realized results live in Trade History.
     */
    private String displayPnl(Position position) {
        return position.getTotalShares() != 0 ? position.unrealizedPnl().toPlainString() : "-";
    }

    /**
     * Time in force with how long the row has been on the grid, such as "GTC \u00b7 12d". The age counts
     * from when the strategy was added, so it covers a row still waiting to fill and one already holding.
     */
    private String timeInForceWithAge(Strategy strategy) {
        String timeInForce = strategy.timeInForce() == null ? "" : strategy.timeInForce().name();
        String age = gridAge(strategy.createdAt(), java.time.LocalDate.now());
        if (age.isEmpty()) {
            return timeInForce;
        }
        return timeInForce.isEmpty() ? age : timeInForce + " \u00b7 " + age;
    }

    /** "today" on the day it was added, then "1d", "12d"; empty when the row has no added time. */
    static String gridAge(java.time.Instant createdAt, java.time.LocalDate today) {
        if (createdAt == null || today == null) {
            return "";
        }
        java.time.LocalDate added = createdAt.atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        long days = java.time.temporal.ChronoUnit.DAYS.between(added, today);
        return days <= 0 ? "today" : days + "d";
    }

    /** P&L against what was paid: "+12.34%", or "-" with no open position to measure. */
    private String displayPnlPercent(Position position) {
        if (position.getTotalShares() <= 0) {
            return "-";
        }
        BigDecimal invested = position.totalInvested();
        if (invested == null || invested.signum() <= 0) {
            return "-";
        }
        BigDecimal percent = position.unrealizedPnl()
                .multiply(BigDecimal.valueOf(100))
                .divide(invested, 2, java.math.RoundingMode.HALF_UP);
        return (percent.signum() > 0 ? "+" : "") + percent.toPlainString() + "%";
    }

    private String positivePriceOrDash(BigDecimal value) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            return "-";
        }
        return Monetary.round(value).toPlainString();
    }

    /**
     * Per-row prices that don't come from {@link Position} or {@link Strategy}: the actual executed
     * base-buy fill price, and today's session open/low/high from batched market data.
     */
    public record DayPrices(BigDecimal baseBuyExecutedPrice, BigDecimal open, BigDecimal low, BigDecimal high) {
        public static final DayPrices EMPTY = new DayPrices(null, null, null, null);
    }

    /**
     * @param targetSell whether this pending sell is the strategy's own profit target. Averaging down is
     *                   allowed while one works, because the engine resizes and reprices it afterwards.
     */
    public record PendingOrderSummary(BigDecimal limitPrice, BigDecimal quantity, boolean manualBuy, boolean targetSell,
                                      boolean lossHarvest) {
        public PendingOrderSummary(BigDecimal limitPrice, BigDecimal quantity, boolean manualBuy, boolean targetSell) {
            this(limitPrice, quantity, manualBuy, targetSell, false);
        }

        public PendingOrderSummary(BigDecimal limitPrice, BigDecimal quantity) {
            this(limitPrice, quantity, false, false);
        }

        public PendingOrderSummary(BigDecimal limitPrice, BigDecimal quantity, boolean manualBuy) {
            this(limitPrice, quantity, manualBuy, false);
        }

        public PendingOrderSummary {
            limitPrice = Monetary.round(limitPrice == null ? BigDecimal.ZERO : limitPrice);
            quantity = Monetary.round(quantity == null ? BigDecimal.ZERO : quantity);
        }
    }
}
