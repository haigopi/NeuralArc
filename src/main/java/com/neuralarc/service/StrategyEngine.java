package com.neuralarc.service;

import com.neuralarc.api.AlpacaClient;
import com.neuralarc.model.TimeInForce;
import com.neuralarc.api.AlpacaOrderData;
import com.neuralarc.api.AlpacaPositionData;
import com.neuralarc.model.*;
import com.neuralarc.util.BrokerOrderStatusUtil;
import com.neuralarc.util.Monetary;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static com.neuralarc.service.BrokerRejectionMessageFormatter.failureMessage;
import static com.neuralarc.service.BrokerRejectionMessageFormatter.isQueueableSessionRejection;

public class StrategyEngine {
    private static final Logger LOGGER = Logger.getLogger(StrategyEngine.class.getName());
    private static final Logger TRADE_LOGGER = Logger.getLogger("com.neuralarc.trade");

    private final StrategyRepository strategyRepository;
    private final StrategyOrderRepository orderRepository;
    private final StrategyStateMachine stateMachine;
    private final AlpacaClient alpacaClient;
    private final AppSettingsService appSettingsService;
    private final MarketHoursService marketHoursService;
    private final StrategyProfitControlEvaluator profitControlEvaluator;
    private final ExitOrderCanceller exitOrderCanceller;
    private final TradeEmailNotificationService emailNotificationService;
    private final ExpiredEntryOrderResubmitter expiredEntryOrderResubmitter;
    private final BaseBuyPriceGuard baseBuyPriceGuard = new BaseBuyPriceGuard();
    private WashSaleLedger washSaleLedger;

    void setWashSaleLedger(WashSaleLedger washSaleLedger) {
        this.washSaleLedger = washSaleLedger;
    }
    private final SharedPositionCap sharedPositionCap;
    private WorkspaceCodeResolver workspaceCodeResolver = WorkspaceCodeResolver.unassigned();
    private final StopLossAutoCorrector stopLossAutoCorrector;

    void setAutoCorrectionListener(StopLossAutoCorrector.AutoCorrectionListener listener) {
        stopLossAutoCorrector.setListener(listener);
    }

    void setWorkspaceCodeResolver(WorkspaceCodeResolver resolver) {
        this.workspaceCodeResolver = resolver == null ? WorkspaceCodeResolver.unassigned() : resolver;
    }

    public StrategyEngine(
            StrategyRepository strategyRepository,
            StrategyOrderRepository orderRepository,
            StrategyStateMachine stateMachine,
            AlpacaClient alpacaClient
    ) {
        this(strategyRepository, orderRepository, stateMachine, alpacaClient, new AppSettingsService(), new MarketHoursService());
    }

    public StrategyEngine(
            StrategyRepository strategyRepository,
            StrategyOrderRepository orderRepository,
            StrategyStateMachine stateMachine,
            AlpacaClient alpacaClient,
            AppSettingsService appSettingsService,
            MarketHoursService marketHoursService
    ) {
        this(
                strategyRepository,
                orderRepository,
                stateMachine,
                alpacaClient,
                appSettingsService,
                marketHoursService,
                (WorkspaceRepository) null
        );
    }

    StrategyEngine(StrategyRepository strategyRepository, StrategyOrderRepository orderRepository,
                   StrategyStateMachine stateMachine, AlpacaClient alpacaClient,
                   AppSettingsService appSettingsService, MarketHoursService marketHoursService,
                   WorkspaceRepository workspaceRepository) {
        this(
                strategyRepository,
                orderRepository,
                stateMachine,
                alpacaClient,
                appSettingsService,
                marketHoursService,
                new TradeEmailNotificationService(appSettingsService, strategyRepository, orderRepository, workspaceRepository)
        );
    }

    StrategyEngine(
            StrategyRepository strategyRepository,
            StrategyOrderRepository orderRepository,
            StrategyStateMachine stateMachine,
            AlpacaClient alpacaClient,
            AppSettingsService appSettingsService,
            MarketHoursService marketHoursService,
            TradeEmailNotificationService emailNotificationService
    ) {
        this.strategyRepository = strategyRepository;
        this.orderRepository = orderRepository;
        this.stateMachine = stateMachine;
        this.alpacaClient = alpacaClient;
        this.appSettingsService = appSettingsService;
        this.marketHoursService = marketHoursService;
        this.emailNotificationService = emailNotificationService;
        this.expiredEntryOrderResubmitter = new ExpiredEntryOrderResubmitter(orderRepository, alpacaClient);
        this.stopLossAutoCorrector = new StopLossAutoCorrector(strategyRepository, stateMachine);
        this.sharedPositionCap = new SharedPositionCap(strategyRepository, orderRepository);
        this.exitOrderCanceller = new ExitOrderCanceller(alpacaClient, orderRepository);
        this.profitControlEvaluator = new StrategyProfitControlEvaluator(
                strategyRepository,
                orderRepository,
                stateMachine,
                alpacaClient,
                this::submitSellOrder,
                this::submitTrailingStopSellOrder
        );
    }

    /**
     * Immutable record describing the evaluation result of a single strategy rule during
     * a poll cycle. Used to surface rule analysis summaries to the UI log.
     */
    public record RuleOutcome(String ruleName, String outcome, String details) {
        @Override
        public String toString() {
            return ruleName + "=" + outcome + " (" + details + ")";
        }
    }

    public void setEmailNotificationListener(TradeEmailNotificationService.EmailNotificationListener listener) {
        emailNotificationService.setNotificationListener(listener);
    }

    /**
     * Legacy reconcile entry-point (void). Streaming and resume paths use this.
     * Delegates to the tracked overload with an empty price cache; outcomes are discarded.
     */
    public void reconcile(Strategy strategy) {
        reconcileTracked(strategy, Map.of(), null);
    }

    /**
     * Reconcile with a pre-fetched price cache supplied by the polling service.
     * Returns the list of rule outcomes so the caller can surface them to the UI log.
     * Package-private: only intended for use by {@link StrategyPollingService}.
     */
    List<RuleOutcome> reconcileTracked(Strategy strategy, Map<String, BigDecimal> priceCache, BrokerSnapshotBatch snapshotBatch) {
        List<RuleOutcome> outcomes = new ArrayList<>();
        if (!isAutoExecutionAllowed(strategy.id())) {
            logPoll(strategy, "POLL", "SKIPPED", "Strategy is no longer active (likely manually canceled/paused)");
            return outcomes;
        }
        AppSettingsService.AppSettings settings = appSettingsService.load();
        boolean sessionOpen = marketHoursService.isTradingSessionOpen(settings.extendedHoursTradingEnabled());
        refreshOrderStatuses(strategy, snapshotBatch);
        // Re-sync in-memory strategy state from the repository in case refreshOrderStatuses
        // transitioned it (e.g., a sell fill marking the strategy as COMPLETED). Without this
        // the in-memory object retains stale lifecycle/status values while the DB is correct,
        // causing subsequent evaluations (profit control, stop loss) to act on wrong state.
        strategyRepository.findById(strategy.id()).ifPresent(latest -> {
            strategy.setCurrentState(latest.currentState());
            strategy.setStatus(latest.status());
            strategy.setLatestOrderStatus(latest.latestOrderStatus());
        });
        if (!isAutoExecutionAllowed(strategy.id())) {
            logPoll(strategy, "POLL", "COMPLETED", "Strategy no longer active after order-status refresh; stopping poll");
            return outcomes;
        }
        Optional<AlpacaPositionData> position = BrokerSnapshotResolver.resolvePosition(alpacaClient, strategy, snapshotBatch);

        // Use pre-fetched price when available; fall back to position market price or individual call.
        String symbolKey = strategy.symbol() != null ? strategy.symbol().toUpperCase() : "";
        BigDecimal cachedPrice = priceCache.get(symbolKey);
        BigDecimal latestPrice;
        if (position.isPresent() && position.get().marketPrice() != null
                && position.get().marketPrice().compareTo(BigDecimal.ZERO) > 0) {
            latestPrice = position.get().marketPrice();
        } else if (cachedPrice != null && cachedPrice.compareTo(BigDecimal.ZERO) > 0) {
            latestPrice = cachedPrice;
        } else {
            latestPrice = alpacaClient.getLatestPrice(strategy.symbol());
        }
        lastPriceByStrategy.put(strategy.id(), latestPrice);

        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        List<AlpacaOrderData> remoteOpenOrders = BrokerSnapshotResolver.resolveOpenOrders(alpacaClient, strategy, snapshotBatch);
        logPoll(strategy, "POLL", "STARTED",
                "state=" + strategy.currentState().name()
                        + ", latestPrice=" + latestPrice.toPlainString()
                        + ", hasPosition=" + (position.isPresent() && position.get().exists())
                        + ", openOrders=" + remoteOpenOrders.size()
                        + ", priceSource=" + (cachedPrice != null && cachedPrice.compareTo(BigDecimal.ZERO) > 0
                                && !(position.isPresent() && position.get().marketPrice() != null
                                        && position.get().marketPrice().compareTo(BigDecimal.ZERO) > 0)
                                ? "batchCache" : "direct"));

        // Every price the engine sees feeds the session high, so a profit hold can arm off the peak
        // of the day rather than only off the instant a poll happened to land on.
        SessionHighCache.shared().record(strategy.symbol(),
                java.time.LocalDate.now(java.time.ZoneId.of("America/New_York")), latestPrice);

        if (ensureRemoteOrderPresence(strategy, orders, remoteOpenOrders, position)) {
            orders = orderRepository.findByStrategyId(strategy.id());
        }

        if (strategy.currentState() == StrategyLifecycleState.QUEUED_FOR_OPEN
                && sessionOpen
                && (position.isEmpty() || !position.get().exists())
                && !StrategyStageSupport.isStageFilled(orders, StrategyStage.BASE_BUY)
                && !hasPendingStage(orders, StrategyStage.BASE_BUY)) {
            submitBaseBuy(strategy, false, latestPrice);
            orders = orderRepository.findByStrategyId(strategy.id());
        }

        // Exits sell this entry's own shares: the broker's position is every entry in the symbol netted.
        position = sharedPositionCap.cap(strategy, position, orders);
        boolean awaitingEntryFill = StrategyStageSupport.awaitingFirstEntryFill(orders);
        if (awaitingEntryFill) {
            // Whether or not the symbol has a broker position, none of this entry's own orders has filled,
            // so it holds nothing to protect. A state left over from when it was wrongly moved to stop-loss
            // monitoring is put right on every poll, including once the other entry's position is gone.
            revertToPendingEntryState(strategy, orders);
        }
        if (awaitingEntryFill && position.isPresent() && position.get().exists()) {
            // The broker holds shares in this symbol, but not from this entry. Monitoring a stop loss here
            // would sit on, and could sell, another entry's shares.
            logRule(strategy, "STOP_LOSS", "SKIPPED",
                    "Entry order has not filled; the broker position in " + strategy.symbol() + " is not this entry's", outcomes);
            logRule(strategy, "PROFIT_CONTROLS", "SKIPPED",
                    "Entry order has not filled; the broker position in " + strategy.symbol() + " is not this entry's", outcomes);
        } else if (position.isPresent() && position.get().exists()) {
            if (shouldActivateStopLossMonitoring(strategy, orders)) {
                stateMachine.transition(strategy, StrategyLifecycleState.STOP_LOSS_ACTIVE,
                        StrategyEventType.STOP_LOSS_ACTIVATED,
                        "Stop loss monitoring active",
                        "{\"symbol\":\"" + strategy.symbol() + "\"}");
                strategyRepository.save(strategy);
            }
            evaluateManagedStopLoss(strategy, position.get(), latestPrice, orders, outcomes);
            // Re-read: the stop loss may have just placed a sell, and profit controls must see it. Acting
            // on the list from before it is how one poll placed two full-size sells on MRVL.
            orders = orderRepository.findByStrategyId(strategy.id());
            if (hasPendingStage(orders, StrategyStage.STOP_LOSS)) {
                logRule(strategy, "PROFIT_CONTROLS", "SKIPPED", "A stop-loss sell is working for this position", outcomes);
            } else {
                profitControlEvaluator.evaluate(strategy, position.get(), latestPrice, orders, outcomes);
            }
        } else {
            logRule(strategy, "STOP_LOSS", "SKIPPED", "No open position", outcomes);
            logRule(strategy, "PROFIT_CONTROLS", "SKIPPED", "No open position", outcomes);
            maybeRestartStrategy(strategy, orders, latestPrice);
        }

        maybeSubmitBuyLimit1(strategy, latestPrice, orders, position, outcomes);
        maybeSubmitBuyLimit2(strategy, latestPrice, orders, position, outcomes);
        if (!isAutoExecutionAllowed(strategy.id())) {
            logPoll(strategy, "POLL", "COMPLETED", "Skipped final state save because strategy was paused during poll");
            return outcomes;
        }
        strategy.setLastPolledAt(Instant.now());
        strategyRepository.save(strategy);
        logPoll(strategy, "POLL", "COMPLETED", "lastPolledAt=" + strategy.lastPolledAt());
        return outcomes;
    }

    public StrategyOrder submitBaseBuy(Strategy strategy) {
        return submitBaseBuy(strategy, true);
    }

    public StrategyOrder submitBaseBuy(Strategy strategy, boolean enforceTradableSession) {
        return submitBaseBuy(strategy, enforceTradableSession, null);
    }

    private StrategyOrder submitBaseBuy(Strategy strategy, boolean enforceTradableSession, BigDecimal currentPrice) {
        BaseBuyPriceGuard.GuardedPrice guardedPrice = baseBuyPriceGuard.guardedBaseBuyPrice(
                alpacaClient,
                strategy.symbol(),
                strategy.baseBuyLimitPrice(),
                currentPrice,
                strategy.baseBuyRepostReductionPercent(),
                StrategyEntrySource.isManuallyAdded(strategy)
        );
        if (!guardedPrice.reason().isBlank()) {
            logPoll(strategy, "BASE_BUY_GUARD", "APPLIED", guardedPrice.reason());
        }
        return submitBuyOrder(strategy, StrategyStage.BASE_BUY, strategy.baseBuyQuantity(), guardedPrice.price(),
                StrategyLifecycleState.BASE_BUY_PLACED, "Base buy order submitted", enforceTradableSession);
    }

    public void resumeStrategy(Strategy strategy) {
        if (!isAutoExecutionAllowed(strategy.id())) {
            logPoll(strategy, "RESUME", "SKIPPED", "Polling not resumed because strategy is not ACTIVE");
            return;
        }
        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        List<AlpacaOrderData> remoteOpenOrders = alpacaClient.getOpenOrders(strategy.symbol());
        Optional<AlpacaPositionData> position = alpacaClient.getPosition(strategy.symbol());

        if (!remoteOpenOrders.isEmpty()) {
            reconcile(strategy);
            return;
        }

        if (position.isEmpty() || !position.get().exists()) {
            if (!StrategyStageSupport.isStageFilled(orders, StrategyStage.BASE_BUY)) {
                submitBaseBuy(strategy, false);
                return;
            }
        }

        reconcile(strategy);
    }

    /**
     * Places a loss-level buy again with the strategy's current price and quantity, after an edit
     * cancelled the one that was working. A held position only places these when polling sees the
     * price reach the trigger, so without this an edit would leave the position with no working
     * loss-level buy. Does nothing when the level is off, unconfigured, or already has an order.
     */
    public StrategyOrder replaceLossLevelBuy(Strategy strategy, StrategyStage stage) {
        if (!strategy.lossBuyLevelsEnabled()) {
            return null;
        }
        boolean first = stage == StrategyStage.BUY_LIMIT_1;
        if (!first && stage != StrategyStage.BUY_LIMIT_2) {
            return null;
        }
        int quantity = first ? strategy.buyLimit1Quantity() : strategy.buyLimit2Quantity();
        BigDecimal price = first ? strategy.buyLimit1Price() : strategy.buyLimit2Price();
        if (quantity <= 0 || price.compareTo(BigDecimal.ZERO) <= 0
                || StrategyStageSupport.hasPendingOrFilledLossLevel(strategy, orderRepository.findByStrategyId(strategy.id()), stage)) {
            return null;
        }
        if (first && isStoodDown(strategy)) {
            // Stood down because the price is trending up; the next poll re-arms it when the price falls back.
            return null;
        }
        return submitBuyOrder(strategy, stage, quantity, price,
                first ? StrategyLifecycleState.BUY_LIMIT_1_PLACED : StrategyLifecycleState.BUY_LIMIT_2_PLACED,
                (first ? "Buy Limit 1" : "Buy Limit 2") + " re-placed with edited values", true);
    }

    /** A sell that was working when an edit cancelled it, so the edit can put it back. */
    public record WorkingSell(StrategyStage stage, BigDecimal quantity, BigDecimal limitPrice, TimeInForce timeInForce) {
    }

    /**
     * Places a sell again after an edit cancelled it. A target sell takes the edited target price and
     * quantity; any other sell (a manual exit, a stop-loss sell) keeps the price it had, since the
     * operator chose it. Sizes never exceed the shares actually held, and nothing is placed when the
     * position is gone or a sell of that stage is already working.
     */
    public StrategyOrder replaceWorkingSell(Strategy strategy, WorkingSell previous) {
        // Capped to this position's own shares: the symbol may also be held in another workspace.
        Optional<AlpacaPositionData> position = sharedPositionCap.cap(strategy,
                alpacaClient.getPosition(strategy.symbol()), orderRepository.findByStrategyId(strategy.id()));
        if (position.isEmpty() || !position.get().exists() || position.get().quantity().signum() <= 0) {
            return null;
        }
        if (!exitStageStillConfigured(strategy, previous.stage())) {
            // The edit turned this exit off (e.g. to Manual only); putting it back would resurrect it.
            return null;
        }
        boolean alreadyWorking = orderRepository.findByStrategyId(strategy.id()).stream()
                .anyMatch(order -> order.stage() == previous.stage() && order.isPending()
                        && order.side() == StrategyOrderSide.SELL);
        if (alreadyWorking) {
            return null;
        }
        BigDecimal held = position.get().quantity();
        BigDecimal quantity = previous.quantity();
        BigDecimal price = previous.limitPrice();
        if (previous.stage() == StrategyStage.TARGET_SELL && strategy.targetSellEnabled()
                && strategy.targetSellPrice().compareTo(BigDecimal.ZERO) > 0) {
            price = strategy.targetSellPrice();
            quantity = strategy.targetSellQuantity(held);
        }
        quantity = quantity.min(held);
        if (quantity.signum() <= 0 || price == null || price.signum() <= 0) {
            return null;
        }
        return submitSellOrder(strategy, previous.stage(), quantity, price, previous.timeInForce(),
                StrategyLifecycleState.SELL_PLACED, previous.stage() + " sell re-placed after edit",
                StrategyEventType.ORDER_SUBMITTED);
    }

    /** Whether the strategy as now configured still calls for a sell of this stage. */
    private static boolean exitStageStillConfigured(Strategy strategy, StrategyStage stage) {
        ProfitControlMode mode = strategy.profitControlMode();
        return switch (stage) {
            case TARGET_SELL -> strategy.targetSellEnabled()
                    && (mode == null || mode == ProfitControlMode.NONE || mode == ProfitControlMode.SELL_TRIGGER
                    || mode == ProfitControlMode.PROFIT_HOLD);
            case PROFIT_EXIT -> mode == ProfitControlMode.PROFIT_HOLD && strategy.profitHoldEnabled();
            default -> true;
        };
    }

    public boolean canAutoRetryFailed(Strategy strategy) {
        return expiredEntryOrderResubmitter.canAutoRetryFailed(strategy);
    }

    public boolean canAutoResubmitExpiredEntryOrder(Strategy strategy) {
        return expiredEntryOrderResubmitter.canAutoResubmit(strategy);
    }

    public StrategyOrder resubmitExpiredEntryOrder(Strategy strategy) {
        Optional<StrategyOrder> expiredOrder = expiredEntryOrderResubmitter.resolveOrder(strategy);
        Optional<StrategyStage> stage = expiredEntryOrderResubmitter.resolveStage(strategy);
        if (stage.isEmpty()) {
            return null;
        }
        return switch (stage.get()) {
            case BASE_BUY -> submitBaseBuy(strategy, false);
            case BUY_LIMIT_1 -> submitBuyOrder(strategy, StrategyStage.BUY_LIMIT_1,
                    strategy.buyLimit1Quantity(), strategy.buyLimit1Price(),
                    StrategyLifecycleState.BUY_LIMIT_1_PLACED,
                    "Buy Limit 1 order resubmitted after expiry", false);
            case BUY_LIMIT_2 -> submitBuyOrder(strategy, StrategyStage.BUY_LIMIT_2,
                    strategy.buyLimit2Quantity(), strategy.buyLimit2Price(),
                    StrategyLifecycleState.BUY_LIMIT_2_PLACED,
                    "Buy Limit 2 order resubmitted after expiry", false);
            case MANUAL_BUY -> expiredOrder
                    .map(order -> submitBuyOrder(strategy, StrategyStage.MANUAL_BUY,
                            order.requestedQuantityInt(), order.limitPrice(),
                            StrategyLifecycleState.BASE_BUY_FILLED,
                            "Manual limit buy order resubmitted after expiry", false))
                    .orElse(null);
            default -> null;
        };
    }

    /**
     * Whether the broker itself still has this order live or filled. A 404 means it is genuinely gone;
     * any failure to ask throws, so a poll that cannot find out does nothing rather than guess.
     */
    private boolean stillWorkingAtBroker(StrategyOrder order) {
        if (order.alpacaOrderId() == null || order.alpacaOrderId().isBlank()) {
            return false; // never reached the broker
        }
        Optional<AlpacaOrderData> remote = alpacaClient.getOrder(order.alpacaOrderId());
        if (remote.isEmpty()) {
            return false;
        }
        String status = BrokerOrderStatusUtil.normalize(remote.get().status());
        return BrokerOrderStatusUtil.isWaitingForFill(status) || "filled".equals(status);
    }

    /**
     * True when any order the app believes is working still is at the broker. A replacement placed while one
     * is live would fill alongside it, so callers that are about to re-post an entry check this first.
     * Throws when the broker cannot be asked, so nothing is replaced on a guess.
     */
    public boolean hasLiveBrokerOrder(List<StrategyOrder> orders) {
        return orders != null && orders.stream().anyMatch(order -> order.isPending() && stillWorkingAtBroker(order));
    }

    private boolean ensureRemoteOrderPresence(
            Strategy strategy,
            List<StrategyOrder> orders,
            List<AlpacaOrderData> remoteOpenOrders,
            Optional<AlpacaPositionData> position
    ) {
        if (!isAutoExecutionAllowed(strategy.id())) {
            if (isManuallyCanceled(strategy.id())) {
                logPoll(strategy, "ORDER_RECON", "SKIPPED",
                        "Skipping auto placement because strategy is manually cancelled");
            }
            return false;
        }
        if (!remoteOpenOrders.isEmpty() || (position.isPresent() && position.get().exists())) {
            return false;
        }

        // After a full exit, old staged buy orders from the previous cycle must not be recreated.
        // Restart/completion handling later in reconcile() owns the next action for that case.
        if (latestFilledExitOrder(orders).isPresent()) {
            return false;
        }

        // The broker's open-orders list says none are open, but that list can miss an order that is still
        // live (a weekend order queued for the next session, or a list that could not be read). Replacing
        // such an order leaves the old one to fill as well: EDRY bought 40 shares instead of 10 this way,
        // four orders placed across a weekend all filled at the open. So each order the app believes is
        // working is checked at the broker first, and one that is still working is simply kept.
        for (StrategyOrder order : orders) {
            if (order.isPending() && stillWorkingAtBroker(order)) {
                logPoll(strategy, "ORDER_RECON", "SKIPPED", "Not replacing " + order.stage()
                        + " order " + order.alpacaOrderId() + ": the broker still has it working");
                return false;
            }
        }
        boolean updatedLocalOrderState = false;
        for (StrategyOrder order : orders) {
            if (!order.isPending()) {
                continue;
            }
            order.setStatus(StrategyOrderStatus.CANCELED);
            orderRepository.save(order);
            updatedLocalOrderState = true;
        }

        if (!StrategyStageSupport.isStageFilled(orders, StrategyStage.BASE_BUY)) {
            submitBaseBuy(strategy);
            return true;
        }
        if (StrategyStageSupport.isStageFilled(orders, StrategyStage.BASE_BUY)
                && strategy.lossBuyLevelsEnabled()
                && strategy.buyLimit1Quantity() > 0
                && !StrategyStageSupport.isLossLevelFilled(strategy, orders, StrategyStage.BUY_LIMIT_1)) {
            submitBuyOrder(strategy, StrategyStage.BUY_LIMIT_1, strategy.buyLimit1Quantity(), strategy.buyLimit1Price(),
                    StrategyLifecycleState.BUY_LIMIT_1_PLACED, "Buy Limit 1 recreated after missing Alpaca order", true);
            return true;
        }
        if (StrategyStageSupport.isLossLevelFilled(strategy, orders, StrategyStage.BUY_LIMIT_1)
                && strategy.lossBuyLevelsEnabled()
                && strategy.buyLimit2Quantity() > 0
                && !StrategyStageSupport.isLossLevelFilled(strategy, orders, StrategyStage.BUY_LIMIT_2)) {
            submitBuyOrder(strategy, StrategyStage.BUY_LIMIT_2, strategy.buyLimit2Quantity(), strategy.buyLimit2Price(),
                    StrategyLifecycleState.BUY_LIMIT_2_PLACED, "Buy Limit 2 recreated after missing Alpaca order", true);
            return true;
        }
        return updatedLocalOrderState;
    }

    private void maybeSubmitBuyLimit1(Strategy strategy, BigDecimal latestPrice, List<StrategyOrder> orders,
                                      Optional<AlpacaPositionData> position, List<RuleOutcome> outcomes) {
        maybeSubmitLossLevel(strategy, StrategyStage.BUY_LIMIT_1, latestPrice, orders, position, outcomes);
    }

    private void maybeSubmitBuyLimit2(Strategy strategy, BigDecimal latestPrice, List<StrategyOrder> orders,
                                      Optional<AlpacaPositionData> position, List<RuleOutcome> outcomes) {
        maybeSubmitLossLevel(strategy, StrategyStage.BUY_LIMIT_2, latestPrice, orders, position, outcomes);
    }

    // Whether each strategy's Buy Limit 1 is currently stood down. Rebuilt from the audit events the first
    // time a strategy is looked at, so it survives a restart.
    private final java.util.concurrent.ConcurrentHashMap<String, Boolean> standDownByStrategy =
            new java.util.concurrent.ConcurrentHashMap<>();

    private boolean isStoodDown(Strategy strategy) {
        return standDownByStrategy.computeIfAbsent(strategy.id(), id -> {
            Boolean latest = null;
            java.time.Instant latestAt = java.time.Instant.MIN;
            for (com.neuralarc.model.StrategyExecutionEvent event : stateMachine.events(id)) {
                boolean down = event.eventType() == StrategyEventType.LOSS_LEVEL_STOOD_DOWN;
                if ((down || event.eventType() == StrategyEventType.LOSS_LEVEL_REARMED)
                        && !event.createdAt().isBefore(latestAt)) {
                    latest = down;
                    latestAt = event.createdAt();
                }
            }
            return latest != null && latest;
        });
    }

    /**
     * Cancels a resting Buy Limit 1 while the stock is trending well above its cost, so its funds are free
     * for other buys, and places it again once the price falls back. Every step is written as an audit
     * event so the Rules Triggered timeline shows what was done and why.
     *
     * @return true when this poll's decision for Buy Limit 1 is made and the normal placement must not run
     */
    private boolean handleStandDown(Strategy strategy, List<StrategyOrder> orders, BigDecimal latestPrice,
                                    int quantity, BigDecimal levelPrice, Optional<AlpacaPositionData> position,
                                    List<RuleOutcome> outcomes) {
        if (StrategyStageSupport.isLossLevelFilled(strategy, orders, StrategyStage.BUY_LIMIT_1)) {
            standDownByStrategy.put(strategy.id(), false);
            return false;
        }
        BigDecimal avgCost = position.filter(AlpacaPositionData::exists)
                .map(AlpacaPositionData::avgEntryPrice).orElse(BigDecimal.ZERO);
        com.neuralarc.model.FundsPolicySettings policy = fundsPolicy();
        StrategyOrder working = orders.stream()
                .filter(order -> order.stage() == StrategyStage.BUY_LIMIT_1 && order.isPending())
                .findFirst().orElse(null);
        if (working != null) {
            boolean partlyFilled = working.filledQuantity() != null && working.filledQuantity().signum() > 0;
            if (partlyFilled || working.alpacaOrderId() == null || working.alpacaOrderId().isBlank()) {
                return false;
            }
            if (!policy.standDownEnabled()) {
                return false;
            }
            LossLevelStandDownPolicy.Decision decision =
                    LossLevelStandDownPolicy.whileWorking(levelPrice, quantity, avgCost, latestPrice,
                            standDownBands(strategy, policy, levelPrice, avgCost, latestPrice));
            if (decision.action() != LossLevelStandDownPolicy.Action.STAND_DOWN) {
                return false;
            }
            // Cancelling only pays off when someone else needs the cash. With nothing waiting, a resting
            // buy that cannot fill harms nobody, and cancelling it would just churn orders.
            List<String> needed = fundsNeededByOthers(strategy.id());
            if (needed.isEmpty()) {
                return false;
            }
            if (!alpacaClient.cancelOrder(working.alpacaOrderId())) {
                return false;
            }
            working.setStatus(StrategyOrderStatus.CANCELED);
            working.setUpdatedAt(Instant.now());
            orderRepository.save(working);
            standDownByStrategy.put(strategy.id(), true);
            String reason = decision.reason() + " Funds are needed by: " + String.join(", ", needed) + ".";
            stateMachine.recordAudit(strategy, StrategyEventType.LOSS_LEVEL_STOOD_DOWN, reason,
                    standDownMetadata(levelPrice, avgCost, latestPrice, decision.threshold()));
            strategyRepository.save(strategy);
            logRule(strategy, "BUY_LIMIT_1", "STOOD_DOWN", reason, outcomes);
            return true;
        }
        if (!isStoodDown(strategy)) {
            return false;
        }
        LossLevelStandDownPolicy.Decision decision = !policy.standDownEnabled()
                ? new LossLevelStandDownPolicy.Decision(LossLevelStandDownPolicy.Action.REARM,
                "Buy Limit 1 re-armed: stand-down was switched off in Settings, so the loss-level buy is placed again.", BigDecimal.ZERO)
                : LossLevelStandDownPolicy.whileStoodDown(levelPrice, avgCost, latestPrice,
                standDownBands(strategy, policy, levelPrice, avgCost, latestPrice));
        if (decision.action() == LossLevelStandDownPolicy.Action.REARM) {
            standDownByStrategy.put(strategy.id(), false);
            stateMachine.recordAudit(strategy, StrategyEventType.LOSS_LEVEL_REARMED, decision.reason(),
                    standDownMetadata(levelPrice, avgCost, latestPrice, decision.threshold()));
            strategyRepository.save(strategy);
            logRule(strategy, "BUY_LIMIT_1", "REARMED", decision.reason(), outcomes);
            return false;
        }
        logRule(strategy, "BUY_LIMIT_1", "SKIPPED", decision.reason(), outcomes);
        return true;
    }

    /**
     * The bands to judge this stock by. The volatility lookup costs one data call (cached for hours), so it
     * is made only once the price is already past the base stand-down line, not for every poll of every row.
     */
    private LossLevelStandDownPolicy.Bands standDownBands(Strategy strategy, com.neuralarc.model.FundsPolicySettings policy,
                                                          BigDecimal levelPrice, BigDecimal avgCost, BigDecimal latestPrice) {
        LossLevelStandDownPolicy.Bands base = LossLevelStandDownPolicy.Bands.from(policy, BigDecimal.ONE);
        boolean pastBaseLine = avgCost != null && avgCost.signum() > 0 && latestPrice != null
                && (isStoodDown(strategy)
                || latestPrice.compareTo(LossLevelStandDownPolicy.standDownPrice(levelPrice, avgCost, base)) >= 0);
        return pastBaseLine
                ? LossLevelStandDownPolicy.Bands.from(policy, volatilityMultiplier(strategy.symbol(), policy))
                : base;
    }

    private static String standDownMetadata(BigDecimal levelPrice, BigDecimal avgCost, BigDecimal latestPrice, BigDecimal threshold) {
        return "{\"stage\":\"BUY_LIMIT_1\",\"levelPrice\":\"" + levelPrice.toPlainString()
                + "\",\"avgCost\":\"" + avgCost.toPlainString()
                + "\",\"price\":\"" + latestPrice.toPlainString()
                + "\",\"threshold\":\"" + threshold.toPlainString() + "\"}";
    }

    private void clearLossBuyBlock(Strategy strategy) {
        if (strategy.lastError() != null && strategy.lastError().startsWith(Strategy.LOSS_BUY_BLOCKED_PREFIX)) {
            strategy.clearLastError();
        }
    }

    /**
     * Keeps the next loss-buy level working at the broker. The operator's levels are placed exactly as
     * configured: they are not held to the max quantity / max capital limits, which only guard the base buy. While the price is still above the level the
     * limit buy rests at the level price, so a dip between polls fills it instead of being missed; once
     * the price is at or below the level the same limit is placed as before. Only the next level rests:
     * level 2 waits for level 1 to fill.
     */
    private void maybeSubmitLossLevel(Strategy strategy, StrategyStage stage, BigDecimal latestPrice,
                                      List<StrategyOrder> orders, Optional<AlpacaPositionData> position,
                                      List<RuleOutcome> outcomes) {
        boolean first = stage == StrategyStage.BUY_LIMIT_1;
        String rule = stage.name();
        String label = first ? "Buy Limit 1" : "Buy Limit 2";
        int quantity = first ? strategy.buyLimit1Quantity() : strategy.buyLimit2Quantity();
        BigDecimal price = first ? strategy.buyLimit1Price() : strategy.buyLimit2Price();
        if (!strategy.lossBuyLevelsEnabled()) {
            logRule(strategy, rule, "SKIPPED", "Loss buy levels disabled", outcomes);
            return;
        }
        if (quantity <= 0 || price.compareTo(BigDecimal.ZERO) <= 0) {
            logRule(strategy, rule, "SKIPPED", "Not configured", outcomes);
            return;
        }
        boolean prerequisiteFilled = first
                ? StrategyStageSupport.isStageFilled(orders, StrategyStage.BASE_BUY)
                : StrategyStageSupport.isLossLevelFilled(strategy, orders, StrategyStage.BUY_LIMIT_1);
        if (!prerequisiteFilled) {
            logRule(strategy, rule, "SKIPPED", first ? "Base buy not fully filled" : "Buy Limit 1 not fully filled", outcomes);
            return;
        }
        if (first && handleStandDown(strategy, orders, latestPrice, quantity, price, position, outcomes)) {
            return;
        }
        if (StrategyStageSupport.hasPendingOrFilledLossLevel(strategy, orders, stage)) {
            clearLossBuyBlock(strategy);
            logRule(strategy, rule, "SKIPPED", "Existing pending or filled order already present", outcomes);
            return;
        }
        StrategyLifecycleState placed = first
                ? StrategyLifecycleState.BUY_LIMIT_1_PLACED
                : StrategyLifecycleState.BUY_LIMIT_2_PLACED;
        // An older build recorded a refusal here; nothing refuses a loss-buy level now, so clear it.
        clearLossBuyBlock(strategy);
        if (latestPrice.compareTo(price) > 0) {
            if (latestFilledExitOrder(orders).isPresent()) {
                logRule(strategy, rule, "SKIPPED", "Position already exited", outcomes);
                return;
            }
            logRule(strategy, rule, "PLACED",
                    "Resting limit buy " + quantity + " @ $" + price.toPlainString() + " (latestPrice="
                            + latestPrice.toPlainString() + "); it fills at the broker even between polls", outcomes);
            submitBuyOrder(strategy, stage, quantity, price, placed,
                    label + " resting at $" + price.toPlainString(), true);
            return;
        }
        logRule(strategy, rule, "SATISFIED",
                "latestPrice=" + latestPrice.toPlainString() + " <= triggerPrice=" + price.toPlainString()
                        + ", quantity=" + quantity, outcomes);
        submitBuyOrder(strategy, stage, quantity, price, placed, label + " submitted", true);
    }

    private void evaluateManagedStopLoss(Strategy strategy, AlpacaPositionData position, BigDecimal latestPrice, List<StrategyOrder> orders, List<RuleOutcome> outcomes) {
        ManagedStopLossEvaluator.Decision decision =
                ManagedStopLossEvaluator.decide(strategy, position, latestPrice, orders);
        String detail = decision.action() == ManagedStopLossEvaluator.Action.AUTO_CORRECT
                ? stopLossAutoCorrector.correct(strategy, decision.threshold(), latestPrice)
                : decision.detail();
        logRule(strategy, "STOP_LOSS", decision.action().logStatus(), detail, outcomes);
        if (decision.action() == ManagedStopLossEvaluator.Action.SELL) {
            if (!clearWorkingExitSells(strategy, orders, outcomes)) {
                return;
            }
            // A stop-loss exits near the market by design, so it is priced at the latest price.
            submitSellOrder(strategy, StrategyStage.STOP_LOSS, position.quantity(), latestPrice, TimeInForce.DAY,
                    StrategyLifecycleState.SELL_PLACED, "Stop loss sell submitted", StrategyEventType.STOP_LOSS_TRIGGERED);
        }
    }

    /**
     * Cancels the working target or trailing sells before a stop-loss sell, and waits for the broker to
     * confirm each is gone. A resting target sell plus a stop-loss sell is two sells on one position;
     * on a margin account both can fill, and the second opens a short.
     *
     * @return true when nothing is left working and the stop loss may sell now
     */
    private boolean clearWorkingExitSells(Strategy strategy, List<StrategyOrder> orders, List<RuleOutcome> outcomes) {
        for (StrategyOrder order : orders) {
            if (order.side() != StrategyOrderSide.SELL || !order.isPending() || order.stage() == StrategyStage.STOP_LOSS) {
                continue;
            }
            ExitOrderCanceller.Outcome outcome = exitOrderCanceller.cancelAndConfirm(order);
            if (outcome != ExitOrderCanceller.Outcome.CANCELED) {
                logRule(strategy, "STOP_LOSS", "DEFERRED", outcome == ExitOrderCanceller.Outcome.FILLED
                        ? "The working " + order.stage() + " sell filled first; no stop-loss sell needed"
                        : "Waiting for the broker to confirm the " + order.stage() + " sell is cancelled", outcomes);
                return false;
            }
        }
        return true;
    }

    private void maybeRestartStrategy(Strategy strategy, List<StrategyOrder> orders, BigDecimal latestPrice) {
        if (!isAutoExecutionAllowed(strategy.id())) {
            if (isManuallyCanceled(strategy.id())) {
                logPoll(strategy, "RESTART", "SKIPPED",
                        "Manual cancel detected; waiting for user to click Place Limit Buy Again");
            }
            return;
        }
        // Called only when no open position exists, so restart is inherently full-exit only.
        Optional<StrategyOrder> latestFilledExitOrder = latestFilledExitOrder(orders);
        if (latestFilledExitOrder.isEmpty()) {
            return;
        }

        StrategyOrder filledExitOrder = latestFilledExitOrder.get();
        // Defensive exits (e.g., CLOSE_POSITION, STOP_LOSS) always complete the cycle.
        // Manual exits may restart if the strategy is configured to repeat after exit.
        if (!strategy.restartAfterExitEnabled() || !StrategyStageSupport.isProfitableExitStage(filledExitOrder.stage())) {
            stateMachine.transition(strategy, StrategyLifecycleState.COMPLETED,
                    StrategyEventType.STRATEGY_COMPLETED,
                    "Strategy cycle completed",
                    "{}");
            strategyRepository.save(strategy);
            return;
        }

        if (hasPendingStage(orders, StrategyStage.BASE_BUY)) {
            return;
        }
        strategy.clearProfitHoldTracking();
        strategy.setCurrentState(StrategyLifecycleState.CREATED);
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.clearLastError();
        strategyRepository.save(strategy);
        submitBaseBuy(strategy, true, latestPrice);
    }

    void refreshOrderStatuses(Strategy strategy, BrokerSnapshotBatch snapshotBatch) {
        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        for (StrategyOrder order : orders) {
            if (order.alpacaOrderId() == null || order.alpacaOrderId().isBlank() || order.isTerminal()) {
                continue;
            }
            Optional<AlpacaOrderData> latest = BrokerSnapshotResolver.resolveOrderIfChanged(alpacaClient, order, snapshotBatch);
            if (latest.isEmpty()) {
                continue;
            }
            applyOrderUpdate(strategy, order, latest.get());
        }
    }

    public Optional<String> applyStreamingOrderUpdate(AlpacaOrderData orderData) {
        if (orderData == null) {
            return Optional.empty();
        }

        Optional<StrategyOrder> matchingOrder = orderRepository.findByAlpacaOrderId(orderData.orderId());
        if (matchingOrder.isEmpty()) {
            matchingOrder = orderRepository.findByClientOrderId(orderData.clientOrderId());
        }
        if (matchingOrder.isEmpty()) {
            return Optional.empty();
        }

        StrategyOrder order = matchingOrder.get();
        Optional<Strategy> maybeStrategy = strategyRepository.findById(order.strategyId());
        if (maybeStrategy.isEmpty()) {
            return Optional.empty();
        }

        Strategy strategy = maybeStrategy.get();
        StrategyOrderStatus status = applyOrderUpdate(strategy, order, orderData);
        if (status == StrategyOrderStatus.FILLED || status == StrategyOrderStatus.PARTIALLY_FILLED) {
            reconcile(strategy);
        }
        return Optional.of(strategy.id());
    }

    private StrategyOrderStatus applyOrderUpdate(Strategy strategy, StrategyOrder order, AlpacaOrderData data) {
        StrategyOrderStatus previousStatus = order.status();
        BigDecimal previousFilled = order.filledQuantity() == null ? BigDecimal.ZERO : order.filledQuantity();
        StrategyOrderStatus status = StrategyService.mapOrderStatus(data.status());
        if (data.orderId() != null && !data.orderId().isBlank() && (order.alpacaOrderId() == null || order.alpacaOrderId().isBlank())) {
            order.setAlpacaOrderId(data.orderId());
        }
        order.setStatus(status);
        order.setFilledQuantity(data.filledQuantity());
        order.setFilledAveragePrice(data.filledAveragePrice());
        order.setRawResponseJson(data.rawJson());
        if (status == StrategyOrderStatus.FILLED && order.filledAt() == null) {
            order.setFilledAt(Instant.now());
        }
        orderRepository.save(order);
        Optional<Strategy> latest = strategyRepository.findById(strategy.id());
        Strategy target = latest.orElse(strategy);
        if (order.side() == StrategyOrderSide.SELL
                && status == StrategyOrderStatus.FILLED
                && previousStatus != StrategyOrderStatus.FILLED) {
            logSellCompleted(target, order);
            emailNotificationService.notifySellExecuted(target, order);
        }
        target.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(data.status()));
        target.setLatestAlpacaOrderId(order.alpacaOrderId() == null ? "" : order.alpacaOrderId());
        // An expired order only fails the strategy when it holds nothing: with shares still held the
        // row must keep managing them, not read "Position Closed" while the broker shows the position.
        if ("expired".equals(BrokerOrderStatusUtil.normalize(data.status()))
                && OwnedShares.net(orderRepository.findByStrategyId(target.id())) <= 0) {
            target.setStatus(StrategyStatus.FAILED);
            target.setCurrentState(StrategyLifecycleState.FAILED);
            target.setLastError("Alpaca order expired");
            stateMachine.transition(target, StrategyLifecycleState.FAILED, StrategyEventType.ORDER_STATUS_UPDATED,
                    "Alpaca order expired", data.rawJson());
            strategyRepository.save(target);
            return status;
        }
        if (target.status() != StrategyStatus.ACTIVE) {
            strategyRepository.save(target);
            if (target.pauseReason() == PauseReason.MANUAL_LIMIT_BUY_CANCELED) {
                logPoll(target, "ORDER_RECON", "SKIPPED",
                        "Skipping lifecycle transition because strategy is manually cancelled");
            }
            return status;
        }
        BigDecimal filled = order.filledQuantity() == null ? BigDecimal.ZERO : order.filledQuantity();
        boolean orderUnchanged = status == previousStatus && filled.compareTo(previousFilled) == 0;
        if (!orderUnchanged || target.currentState() != lifecycleStateForOrder(target, order, status)) {
            // Only a real change is recorded. Re-reading an unchanged order on every status check used to
            // write "Order BASE_BUY is SUBMITTED" each time — about 58,000 identical events.
            transitionForOrderUpdate(target, order, status);
        }
        strategyRepository.save(target);
        return status;
    }

    private void transitionForOrderUpdate(Strategy strategy, StrategyOrder order, StrategyOrderStatus status) {
        StrategyLifecycleState lifecycleState = lifecycleStateForOrder(strategy, order, status);
        StrategyEventType type = status == StrategyOrderStatus.FILLED || status == StrategyOrderStatus.PARTIALLY_FILLED
                ? StrategyEventType.ORDER_STATUS_UPDATED
                : StrategyEventType.ORDER_SUBMITTED;
        stateMachine.transition(strategy, lifecycleState, type,
                "Order " + order.stage() + " is " + status.name(),
                order.rawResponseJson());
    }

    /** The lifecycle state an order in {@code status} puts the strategy in. */
    private static StrategyLifecycleState lifecycleStateForOrder(Strategy strategy, StrategyOrder order, StrategyOrderStatus status) {
        return switch (order.stage()) {
            case BASE_BUY -> status == StrategyOrderStatus.FILLED
                    ? StrategyLifecycleState.BASE_BUY_FILLED
                    : status == StrategyOrderStatus.PARTIALLY_FILLED
                    ? StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED
                    : StrategyLifecycleState.BASE_BUY_PLACED;
            case BUY_LIMIT_1 -> status == StrategyOrderStatus.CANCELED && strategy.currentState() != null
                    ? strategy.currentState()
                    : status == StrategyOrderStatus.FILLED
                    ? StrategyLifecycleState.BUY_LIMIT_1_FILLED
                    : status == StrategyOrderStatus.PARTIALLY_FILLED
                    ? StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED
                    : StrategyLifecycleState.BUY_LIMIT_1_PLACED;
            case BUY_LIMIT_2 -> status == StrategyOrderStatus.FILLED
                    ? StrategyLifecycleState.BUY_LIMIT_2_FILLED
                    : status == StrategyOrderStatus.PARTIALLY_FILLED
                    ? StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED
                    : StrategyLifecycleState.BUY_LIMIT_2_PLACED;
            case MANUAL_BUY -> strategy.currentState() == null ? StrategyLifecycleState.BASE_BUY_FILLED : strategy.currentState();
            case TARGET_SELL, PROFIT_EXIT, STOP_LOSS, LOSS_EXIT, MANUAL_EXIT, CLOSE_POSITION -> status == StrategyOrderStatus.PARTIALLY_FILLED
                    ? StrategyLifecycleState.SELL_PARTIALLY_FILLED
                    : status == StrategyOrderStatus.FILLED
                    ? StrategyLifecycleState.COMPLETED
                    : StrategyLifecycleState.SELL_PLACED;
            default -> strategy.currentState() == null ? StrategyLifecycleState.VALIDATED : strategy.currentState();
        };
    }

    /** Buys that wait for funds instead of failing: the entry and both loss levels. A manual buy answers at once. */
    private static boolean isFundsGatedStage(StrategyStage stage) {
        return stage == StrategyStage.BASE_BUY || stage == StrategyStage.BUY_LIMIT_1 || stage == StrategyStage.BUY_LIMIT_2;
    }

    /**
     * A buy that is waiting for funds. {@code since} is when the wait began and survives refreshes, so a
     * long wait can be alerted on; {@code at} is when polling last confirmed it, so a strategy that was
     * paused or deleted stops counting.
     */
    private record FundsWait(Instant since, Instant at, String label, BigDecimal cost, BigDecimal distance, boolean alerted) {
    }

    private static final java.time.Duration FUNDS_WAIT_FRESH_FOR = java.time.Duration.ofMinutes(5);
    private java.time.Clock fundsClock = java.time.Clock.systemUTC();

    /** Lets a test move time forward to check long waits and stale waits. */
    void setFundsClockForTests(java.time.Clock clock) {
        this.fundsClock = clock;
    }

    private Instant fundsNow() {
        return Instant.now(fundsClock);
    }
    private static final java.time.Duration SETTINGS_CACHE_FOR = java.time.Duration.ofSeconds(30);
    private static final java.time.Duration VOLATILITY_CACHE_FOR = java.time.Duration.ofHours(6);

    private final java.util.concurrent.ConcurrentHashMap<String, FundsWait> waitingForFundsStrategies =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, BigDecimal> lastPriceByStrategy =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.Map.Entry<Instant, BigDecimal>> volatilityBySymbol =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile com.neuralarc.model.FundsPolicySettings fundsPolicyCache;
    private volatile Instant fundsPolicyLoadedAt = Instant.MIN;

    /** The operator's funds settings, re-read at most every 30 seconds so polling does not hit storage each cycle. */
    private com.neuralarc.model.FundsPolicySettings fundsPolicy() {
        Instant now = Instant.now();
        com.neuralarc.model.FundsPolicySettings cached = fundsPolicyCache;
        if (cached == null || now.isAfter(fundsPolicyLoadedAt.plus(SETTINGS_CACHE_FOR))) {
            try {
                cached = appSettingsService.loadFundsPolicySettings();
            } catch (RuntimeException ex) {
                cached = cached == null ? com.neuralarc.model.FundsPolicySettings.defaults() : cached;
            }
            fundsPolicyCache = cached;
            fundsPolicyLoadedAt = now;
        }
        return cached;
    }

    /** How much wider than usual this stock's bands should be; 1 when scaling is off or data is unavailable. */
    private BigDecimal volatilityMultiplier(String symbol, com.neuralarc.model.FundsPolicySettings policy) {
        if (!policy.volatilityScaling() || symbol == null || symbol.isBlank()) {
            return BigDecimal.ONE;
        }
        String key = symbol.toUpperCase(java.util.Locale.ROOT);
        java.util.Map.Entry<Instant, BigDecimal> cached = volatilityBySymbol.get(key);
        if (cached != null && Instant.now().isBefore(cached.getKey().plus(VOLATILITY_CACHE_FOR))) {
            return cached.getValue();
        }
        BigDecimal multiplier = BigDecimal.ONE;
        try {
            java.time.LocalDate today = java.time.LocalDate.now();
            multiplier = VolatilityScale.multiplier(alpacaClient.getDailyBars(symbol, today.minusDays(30), today));
        } catch (RuntimeException ex) {
            LOGGER.fine(() -> "[" + symbol + "] Volatility lookup failed; using the base bands: " + ex.getMessage());
        }
        volatilityBySymbol.put(key, java.util.Map.entry(Instant.now(), multiplier));
        return multiplier;
    }

    /** True while this strategy has a buy that is waiting for the account to have the money for it. */
    public boolean isWaitingForFunds(String strategyId) {
        return waitingForFundsStrategies.containsKey(strategyId);
    }

    private void dropStaleFundsWaits() {
        Instant cutoff = fundsNow().minus(FUNDS_WAIT_FRESH_FOR);
        waitingForFundsStrategies.entrySet().removeIf(entry -> entry.getValue().at().isBefore(cutoff));
    }

    /**
     * What other strategies on this account are waiting for money right now. A wait counts only while it
     * keeps being confirmed by polling, so a strategy that was paused or deleted cannot leave behind a
     * demand that never ends.
     */
    private List<String> fundsNeededByOthers(String strategyId) {
        dropStaleFundsWaits();
        List<String> labels = new ArrayList<>();
        waitingForFundsStrategies.forEach((id, wait) -> {
            if (!id.equals(strategyId)) {
                labels.add(wait.label());
            }
        });
        java.util.Collections.sort(labels);
        return labels;
    }

    private static final com.neuralarc.util.ChangeOnlyLog FUNDS_LOG = new com.neuralarc.util.ChangeOnlyLog();

    /** How far the market is from filling a buy: 0 at or below its limit, larger the further above it the price is. */
    private BigDecimal distanceToFill(String strategyId, BigDecimal limitPrice) {
        BigDecimal price = lastPriceByStrategy.get(strategyId);
        if (price == null || price.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return price.subtract(limitPrice).max(BigDecimal.ZERO).divide(price, 6, java.math.RoundingMode.HALF_UP);
    }

    private FundsWait registerFundsWait(Strategy strategy, StrategyStage stage, BigDecimal cost, BigDecimal limitPrice) {
        FundsWait previous = waitingForFundsStrategies.get(strategy.id());
        if (previous != null && previous.at().isBefore(fundsNow().minus(FUNDS_WAIT_FRESH_FOR))) {
            previous = null; // the earlier wait lapsed (paused, or no poll for a while): this is a new one
        }
        Instant now = fundsNow();
        FundsWait wait = new FundsWait(
                previous == null ? now : previous.since(),
                now,
                strategy.symbol() + " " + stage + " $" + cost.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(),
                cost,
                distanceToFill(strategy.id(), limitPrice),
                previous != null && previous.alerted());
        waitingForFundsStrategies.put(strategy.id(), wait);
        return wait;
    }

    /**
     * Money other waiting buys have first claim on. With several buys waiting, the one closest to filling
     * is funded first (then the one that has waited longest), so cash is not spent on a buy that may never
     * fill while a nearer one waits. Only buys that would fit in the account on their own reserve anything -
     * otherwise one oversized buy could hold up every other forever.
     */
    private List<FundsWait> waitersAhead(String strategyId, FundsWait mine, BigDecimal buyingPower) {
        dropStaleFundsWaits();
        List<FundsWait> ahead = new ArrayList<>();
        waitingForFundsStrategies.forEach((id, other) -> {
            if (id.equals(strategyId) || other.cost().compareTo(buyingPower) > 0) {
                return;
            }
            int byDistance = other.distance().compareTo(mine.distance());
            boolean first = byDistance < 0
                    || (byDistance == 0 && other.since().isBefore(mine.since()))
                    || (byDistance == 0 && other.since().equals(mine.since()) && id.compareTo(strategyId) < 0);
            if (first) {
                ahead.add(other);
            }
        });
        return ahead;
    }

    /**
     * True when this buy cannot be placed yet - the account cannot pay for it, or the money is reserved for
     * a buy ahead of it - so it is left unplaced rather than sent to be rejected. The order does not exist
     * yet, so the next poll asks again and places it as soon as money is free, for example once another
     * position has been sold.
     */
    private boolean waitingForFunds(Strategy strategy, StrategyStage stage, int quantity, BigDecimal limitPrice) {
        BigDecimal cost = limitPrice.multiply(BigDecimal.valueOf(quantity));
        Optional<BigDecimal> buyingPower = alpacaClient.getBuyingPower();
        if (buyingPower.isEmpty()) {
            FUNDS_LOG.clear(strategy.id() + "|" + stage);
            waitingForFundsStrategies.remove(strategy.id());
            clearFundsWaitStatus(strategy);
            return false;
        }
        com.neuralarc.model.FundsPolicySettings policy = fundsPolicy();
        FundsWait mine = new FundsWait(fundsNow(), fundsNow(), "", cost, distanceToFill(strategy.id(), limitPrice), false);
        BigDecimal reserved = BigDecimal.ZERO;
        List<String> reservedFor = new ArrayList<>();
        if (policy.prioritizeWaitingBuys() && FundsRetryPolicy.canAfford(buyingPower.get(), cost)) {
            FundsWait existing = waitingForFundsStrategies.get(strategy.id());
            if (existing != null) {
                mine = existing;
            }
            for (FundsWait ahead : waitersAhead(strategy.id(), mine, buyingPower.get())) {
                reserved = reserved.add(ahead.cost());
                reservedFor.add(ahead.label());
            }
        }
        if (FundsRetryPolicy.canAfford(buyingPower.get().subtract(reserved), cost)) {
            FUNDS_LOG.clear(strategy.id() + "|" + stage);
            waitingForFundsStrategies.remove(strategy.id());
            clearFundsWaitStatus(strategy);
            return false;
        }
        FundsWait wait = registerFundsWait(strategy, stage, cost, limitPrice);
        markFundsWaitStatus(strategy);
        boolean heldForOthers = !reservedFor.isEmpty() && FundsRetryPolicy.canAfford(buyingPower.get(), cost);
        String why = heldForOthers
                ? "buying power is $" + buyingPower.get().toPlainString() + ", but $" + reserved.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                + " is kept for buys closer to filling: " + String.join(", ", reservedFor)
                : "buying power is $" + buyingPower.get().toPlainString();
        String message = "[" + strategy.symbol() + "][" + stage + "] Waiting for funds: needs $" + cost.toPlainString()
                + " (" + quantity + " @ $" + limitPrice.toPlainString() + "), " + why + ". Will place it when funds are available.";
        // Said once, then quietly on each poll until the funds arrive and the order goes out.
        boolean news = FUNDS_LOG.changed(strategy.id() + "|" + stage, heldForOthers ? "held" : "waiting");
        LOGGER.log(news ? java.util.logging.Level.INFO : java.util.logging.Level.FINE, message);
        if (news) {
            stateMachine.recordAudit(strategy, StrategyEventType.BUY_WAITING_FOR_FUNDS,
                    stage + " buy of " + quantity + " @ $" + limitPrice.toPlainString() + " not placed yet: it needs $"
                            + cost.toPlainString() + " but " + why + ". It is placed when funds are available.",
                    "{\"stage\":\"" + stage + "\"}");
            strategyRepository.save(strategy);
        }
        maybeAlertLongFundsWait(strategy, stage, wait, policy);
        return true;
    }

    /** Shows "Waiting for funds" in the grid; saved with the strategy so it survives a restart. */
    private void markFundsWaitStatus(Strategy strategy) {
        if (!com.neuralarc.model.FundsWaitStatus.isWaiting(strategy)) {
            strategy.setLatestOrderStatus(com.neuralarc.model.FundsWaitStatus.LATEST_ORDER_STATUS);
            strategyRepository.save(strategy);
        }
    }

    /** The wait is over (the buy can be paid for, or its state is no longer known): stop saying so. */
    private void clearFundsWaitStatus(Strategy strategy) {
        if (com.neuralarc.model.FundsWaitStatus.isWaiting(strategy)) {
            strategy.setLatestOrderStatus("");
            strategyRepository.save(strategy);
        }
    }

    /** Emails once when a buy has waited longer than the operator asked to be told about. */
    private void maybeAlertLongFundsWait(Strategy strategy, StrategyStage stage, FundsWait wait,
                                         com.neuralarc.model.FundsPolicySettings policy) {
        int minutes = policy.fundsWaitAlertMinutes();
        if (minutes <= 0 || wait.alerted()
                || java.time.Duration.between(wait.since(), fundsNow()).toMinutes() < minutes) {
            return;
        }
        waitingForFundsStrategies.put(strategy.id(), new FundsWait(
                wait.since(), wait.at(), wait.label(), wait.cost(), wait.distance(), true));
        emailNotificationService.notifyBuyWaitingForFunds(strategy, wait.label(), minutes);
        stateMachine.recordAudit(strategy, StrategyEventType.BUY_WAITING_FOR_FUNDS,
                stage + " buy has now waited " + minutes + " minutes for funds (" + wait.label()
                        + "); an alert was sent if email alerts are on for Live buys.",
                "{\"stage\":\"" + stage + "\",\"waitedMinutes\":" + minutes + "}");
        strategyRepository.save(strategy);
    }

    // One buy decision per strategy at a time, across every engine and thread in the process: a poll, an
    // edit and a scheduled reposition can all reach this method for the same strategy, and each checks
    // "is one already working?" before it sends. Without the lock two of them can both answer no.
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.locks.ReentrantLock> BUY_LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private StrategyOrder submitBuyOrder(
            Strategy strategy,
            StrategyStage stage,
            int quantity,
            BigDecimal limitPrice,
            StrategyLifecycleState lifecycleState,
            String message,
            boolean enforceTradableSession
    ) {
        java.util.concurrent.locks.ReentrantLock lock =
                BUY_LOCKS.computeIfAbsent(strategy.id(), id -> new java.util.concurrent.locks.ReentrantLock());
        lock.lock();
        try {
            return submitBuyOrderLocked(strategy, stage, quantity, limitPrice, lifecycleState, message, enforceTradableSession);
        } finally {
            lock.unlock();
        }
    }

    private StrategyOrder submitBuyOrderLocked(
            Strategy strategy,
            StrategyStage stage,
            int quantity,
            BigDecimal limitPrice,
            StrategyLifecycleState lifecycleState,
            String message,
            boolean enforceTradableSession
    ) {
        if (!isAutoExecutionAllowed(strategy.id())) {
            return null;
        }
        // Read fresh: a poll can decide to buy from an order list taken before another path (a reposition,
        // a manual action) placed this very order. DTSS and DLXY failed that way, 0.2s after a reposition.
        List<StrategyOrder> currentOrders = orderRepository.findByStrategyId(strategy.id());
        if (hasPendingStage(currentOrders, stage)) {
            LOGGER.info("[" + strategy.symbol() + "][" + stage + "] A " + stage
                    + " order is already working; not placing a duplicate.");
            return null;
        }
        if (stage == StrategyStage.BUY_LIMIT_2
                && !StrategyStageSupport.isLossLevelFilled(strategy, currentOrders, StrategyStage.BUY_LIMIT_1)) {
            // Level 2 is only placed once level 1 has filled; no path may put it up front.
            LOGGER.fine(() -> "[" + strategy.symbol() + "][BUY_LIMIT_2] Not placed: Buy Limit 1 has not filled.");
            return null;
        }
        if (isFundsGatedStage(stage)) {
            if (FundsRetryPolicy.recentlyRejectedForFunds(currentOrders, stage, Instant.now())) {
                return null;
            }
            if (waitingForFunds(strategy, stage, quantity, limitPrice)) {
                return null;
            }
        }
        // Broker should be the source of truth for whether off-hours orders are accepted.
        // Numbered from the same list the pending check just used, so a second attempt that raced this one
        // builds the same id and is refused by the broker instead of filling twice.
        String clientOrderId = idempotentClientOrderId(strategy, stage, currentOrders);
        TimeInForce timeInForce = strategy.timeInForce() == null ? TimeInForce.DAY : strategy.timeInForce();
        AlpacaOrderData submitted = alpacaClient.submitLimitBuyOrder(
                strategy.symbol(),
                quantity,
                limitPrice,
                clientOrderId,
                timeInForce
        );
        if (submitted.duplicateClientOrderId()) {
            // The broker already has this exact order. Sending another would be the double-fill this
            // id exists to prevent, so record why nothing was sent and let reconciliation adopt it.
            LOGGER.warning(() -> "Broker already holds " + stage + " order " + clientOrderId + " for "
                    + strategy.symbol() + "; not submitting a duplicate.");
            stateMachine.transition(strategy, strategy.currentState(),
                    StrategyEventType.ORDER_STATUS_UPDATED,
                    "Skipped a duplicate " + stage + " submission: the broker already has this order",
                    submitted.rawJson());
            strategyRepository.save(strategy);
            return null;
        }
        Instant submittedAt = submitted.submittedAt() == null ? Instant.now() : submitted.submittedAt();
        StrategyOrder order = new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                stage,
                submitted.orderId(),
                clientOrderId,
                strategy.symbol(),
                StrategyOrderSide.BUY,
                StrategyOrderType.LIMIT,
                limitPrice,
                BigDecimal.ZERO,
                BigDecimal.valueOf(quantity),
                submitted.filledQuantity(),
                submitted.filledAveragePrice(),
                StrategyService.mapOrderStatus(submitted.status()),
                submittedAt,
                Instant.now(),
                null,
                submitted.rawJson(),
                timeInForce
        );
        if (order.status() == StrategyOrderStatus.REJECTED || order.status() == StrategyOrderStatus.FAILED) {
            orderRepository.save(order);
            String normalizedSubmittedStatus = BrokerOrderStatusUtil.normalize(submitted.status());
            if (isRetryableBrokerConnectivityFailure(normalizedSubmittedStatus)) {
                strategy.setLastError("Unable to reach broker. Retrying position.");
                strategy.setLatestOrderStatus(normalizedSubmittedStatus);
                strategy.setLatestAlpacaOrderId("");
                stateMachine.transition(strategy, strategy.currentState(),
                        StrategyEventType.ORDER_STATUS_UPDATED,
                        "Unable to reach broker; retrying order submission",
                        submitted.rawJson());
                strategyRepository.save(strategy);
                return order;
            }
            String failureMessage = failureMessage(submitted.rawJson(), stage);
            if (isFundsGatedStage(stage) && FundsRetryPolicy.isInsufficientFunds(submitted.rawJson())) {
                // The position is still held; only this extra buy could not be funded. Failing the whole
                // strategy would stop managing its stop loss and exits, so it stays as it was and the
                // buy is placed again on a later poll, once buying power has been freed.
                LOGGER.warning(() -> "[" + strategy.symbol() + "][" + stage + "] Rejected for insufficient buying power;"
                        + " the position stays managed and the buy is retried when funds are available.");
                registerFundsWait(strategy, stage, limitPrice.multiply(BigDecimal.valueOf(quantity)), limitPrice);
                strategy.setLatestOrderStatus(com.neuralarc.model.FundsWaitStatus.LATEST_ORDER_STATUS);

                stateMachine.recordAudit(strategy, StrategyEventType.BUY_WAITING_FOR_FUNDS,
                        stage + " buy of " + quantity + " @ $" + limitPrice.toPlainString()
                                + " rejected by the broker for insufficient buying power; it is placed again when funds are available.",
                        "{\"stage\":\"" + stage + "\"}");
                strategyRepository.save(strategy);
                return order;
            }
            if (isQueueableSessionRejection(submitted.rawJson())) {
                strategy.clearLastError();
                strategy.setLatestOrderStatus("QUEUED_FOR_OPEN");
                strategy.setLatestAlpacaOrderId("");
                strategy.setLastTriggeredRuleType(StrategyStageSupport.ruleNameForStage(stage));
                stateMachine.transition(strategy, StrategyLifecycleState.QUEUED_FOR_OPEN,
                        StrategyEventType.ORDER_STATUS_UPDATED,
                        "Order queued for next market open after broker rejection",
                        submitted.rawJson());
                strategyRepository.save(strategy);
                return order;
            }
            strategy.setLastError(failureMessage);
            strategy.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(submitted.status()));
            strategy.setLatestAlpacaOrderId("");
            stateMachine.transition(strategy, StrategyLifecycleState.FAILED,
                    StrategyEventType.STRATEGY_FAILED,
                    failureMessage,
                    submitted.rawJson());
            strategyRepository.save(strategy);
            return order;
        }
        orderRepository.save(order);
        WashSaleAudit.record(washSaleLedger, stateMachine, strategy);
        waitingForFundsStrategies.remove(strategy.id());
        alpacaClient.reserveBuyingPower(limitPrice.multiply(BigDecimal.valueOf(quantity)));
        emailNotificationService.notifyBuyExpected(strategy, order);
        strategy.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(submitted.status()));
        strategy.setLatestAlpacaOrderId(submitted.orderId());
        strategy.setLastTriggeredRuleType(StrategyStageSupport.ruleNameForStage(stage));
        stateMachine.transition(strategy, lifecycleState, StrategyEventType.ORDER_SUBMITTED, message, submitted.rawJson());
        strategyRepository.save(strategy);
        return order;
    }

    /**
     * Caps a sell at the shares the broker says are held, less those already committed to this
     * strategy's working sells, so no path can sell past flat into a short. Read fresh from the broker
     * and the order store, never from the poll's earlier snapshot.
     */
    private int sellableQuantity(Strategy strategy, StrategyStage stage, int requested) {
        if (requested <= 0) {
            return 0;
        }
        BigDecimal held = alpacaClient.getPosition(strategy.symbol())
                .map(AlpacaPositionData::quantity)
                .orElse(BigDecimal.ZERO);
        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        int allowed = SellQuantityGuard.allowed(requested, held, orders);
        if (allowed < requested) {
            String detail = "Sell of " + requested + " capped to " + allowed + ": broker holds " + held.toPlainString()
                    + " share(s) and " + SellQuantityGuard.committedToSells(orders)
                    + " are already committed to working sell orders";
            LOGGER.warning("[" + strategy.symbol() + "][" + stage + "] " + detail);
            stateMachine.transition(strategy, strategy.currentState(), StrategyEventType.ORDER_STATUS_UPDATED,
                    detail, "{\"symbol\":\"" + strategy.symbol() + "\"}");
            strategyRepository.save(strategy);
        }
        return allowed;
    }

    private StrategyOrder submitSellOrder(
            Strategy strategy,
            StrategyStage stage,
            BigDecimal quantity,
            BigDecimal limitPrice,
            TimeInForce timeInForce,
            StrategyLifecycleState lifecycleState,
            String message,
            StrategyEventType eventType
    ) {
        if (!isAutoExecutionAllowed(strategy.id())) {
            return null;
        }
        int requestedQuantity = sellableQuantity(strategy, stage,
                quantity.setScale(0, java.math.RoundingMode.DOWN).intValue());
        if (requestedQuantity <= 0) {
            return null;
        }
        String clientOrderId = idempotentClientOrderId(strategy, stage);
        TimeInForce effectiveTimeInForce = timeInForce == null ? TimeInForce.DAY : timeInForce;
        AlpacaOrderData submitted = alpacaClient.submitLimitSellOrder(
                strategy.symbol(), requestedQuantity, limitPrice, clientOrderId, effectiveTimeInForce);
        Instant submittedAt = submitted.submittedAt() == null ? Instant.now() : submitted.submittedAt();
        StrategyOrder order = new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                stage,
                submitted.orderId(),
                clientOrderId,
                strategy.symbol(),
                StrategyOrderSide.SELL,
                StrategyOrderType.LIMIT,
                limitPrice,
                BigDecimal.ZERO,
                BigDecimal.valueOf(requestedQuantity),
                submitted.filledQuantity(),
                submitted.filledAveragePrice(),
                StrategyService.mapOrderStatus(submitted.status()),
                submittedAt,
                Instant.now(),
                null,
                submitted.rawJson(),
                effectiveTimeInForce
        );
        if (order.status() == StrategyOrderStatus.REJECTED || order.status() == StrategyOrderStatus.FAILED) {
            orderRepository.save(order);
            String normalizedSubmittedStatus = BrokerOrderStatusUtil.normalize(submitted.status());
            if (isRetryableBrokerConnectivityFailure(normalizedSubmittedStatus)) {
                strategy.setLastError("Unable to reach broker. Retrying position.");
                strategy.setLatestOrderStatus(normalizedSubmittedStatus);
                strategy.setLatestAlpacaOrderId("");
                stateMachine.transition(strategy, strategy.currentState(),
                        StrategyEventType.ORDER_STATUS_UPDATED,
                        "Unable to reach broker; retrying order submission",
                        submitted.rawJson());
                strategyRepository.save(strategy);
                return order;
            }
            String failureMessage = failureMessage(submitted.rawJson(), stage);
            if (isQueueableSessionRejection(submitted.rawJson())) {
                strategy.clearLastError();
                strategy.setLatestOrderStatus("QUEUED_FOR_OPEN");
                strategy.setLatestAlpacaOrderId("");
                strategy.setLastTriggeredRuleType(StrategyStageSupport.ruleNameForStage(stage));
                stateMachine.transition(strategy, StrategyLifecycleState.QUEUED_FOR_OPEN,
                        StrategyEventType.ORDER_STATUS_UPDATED,
                        "Order queued for next market open after broker rejection",
                        submitted.rawJson());
                strategyRepository.save(strategy);
                return order;
            }
            strategy.setLastError(failureMessage);
            strategy.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(submitted.status()));
            strategy.setLatestAlpacaOrderId("");
            stateMachine.transition(strategy, StrategyLifecycleState.FAILED,
                    StrategyEventType.STRATEGY_FAILED,
                    failureMessage,
                    submitted.rawJson());
            strategyRepository.save(strategy);
            return order;
        }
        orderRepository.save(order);
        notifyImmediateFilledSell(strategy, order);
        strategy.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(submitted.status()));
        strategy.setLatestAlpacaOrderId(submitted.orderId());
        strategy.setLastTriggeredRuleType(StrategyStageSupport.ruleNameForStage(stage));
        stateMachine.transition(strategy, lifecycleStateForSubmittedSell(order, lifecycleState), eventType, message, submitted.rawJson());
        strategyRepository.save(strategy);
        return order;
    }

    private StrategyOrder submitTrailingStopSellOrder(
            Strategy strategy,
            BigDecimal quantity,
            StrategyLifecycleState lifecycleState,
            String message,
            StrategyEventType eventType
    ) {
        if (!isAutoExecutionAllowed(strategy.id())) {
            return null;
        }
        int requestedQuantity = sellableQuantity(strategy, StrategyStage.PROFIT_EXIT,
                quantity.setScale(0, java.math.RoundingMode.DOWN).intValue());
        if (requestedQuantity <= 0) {
            return null;
        }
        String clientOrderId = idempotentClientOrderId(strategy, StrategyStage.PROFIT_EXIT);
        boolean automaticStopSell = strategy.profitControlMode() == ProfitControlMode.AUTOMATIC_STOP_SELL;
        BigDecimal trailPercent = automaticStopSell
                ? (strategy.automaticStopSellTrailingType() == TrailingType.PERCENTAGE
                        ? strategy.automaticStopSellTrailingValue()
                        : BigDecimal.ZERO)
                : (strategy.profitHoldType() == ProfitHoldType.PERCENT_TRAILING
                        ? strategy.profitHoldPercent()
                        : BigDecimal.ZERO);
        BigDecimal trailPrice = automaticStopSell
                ? (strategy.automaticStopSellTrailingType() == TrailingType.FIXED_AMOUNT
                        ? strategy.automaticStopSellTrailingValue()
                        : BigDecimal.ZERO)
                : (strategy.profitHoldType() == ProfitHoldType.FIXED_AMOUNT_TRAILING
                        ? strategy.profitHoldAmount()
                        : BigDecimal.ZERO);
        AlpacaOrderData submitted = alpacaClient.submitTrailingStopSellOrder(
                strategy.symbol(),
                requestedQuantity,
                trailPercent,
                trailPrice,
                clientOrderId
        );
        Instant submittedAt = submitted.submittedAt() == null ? Instant.now() : submitted.submittedAt();
        StrategyOrder order = new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                StrategyStage.PROFIT_EXIT,
                submitted.orderId(),
                clientOrderId,
                strategy.symbol(),
                StrategyOrderSide.SELL,
                StrategyOrderType.TRAILING_STOP,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.valueOf(requestedQuantity),
                submitted.filledQuantity(),
                submitted.filledAveragePrice(),
                StrategyService.mapOrderStatus(submitted.status()),
                submittedAt,
                Instant.now(),
                null,
                submitted.rawJson()
        );
        if (order.status() == StrategyOrderStatus.REJECTED || order.status() == StrategyOrderStatus.FAILED) {
            orderRepository.save(order);
            String normalizedSubmittedStatus = BrokerOrderStatusUtil.normalize(submitted.status());
            if (isRetryableBrokerConnectivityFailure(normalizedSubmittedStatus)) {
                strategy.setLastError("Unable to reach broker. Retrying position.");
                strategy.setLatestOrderStatus(normalizedSubmittedStatus);
                strategy.setLatestAlpacaOrderId("");
                stateMachine.transition(strategy, strategy.currentState(),
                        StrategyEventType.ORDER_STATUS_UPDATED,
                        "Unable to reach broker; retrying order submission",
                        submitted.rawJson());
                strategyRepository.save(strategy);
                return order;
            }
            String failureMessage = failureMessage(submitted.rawJson(), StrategyStage.PROFIT_EXIT);
            if (isQueueableSessionRejection(submitted.rawJson())) {
                strategy.clearLastError();
                strategy.setLatestOrderStatus("QUEUED_FOR_OPEN");
                strategy.setLatestAlpacaOrderId("");
                strategy.setLastTriggeredRuleType("ALPACA_TRAILING_STOP");
                stateMachine.transition(strategy, StrategyLifecycleState.QUEUED_FOR_OPEN,
                        StrategyEventType.ORDER_STATUS_UPDATED,
                        "Order queued for next market open after broker rejection",
                        submitted.rawJson());
                strategyRepository.save(strategy);
                return order;
            }
            strategy.setLastError(failureMessage);
            strategy.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(submitted.status()));
            strategy.setLatestAlpacaOrderId("");
            stateMachine.transition(strategy, StrategyLifecycleState.FAILED,
                    StrategyEventType.STRATEGY_FAILED,
                    failureMessage,
                    submitted.rawJson());
            strategyRepository.save(strategy);
            return order;
        }
        orderRepository.save(order);
        notifyImmediateFilledSell(strategy, order);
        strategy.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(submitted.status()));
        strategy.setLatestAlpacaOrderId(submitted.orderId());
        strategy.setLastTriggeredRuleType("ALPACA_TRAILING_STOP");
        stateMachine.transition(strategy, lifecycleStateForSubmittedSell(order, lifecycleState), eventType, message, submitted.rawJson());
        strategyRepository.save(strategy);
        return order;
    }

    private void notifyImmediateFilledSell(Strategy strategy, StrategyOrder order) {
        if (order.side() != StrategyOrderSide.SELL || order.status() != StrategyOrderStatus.FILLED) {
            return;
        }
        if (order.filledAt() == null) {
            order.setFilledAt(Instant.now());
            orderRepository.save(order);
        }
        logSellCompleted(strategy, order);
        emailNotificationService.notifySellExecuted(strategy, order);
    }

    private void logSellCompleted(Strategy strategy, StrategyOrder order) {
        TRADE_LOGGER.info(() -> "SELL_COMPLETED symbol=" + strategy.symbol()
                + " stage=" + order.stage()
                + " quantity=" + order.filledQuantity().toPlainString()
                + " averagePrice=" + order.filledAveragePrice().toPlainString()
                + " alpacaOrderId=" + safeLogValue(order.alpacaOrderId())
                + " strategyId=" + strategy.id());
    }

    private String safeLogValue(String value) {
        return value == null || value.isBlank() ? "-" : value.trim();
    }

    private StrategyLifecycleState lifecycleStateForSubmittedSell(StrategyOrder order, StrategyLifecycleState fallback) {
        if (order.side() != StrategyOrderSide.SELL) {
            return fallback;
        }
        if (order.status() == StrategyOrderStatus.FILLED) {
            return StrategyLifecycleState.COMPLETED;
        }
        if (order.status() == StrategyOrderStatus.PARTIALLY_FILLED) {
            return StrategyLifecycleState.SELL_PARTIALLY_FILLED;
        }
        return fallback;
    }

    private boolean hasPendingOrFilledStage(List<StrategyOrder> orders, StrategyStage stage) {
        return orders.stream().anyMatch(order -> order.stage() == stage && (order.isPending() || order.status() == StrategyOrderStatus.FILLED));
    }

    private boolean isRetryableBrokerConnectivityFailure(String normalizedStatus) {
        return "failed_transport".equals(normalizedStatus);
    }

    /** A buy still working, or filled buys not yet sold: something at the broker this strategy owns. */
    private static boolean hasLiveExposure(List<StrategyOrder> orders) {
        BigDecimal held = BigDecimal.ZERO;
        for (StrategyOrder order : orders) {
            if (order.side() == StrategyOrderSide.BUY && order.isPending()) {
                return true;
            }
            BigDecimal filled = order.filledQuantity() == null ? BigDecimal.ZERO : order.filledQuantity();
            held = order.side() == StrategyOrderSide.BUY ? held.add(filled) : held.subtract(filled);
        }
        return held.signum() > 0;
    }

    private boolean hasPendingStage(List<StrategyOrder> orders, StrategyStage stage) {
        return orders.stream().anyMatch(order -> order.stage() == stage && order.isPending());
    }
    /**
     * An id the broker will refuse a second time. The attempt number is how many orders this strategy
     * already has at this stage, so a genuine re-placement (an expired entry re-posted, a trailing
     * exit raised) gets a new id while a repeat of the same submission — from a second app instance,
     * or a restart that lost the local record — collides and is rejected instead of filled twice.
     */
    private String idempotentClientOrderId(Strategy strategy, StrategyStage stage) {
        return idempotentClientOrderId(strategy, stage, orderRepository.findByStrategyId(strategy.id()));
    }

    private String idempotentClientOrderId(Strategy strategy, StrategyStage stage, List<StrategyOrder> orders) {
        int attempt = (int) orders.stream()
                .filter(order -> order.stage() == stage)
                .count();
        return StrategyService.buildIdempotentClientOrderId(strategy, stage, workspaceCodeResolver, attempt);
    }

    /**
     * Puts a strategy back to its working-entry state when it was moved past it without an entry fill
     * of its own, which is how a row showed "Stop loss active (no shares held)" for an order still working.
     */
    private void revertToPendingEntryState(Strategy strategy, List<StrategyOrder> orders) {
        StrategyLifecycleState state = strategy.currentState();
        if (state == null || !(state == StrategyLifecycleState.STOP_LOSS_ACTIVE
                || state == StrategyLifecycleState.PROFIT_HOLD_ACTIVE
                || state == StrategyLifecycleState.BASE_BUY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_1_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_FILLED)) {
            return;
        }
        orders.stream()
                .filter(order -> StrategyStageSupport.isEntryStage(order.stage()) && order.isPending())
                .max(Comparator.comparing(StrategyOrder::submittedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .ifPresent(pending -> {
                    stateMachine.transition(strategy, lifecycleStateForOrder(strategy, pending, pending.status()),
                            StrategyEventType.ORDER_STATUS_UPDATED,
                            "Entry order " + pending.stage() + " is still working; no shares of this entry are held yet",
                            "{\"clientOrderId\":\"" + pending.clientOrderId() + "\"}");
                    strategyRepository.save(strategy);
                });
    }

    private boolean shouldActivateStopLossMonitoring(Strategy strategy, List<StrategyOrder> orders) {
        if (!strategy.automatedStopLossEnabled()) {
            return false;
        }
        StrategyLifecycleState state = strategy.currentState();
        if (state == StrategyLifecycleState.STOP_LOSS_ACTIVE) {
            // Already active: "activating" it again on every poll wrote ~97,000 identical events.
            return false;
        }
        if (state == StrategyLifecycleState.SELL_PLACED
                || state == StrategyLifecycleState.SELL_PARTIALLY_FILLED
                || state == StrategyLifecycleState.PROFIT_HOLD_ACTIVE) {
            return false;
        }
        return orders.stream().noneMatch(order -> StrategyStageSupport.isExitStage(order.stage())
                && (order.isPending() || order.status() == StrategyOrderStatus.FILLED));
    }

    private Optional<StrategyOrder> latestFilledExitOrder(List<StrategyOrder> orders) {
        return orders.stream()
                .filter(order -> StrategyStageSupport.isExitStage(order.stage()) && order.status() == StrategyOrderStatus.FILLED)
                .max(Comparator.comparing(StrategyOrder::filledAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(StrategyOrder::submittedAt, Comparator.nullsLast(Comparator.naturalOrder())));
    }

    private static final com.neuralarc.util.ChangeOnlyLog POLL_LOG_CHANGES = new com.neuralarc.util.ChangeOnlyLog();
    // The price moves on every poll; it must not make an otherwise unchanged poll look new.
    private static final java.util.regex.Pattern VOLATILE_POLL_DETAILS =
            java.util.regex.Pattern.compile("latestPrice=[^,]*,\\s*|priceSource=\\w+");

    private void logPoll(Strategy strategy, String scope, String status, String details) {
        // The banners and the start/end of an ordinary poll are trace output: 68,000 evaluations a day.
        // The poll's state (position, open orders, lifecycle) is still logged whenever it changes.
        boolean routine = "STARTED".equals(status) || "COMPLETED".equals(status) || "SKIPPED".equals(status);
        if (!routine) {
            LOGGER.info(() -> "[POLL][" + strategy.symbol() + "][" + scope + "][" + status + "] " + details);
            return;
        }
        String shape = VOLATILE_POLL_DETAILS.matcher(details == null ? "" : details).replaceAll("");
        boolean changed = !"COMPLETED".equals(status)
                && POLL_LOG_CHANGES.changed(strategy.id() + "|" + scope + "|" + status, shape);
        java.util.logging.Level level = changed ? java.util.logging.Level.INFO : java.util.logging.Level.FINE;
        LOGGER.log(level, () -> "[POLL][" + strategy.symbol() + "][" + scope + "][" + status + "] " + details);
    }

    private void logRule(Strategy strategy, String ruleName, String status, String details, List<RuleOutcome> outcomes) {
        // A rule that is skipped for the same reason as last poll is not news; one that acts always is.
        boolean passive = "SKIPPED".equals(status);
        if (!passive) {
            // Acting breaks the run of skips, so the next skip is news again.
            POLL_LOG_CHANGES.clear(strategy.id() + "|" + ruleName);
        }
        boolean changed = !passive || POLL_LOG_CHANGES.changed(strategy.id() + "|" + ruleName, status + "|" + details);
        java.util.logging.Level level = changed ? java.util.logging.Level.INFO : java.util.logging.Level.FINE;
        LOGGER.log(level, () -> "[POLL][" + strategy.symbol() + "][" + ruleName + "][" + status + "] " + details);
        if (outcomes != null) {
            outcomes.add(new RuleOutcome(ruleName, status, details));
        }
    }

    private boolean isAutoExecutionAllowed(String strategyId) {
        return strategyRepository.findById(strategyId).map(strategy -> strategy.status() == StrategyStatus.ACTIVE).orElse(false);
    }

    private boolean isManuallyCanceled(String strategyId) {
        Optional<Strategy> latest = strategyRepository.findById(strategyId);
        return latest.isPresent() && latest.get().status() == StrategyStatus.PAUSED
                && latest.get().pauseReason() == PauseReason.MANUAL_LIMIT_BUY_CANCELED;
    }
}
