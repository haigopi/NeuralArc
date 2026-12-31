package com.neuralarc.service;

import com.neuralarc.api.AlpacaClient;
import com.neuralarc.db.SqliteRemoteSyncSuppressionRepository;
import com.neuralarc.api.AlpacaPositionData;
import com.neuralarc.model.*;
import com.neuralarc.util.BrokerOrderStatusUtil;
import com.neuralarc.util.ClientOrderId;
import com.neuralarc.util.Monetary;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.logging.Logger;

public class StrategyService {
    private static final Logger LOGGER = Logger.getLogger(StrategyService.class.getName());
    public static final String EXIT_SOURCE_JSON_KEY = "neuralarcExitSource";
    public static final String EXIT_SUBMISSION_TYPE_JSON_KEY = "neuralarcSubmissionType";
    /**
     * The broker's average entry for the whole position at the moment a sell was submitted. Recorded
     * so realized P&amp;L can be measured against what the shares actually cost, even when the strategy's
     * own order history accounts for fewer shares than the sell closed. Absent when the broker did not
     * report one — absence means "no basis recorded", which is not the same as a basis of zero.
     */
    public static final String BROKER_AVERAGE_ENTRY_JSON_KEY = "neuralarcBrokerAverageEntry";

    private final StrategyRepository strategyRepository;
    private final StrategyOrderRepository orderRepository;
    private final SharedPositionCap sharedPositionCap;
    private final StrategyExecutionEventRepository eventRepository;
    private final AlpacaClient alpacaClient;
    private final StrategyValidator validator;
    private final boolean liveTradingEnabled;
    private final StrategyMode defaultStrategyMode;
    private final StrategyStateMachine stateMachine;
    private final StrategyEngine strategyEngine;
    private final PendingLimitOrderCanceler pendingLimitOrderCanceler;
    private final LiveStrategyPromotionFactory liveStrategyPromotionFactory;
    private final AppSettingsService appSettingsService;
    private final MarketHoursService marketHoursService;
    private final ManualBuyOrderSubmitter manualBuyOrderSubmitter;
    private WorkspaceCodeResolver workspaceCodeResolver = WorkspaceCodeResolver.unassigned();
    private SqliteRemoteSyncSuppressionRepository remoteSyncSuppressionRepository;

    /**
     * Optional: when absent (tests, alternative wiring) the remote sync simply keeps its previous
     * behavior of recreating every broker symbol.
     */
    public void setRemoteSyncSuppressionRepository(SqliteRemoteSyncSuppressionRepository repository) {
        this.remoteSyncSuppressionRepository = repository;
    }

    /** Records that the operator removed this symbol so the broker sync stops resurrecting it. */
    public void suppressRemoteSync(String symbol) {
        if (remoteSyncSuppressionRepository != null) {
            remoteSyncSuppressionRepository.suppress(symbol, defaultStrategyMode);
        }
    }

    /** Clears a prior deletion once the operator deliberately tracks the symbol again. */
    public void allowRemoteSync(String symbol) {
        if (remoteSyncSuppressionRepository != null) {
            remoteSyncSuppressionRepository.clear(symbol, defaultStrategyMode);
        }
    }

    public StrategyService(
            StrategyRepository strategyRepository,
            StrategyOrderRepository orderRepository,
            StrategyExecutionEventRepository eventRepository,
            AlpacaClient alpacaClient,
            StrategyValidator validator,
            boolean liveTradingEnabled,
            StrategyMode defaultStrategyMode
    ) {
        this(
                strategyRepository,
                orderRepository,
                eventRepository,
                alpacaClient,
                validator,
                liveTradingEnabled,
                defaultStrategyMode,
                new AppSettingsService(),
                new MarketHoursService()
        );
    }

    public StrategyService(
            StrategyRepository strategyRepository,
            StrategyOrderRepository orderRepository,
            StrategyExecutionEventRepository eventRepository,
            AlpacaClient alpacaClient,
            StrategyValidator validator,
            boolean liveTradingEnabled,
            StrategyMode defaultStrategyMode,
            AppSettingsService appSettingsService,
            MarketHoursService marketHoursService
    ) {
        this.strategyRepository = strategyRepository;
        this.orderRepository = orderRepository;
        this.sharedPositionCap = new SharedPositionCap(strategyRepository, orderRepository);
        this.eventRepository = eventRepository;
        this.alpacaClient = alpacaClient;
        this.validator = validator;
        this.liveTradingEnabled = liveTradingEnabled;
        this.defaultStrategyMode = defaultStrategyMode == null ? StrategyMode.PAPER : defaultStrategyMode;
        this.appSettingsService = appSettingsService;
        this.marketHoursService = marketHoursService;
        StrategyEventBus eventBus = new StrategyEventBus();
        this.stateMachine = new StrategyStateMachine(eventRepository, eventBus);
        this.strategyEngine = new StrategyEngine(
                strategyRepository,
                orderRepository,
                stateMachine,
                alpacaClient,
                appSettingsService,
                marketHoursService
        );
        this.pendingLimitOrderCanceler = new PendingLimitOrderCanceler(alpacaClient, orderRepository);
        this.liveStrategyPromotionFactory = new LiveStrategyPromotionFactory();
        this.manualBuyOrderSubmitter = new ManualBuyOrderSubmitter(
                strategyRepository,
                orderRepository,
                alpacaClient,
                stateMachine
        );
        if (appSettingsService != null) {
            WashSaleLedger washSaleLedger = new WashSaleLedger(appSettingsService);
            strategyEngine.setWashSaleLedger(washSaleLedger);
            manualBuyOrderSubmitter.setWashSaleLedger(washSaleLedger);
        }
    }

    private boolean serviceModeMatches(Strategy strategy) {
        return strategy != null && strategy.mode() == defaultStrategyMode;
    }

    private String serviceModeMismatchMessage(Strategy strategy) {
        StrategyMode strategyMode = strategy == null ? null : strategy.mode();
        return "Strategy " + (strategyMode == null ? "mode" : strategyMode.name())
                + " does not match this " + defaultStrategyMode.name() + " broker service";
    }

    public StrategyCreationResult createAndActivate(Strategy strategy) {
        List<String> errors = validator.validate(strategy);
        if (strategy.mode() == StrategyMode.LIVE && !liveTradingEnabled) {
            errors.add("LIVE mode is disabled. Set trading.live.enabled=true to allow live trading.");
        }
        if (!errors.isEmpty()) {
            strategy.setStatus(StrategyStatus.FAILED);
            strategy.setCurrentState(StrategyLifecycleState.FAILED);
            strategy.setLastError(String.join("; ", errors));
            strategyRepository.save(strategy);
            stateMachine.transition(strategy, StrategyLifecycleState.FAILED, StrategyEventType.VALIDATION_FAILED, strategy.lastError(), "{}");
            return StrategyCreationResult.failed(strategy.lastError());
        }

        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.VALIDATED);
        strategy.setPauseReason(PauseReason.NONE);
        strategy.clearLastError();
        // Deliberately tracking this symbol again overrides any earlier deletion.
        allowRemoteSync(strategy.symbol());
        strategyRepository.save(strategy);
        stateMachine.transition(strategy, StrategyLifecycleState.VALIDATED, StrategyEventType.STRATEGY_CREATED, "Strategy validated", "{}");

        StrategyOrder order = strategyEngine.submitBaseBuy(strategy, false);
        if ((order == null || order.alpacaOrderId() == null || order.alpacaOrderId().isBlank())
                && strategyEngine.isWaitingForFunds(strategy.id())) {
            // The account cannot pay for the entry yet. The strategy stays active and every poll tries
            // again, so the buy goes out as soon as funds are free instead of the strategy failing.
            return StrategyCreationResult.success(strategy.id(), "", "", "");
        }
        if (order == null || order.alpacaOrderId() == null || order.alpacaOrderId().isBlank()) {
            strategy.setStatus(StrategyStatus.FAILED);
            strategy.setCurrentState(StrategyLifecycleState.FAILED);
            String error = strategy.lastError() == null || strategy.lastError().isBlank()
                    ? "Failed to submit base buy order"
                    : strategy.lastError();
            strategy.setLastError(error);
            strategyRepository.save(strategy);
            stateMachine.transition(strategy, StrategyLifecycleState.FAILED, StrategyEventType.STRATEGY_FAILED, error, "{}");
            return StrategyCreationResult.failed(error);
        }
        return StrategyCreationResult.success(strategy.id(), order.id(), order.alpacaOrderId(), order.clientOrderId());
    }

    public Optional<Strategy> updateStrategy(Strategy strategy) {
        Optional<Strategy> existing = strategyRepository.findById(strategy.id());
        if (existing.isEmpty()) {
            return Optional.empty();
        }

        List<String> errors = validator.validate(strategy);
        if (!errors.isEmpty()) {
            strategy.setLastError(String.join("; ", errors));
            strategyRepository.save(strategy);
            return Optional.empty();
        }

        Strategy persisted = existing.get();
        boolean refreshActiveOrders = persisted.status() == StrategyStatus.ACTIVE;
        boolean resubmitClosedStrategy = shouldResubmitClosedStrategyAfterEdit(persisted)
                && strategyEngine.canAutoRetryFailed(persisted);
        boolean resubmitManualCancelStrategy = shouldResubmitManualCancelStrategyAfterEdit(persisted)
                && strategyEngine.canAutoRetryFailed(persisted);
        boolean resubmitEditedStrategy = resubmitClosedStrategy || resubmitManualCancelStrategy;
        boolean canceledOpenEntryOrders = false;
        List<StrategyEngine.WorkingSell> workingSells = refreshActiveOrders
                ? workingSells(persisted)
                : List.of();
        if (refreshActiveOrders) {
            // For active strategies, cancel any currently open Alpaca orders before applying
            // edited pricing/quantity so new orders are created from updated settings.
            canceledOpenEntryOrders = cancelOwnRemoteOrders(persisted);
        }

        strategy.clearLastError();
        strategy.setPauseReason(PauseReason.NONE);
        if (resubmitEditedStrategy) {
            cancelPendingLocalOrders(persisted);
            strategy.setStatus(StrategyStatus.ACTIVE);
            strategy.setCurrentState(StrategyLifecycleState.CREATED);
            strategy.setLatestOrderStatus("");
            strategy.setLatestAlpacaOrderId("");
        }
        strategyRepository.save(strategy);
        stateMachine.transition(strategy, strategy.currentState(), StrategyEventType.STRATEGY_UPDATED, "Strategy updated", "{}");

        if (refreshActiveOrders && strategy.status() == StrategyStatus.ACTIVE) {
            if (canceledOpenEntryOrders && shouldRepostEntryAfterEdit(strategy)) {
                // resumeStrategy() bails out when the broker still reports an open order, and a
                // just-canceled order lingers in pending_cancel for a moment. Relying on it here
                // silently left the strategy with no entry order at all after an edit, so repost
                // the base buy directly with the edited price/quantity.
                cancelPendingLocalEntryOrders(strategy);
                strategyEngine.submitBaseBuy(strategy, false);
            } else {
                if (canceledOpenEntryOrders) {
                    workingSells.forEach(sell -> strategyEngine.replaceWorkingSell(strategy, sell));
                }
                // The edit cancelled every working order, so the next loss-buy level goes back out now with
                // the edited values rather than waiting for a poll; a held position always has one working.
                LossBuyLevelRearm.nextLevelToRest(strategy, orderRepository.findByStrategyId(strategy.id()))
                        .ifPresent(stage -> strategyEngine.replaceLossLevelBuy(strategy, stage));
                strategyEngine.resumeStrategy(strategy);
            }
        }
        if (resubmitEditedStrategy) {
            strategyEngine.submitBaseBuy(strategy, false);
        }
        realignStateAfterEdit(strategy);

        return Optional.of(strategy);
    }

    /**
     * Makes the lifecycle state describe the edited strategy rather than the one it replaced: a sell
     * state with no sell left (the edit switched the exit off) falls back to what was bought, and a
     * loss-buy level moved after it filled waits again.
     */
    private void realignStateAfterEdit(Strategy strategy) {
        if (strategy.status() != StrategyStatus.ACTIVE) {
            return;
        }
        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        boolean sellWorking = orders.stream()
                .anyMatch(order -> order.side() == StrategyOrderSide.SELL && order.isPending());
        if (strategy.currentState() == StrategyLifecycleState.SELL_PLACED && !sellWorking
                && StrategyStageSupport.isStageFilled(orders, StrategyStage.BASE_BUY)
                && orders.stream().noneMatch(order -> order.side() == StrategyOrderSide.SELL
                && order.status() == StrategyOrderStatus.FILLED)) {
            stateMachine.transition(strategy, latestFilledBuyState(orders), StrategyEventType.STRATEGY_UPDATED,
                    "Sell order removed by the edit; back to monitoring the position", "{}");
        }
        LossBuyLevelRearm.stateAfterEdit(strategy, orders)
                .ifPresent(rearmed -> stateMachine.transition(strategy, rearmed, StrategyEventType.STRATEGY_UPDATED,
                        "Loss buy levels edited; waiting for the new levels", "{}"));
    }

    /** The sells working before an edit cancels them, with what they would need to be placed again. */
    private List<StrategyEngine.WorkingSell> workingSells(Strategy strategy) {
        return orderRepository.findByStrategyId(strategy.id()).stream()
                .filter(StrategyOrder::isPending)
                .filter(order -> order.side() == StrategyOrderSide.SELL)
                .map(order -> new StrategyEngine.WorkingSell(
                        order.stage(),
                        order.requestedQuantity().subtract(order.filledQuantity()),
                        order.limitPrice(),
                        order.timeInForce()))
                .toList();
    }

    /**
     * Only repost when the edit left nothing holding the position: no open broker position and no
     * filled base buy. Editing a strategy that is already filled must never trigger another buy.
     */
    private boolean shouldRepostEntryAfterEdit(Strategy strategy) {
        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        if (StrategyStageSupport.isStageFilled(orders, StrategyStage.BASE_BUY)) {
            return false;
        }
        try {
            return alpacaClient.getPosition(strategy.symbol())
                    .filter(com.neuralarc.api.AlpacaPositionData::exists)
                    .isEmpty();
        } catch (RuntimeException ex) {
            // Broker unreachable: skip the repost rather than risk duplicating an entry.
            return false;
        }
    }

    private void cancelPendingLocalEntryOrders(Strategy strategy) {
        for (StrategyOrder order : orderRepository.findByStrategyId(strategy.id())) {
            if (!order.isPending() || order.side() != StrategyOrderSide.BUY) {
                continue;
            }
            order.setStatus(StrategyOrderStatus.CANCELED);
            orderRepository.save(order);
        }
    }

    private boolean shouldResubmitClosedStrategyAfterEdit(Strategy persisted) {
        return persisted.status() == StrategyStatus.FAILED
                && (persisted.currentState() == StrategyLifecycleState.FAILED
                || isClosedBrokerStatus(persisted.latestOrderStatus()));
    }

    private boolean shouldResubmitManualCancelStrategyAfterEdit(Strategy persisted) {
        return persisted.status() == StrategyStatus.PAUSED
                && (persisted.pauseReason() == PauseReason.MANUAL_LIMIT_BUY_CANCELED
                || persisted.pauseReason() == PauseReason.USER_PAUSED);
    }

    private boolean isClosedBrokerStatus(String status) {
        String normalized = BrokerOrderStatusUtil.normalize(status);
        return "expired".equals(normalized)
                || "canceled".equals(normalized)
                || "cancelled".equals(normalized);
    }

    private void cancelPendingLocalOrders(Strategy strategy) {
        for (StrategyOrder order : orderRepository.findByStrategyId(strategy.id())) {
            if (!order.isPending()) {
                continue;
            }
            order.setStatus(StrategyOrderStatus.CANCELED);
            orderRepository.save(order);
        }
    }

    public void pause(String strategyId) {
        strategyRepository.findById(strategyId).ifPresent(strategy -> {
            cancelPendingRemoteOrders(strategy);
            rememberResumeStateBeforePause(strategy);
            strategy.setStatus(StrategyStatus.PAUSED);
            strategy.setCurrentState(StrategyLifecycleState.PAUSED);
            strategy.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);
            strategyRepository.save(strategy);
            stateMachine.transition(
                    strategy,
                    StrategyLifecycleState.PAUSED,
                    StrategyEventType.STRATEGY_PAUSED,
                    "Manual cancel detected; waiting for user to click Place Limit Buy Again",
                    "{}"
            );
            LOGGER.info(() -> "[STRATEGY][" + strategy.symbol() + "] Manual cancel applied. "
                    + "Polling not resumed because user cancellation requires manual restart");
        });
    }

    /** The cancel result's error when there was simply nothing working to cancel. */
    public static final String NO_PENDING_LIMIT_BUYS = "No pending limit buy orders found";
    /** The cancel result's error when a strategy had no stop loss armed and none working. */
    public static final String NO_STOP_LOSS_TO_CANCEL = "No stop loss to cancel";

    /** Entry buys: the base buy and manual limit buys — the orders that open or add to a position directly. */
    public static final java.util.Set<StrategyStage> ENTRY_BUY_STAGES =
            java.util.EnumSet.of(StrategyStage.BASE_BUY, StrategyStage.MANUAL_BUY);
    /** Loss-level buys: the averaging-down levels placed below a position already held. */
    public static final java.util.Set<StrategyStage> LOSS_LEVEL_BUY_STAGES =
            java.util.EnumSet.of(StrategyStage.BUY_LIMIT_1, StrategyStage.BUY_LIMIT_2);

    public LimitBuyCancelResult cancelPendingLimitBuys(String strategyId) {
        return cancelPendingLimitBuys(strategyId, null);
    }

    /**
     * Cancels the strategy's working limit buys of {@code stages} only (all stages when null), then settles
     * the strategy exactly as the all-buys cancel does: still active if it has exposure, else paused for
     * Place Limit Buy Again.
     */
    public LimitBuyCancelResult cancelPendingLimitBuys(String strategyId, java.util.Set<StrategyStage> stages) {
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return LimitBuyCancelResult.failed("Strategy not found");
        }
        Strategy strategy = maybeStrategy.get();
        if (!serviceModeMatches(strategy)) {
            return LimitBuyCancelResult.failed(serviceModeMismatchMessage(strategy));
        }
        int canceledCount = stages == null
                ? pendingLimitOrderCanceler.cancelPendingLimitBuys(strategy)
                : pendingLimitOrderCanceler.cancelPendingLimitBuys(strategy, stages);
        if (canceledCount <= 0) {
            return LimitBuyCancelResult.failed(NO_PENDING_LIMIT_BUYS);
        }

        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        if (hasOpenLocalExposure(orders)) {
            StrategyLifecycleState restoredState = stateAfterCanceledBuyWithExposure(strategy.currentState(), orders);
            strategy.setStatus(StrategyStatus.ACTIVE);
            strategy.setCurrentState(restoredState);
            strategy.setPauseReason(PauseReason.NONE);
            strategy.setLatestOrderStatus("canceled");
            strategy.clearLastError();
            strategyRepository.save(strategy);
            stateMachine.transition(
                    strategy,
                    restoredState,
                    StrategyEventType.ORDER_STATUS_UPDATED,
                    "Pending limit buy order(s) canceled; existing position remains active",
                    "{}"
            );
            return LimitBuyCancelResult.success(canceledCount);
        }

        rememberResumeStateBeforePause(strategy);
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategy.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);
        strategy.setLatestOrderStatus("canceled");
        strategy.clearLastError();
        strategyRepository.save(strategy);
        stateMachine.transition(
                strategy,
                StrategyLifecycleState.PAUSED,
                StrategyEventType.STRATEGY_PAUSED,
                "Pending limit buy order(s) canceled; waiting for user to click Place Limit Buy Again",
                "{}"
        );
        return LimitBuyCancelResult.success(canceledCount);
    }

    /**
     * Reconcile a strategy's locally stored order statuses against the broker, so an order that is
     * still "accepted"/"new"/"pending" is never shown as filled after an app restart. Broker state
     * wins. Safe to call on startup; only non-terminal orders are looked up.
     */
    public void refreshOrderStatusesFromBroker(String strategyId) {
        if (strategyId == null) {
            return;
        }
        strategyRepository.findById(strategyId).ifPresent(strategy -> {
            if (serviceModeMatches(strategy)) {
                strategyEngine.refreshOrderStatuses(strategy, null);
            }
        });
    }

    /** Stop-loss sells: the protective exit, as opposed to a target sell or a profit-hold exit. */
    public static final java.util.Set<StrategyStage> STOP_LOSS_STAGES =
            java.util.EnumSet.of(StrategyStage.STOP_LOSS);

    /**
     * Cancels a strategy's working stop-loss sell and switches its stop-loss monitoring off, so the
     * protection neither fires now nor re-arms on the next poll. The position itself is untouched.
     */
    public LimitSellCancelResult cancelStopLoss(String strategyId) {
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return LimitSellCancelResult.failed("Strategy not found");
        }
        Strategy strategy = maybeStrategy.get();
        if (!serviceModeMatches(strategy)) {
            return LimitSellCancelResult.failed(serviceModeMismatchMessage(strategy));
        }
        int canceledCount = pendingLimitOrderCanceler.cancelPendingLimitSells(strategy, STOP_LOSS_STAGES);
        boolean wasArmed = strategy.automatedStopLossEnabled();
        if (canceledCount <= 0 && !wasArmed) {
            return LimitSellCancelResult.failed(NO_STOP_LOSS_TO_CANCEL);
        }
        strategy.setAutomatedStopLossEnabled(false);
        if (strategy.currentState() == StrategyLifecycleState.STOP_LOSS_ACTIVE) {
            strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        }
        strategy.clearLastError();
        strategy.setLastEvent("Stop loss canceled by portfolio action");
        strategyRepository.save(strategy);
        stateMachine.transition(
                strategy,
                strategy.currentState(),
                StrategyEventType.STRATEGY_UPDATED,
                canceledCount > 0
                        ? "Stop loss canceled by portfolio action (" + canceledCount + " working order(s) canceled)"
                        : "Stop loss monitoring switched off by portfolio action",
                "{}"
        );
        return LimitSellCancelResult.success(canceledCount);
    }

    public LimitSellCancelResult cancelPendingLimitSells(String strategyId) {
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return LimitSellCancelResult.failed("Strategy not found");
        }
        Strategy strategy = maybeStrategy.get();
        if (!serviceModeMatches(strategy)) {
            return LimitSellCancelResult.failed(serviceModeMismatchMessage(strategy));
        }
        int canceledCount = pendingLimitOrderCanceler.cancelPendingLimitSells(strategy);
        if (canceledCount <= 0) {
            return LimitSellCancelResult.failed("No pending limit sell orders found");
        }

        if (strategy.currentState() == StrategyLifecycleState.SELL_PLACED
                || strategy.currentState() == StrategyLifecycleState.SELL_PARTIALLY_FILLED) {
            strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        }
        strategy.setLatestOrderStatus("canceled");
        strategy.clearLastError();
        strategyRepository.save(strategy);
        stateMachine.transition(
                strategy,
                strategy.currentState(),
                StrategyEventType.ORDER_STATUS_UPDATED,
                "Pending limit sell order(s) canceled by portfolio action",
                "{}"
        );
        return LimitSellCancelResult.success(canceledCount);
    }

    public void resume(String strategyId) {
        strategyRepository.findById(strategyId).ifPresent(strategy -> {
            boolean manualCancelResume = strategy.pauseReason() == PauseReason.MANUAL_LIMIT_BUY_CANCELED;
            strategy.setStatus(StrategyStatus.ACTIVE);
            restoreResumeStateAfterPause(strategy);
            boolean marketClosed = shouldSuppressPollingForMarketClose(strategy);
            strategy.setPauseReason(marketClosed ? PauseReason.MANUAL_MARKET_CLOSED_OVERRIDE : PauseReason.NONE);
            strategy.clearLastError();
            strategyRepository.save(strategy);
            stateMachine.transition(
                    strategy,
                    strategy.currentState(),
                    StrategyEventType.STRATEGY_RESUMED,
                    manualCancelResume
                            ? "Manual cancel cleared by user action (Place Limit Buy Again)"
                            : "Strategy resumed",
                    "{}"
            );
            if (!marketClosed) {
                if (manualCancelResume) {
                    LOGGER.info(() -> "[STRATEGY][" + strategy.symbol() + "] User requested Place Limit Buy Again. "
                            + "Clearing manual-cancel state and resuming strategy execution");
                }
                strategyEngine.resumeStrategy(strategy);
            } else if (manualCancelResume) {
                LOGGER.info(() -> "[STRATEGY][" + strategy.symbol() + "] User requested Place Limit Buy Again, "
                        + "but polling not resumed because market-closed suppression is active");
            }
        });
    }

    public void autoPauseForMarketClose(String strategyId, String reasonMessage) {
        strategyRepository.findById(strategyId).ifPresent(strategy -> {
            if (strategy.status() != StrategyStatus.ACTIVE) {
                return;
            }
            if (strategy.pauseReason() == PauseReason.MANUAL_MARKET_CLOSED_OVERRIDE) {
                return;
            }
            rememberResumeStateBeforePause(strategy);
            strategy.setStatus(StrategyStatus.PAUSED);
            strategy.setCurrentState(StrategyLifecycleState.PAUSED);
            strategy.setPauseReason(PauseReason.AUTO_MARKET_CLOSED);
            strategy.clearLastError();
            strategyRepository.save(strategy);
            stateMachine.transition(strategy, StrategyLifecycleState.PAUSED, StrategyEventType.STRATEGY_PAUSED, reasonMessage, "{}");
        });
    }

    public void autoResumeFromMarketClose(String strategyId, String reasonMessage) {
        strategyRepository.findById(strategyId).ifPresent(strategy -> {
            if (strategy.status() != StrategyStatus.PAUSED || strategy.pauseReason() != PauseReason.AUTO_MARKET_CLOSED) {
                if (strategy.pauseReason() == PauseReason.MANUAL_LIMIT_BUY_CANCELED) {
                    LOGGER.fine(() -> "[STRATEGY][" + strategy.symbol() + "] Auto-resume skipped: "
                            + "manual cancel requires Place Limit Buy Again");
                }
                return;
            }
            strategy.setStatus(StrategyStatus.ACTIVE);
            restoreResumeStateAfterPause(strategy);
            strategy.setPauseReason(PauseReason.NONE);
            strategy.clearLastError();
            strategyRepository.save(strategy);
            stateMachine.transition(strategy, strategy.currentState(), StrategyEventType.STRATEGY_RESUMED, reasonMessage, "{}");
            strategyEngine.resumeStrategy(strategy);
        });
    }

    public void stop(String strategyId) {
        strategyRepository.findById(strategyId).ifPresent(strategy -> {
            strategy.setStatus(StrategyStatus.STOPPED);
            strategy.setCurrentState(StrategyLifecycleState.STOPPED);
            strategy.setPauseReason(PauseReason.NONE);
            strategyRepository.save(strategy);
            stateMachine.transition(strategy, StrategyLifecycleState.STOPPED, StrategyEventType.STRATEGY_STOPPED, "Strategy stopped", "{}");
        });
    }

    public void delete(String strategyId) {
        Optional<Strategy> deleted = strategyRepository.findById(strategyId);
        deleted.ifPresent(this::cancelPendingRemoteOrders);
        stop(strategyId);
        strategyRepository.deleteById(strategyId);
        orderRepository.deleteByStrategyId(strategyId);
        eventRepository.deleteByStrategyId(strategyId);
        // The broker keeps reporting this symbol's position/order, so record the deletion or the
        // next remote sync would recreate the strategy the operator just removed.
        deleted.ifPresent(strategy -> suppressRemoteSync(strategy.symbol()));
    }

    public Optional<Strategy> recoverStaleRestartFailure(String strategyId) {
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return Optional.empty();
        }

        Strategy strategy = maybeStrategy.get();
        if (strategy.status() != StrategyStatus.FAILED
                || strategy.currentState() != StrategyLifecycleState.FAILED
                || !"Projected quantity exceeds maxTotalQuantity".equals(strategy.lastError())) {
            return Optional.of(strategy);
        }

        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        Optional<StrategyOrder> latestFilledExitOrder = orders.stream()
                .filter(order -> order.side() == StrategyOrderSide.SELL)
                .filter(order -> order.status() == StrategyOrderStatus.FILLED)
                .max(Comparator.comparing(order -> order.filledAt() == null ? Instant.EPOCH : order.filledAt()));
        if (latestFilledExitOrder.isEmpty()) {
            return Optional.of(strategy);
        }

        Optional<AlpacaPositionData> position = alpacaClient.getPosition(strategy.symbol());
        if (position.isPresent() && position.get().exists()) {
            return Optional.of(strategy);
        }

        cancelPendingRemoteOrders(strategy);
        for (StrategyOrder order : orders) {
            if (!order.isPending()) {
                continue;
            }
            order.setStatus(StrategyOrderStatus.CANCELED);
            orderRepository.save(order);
        }

        strategy.clearLastError();
        strategy.setPauseReason(PauseReason.NONE);
        strategy.clearProfitHoldTracking();
        if (strategy.restartAfterExitEnabled() && isProfitableExitStage(latestFilledExitOrder.get().stage())) {
            strategy.setCurrentState(StrategyLifecycleState.CREATED);
            strategy.setStatus(StrategyStatus.ACTIVE);
            strategy.setLastEvent("Recovered from stale restart failure");
        } else {
            strategy.setCurrentState(StrategyLifecycleState.COMPLETED);
            strategy.setStatus(StrategyStatus.COMPLETED);
            strategy.setLastEvent("Recovered from stale failure after completed exit");
        }
        strategyRepository.save(strategy);
        return Optional.of(strategy);
    }

    public LivePromotionPreview previewLivePromotion(String strategyId) {
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return LivePromotionPreview.missing("Strategy not found.");
        }
        Strategy strategy = maybeStrategy.get();
        List<String> issues = new java.util.ArrayList<>();
        if (strategy.mode() != StrategyMode.PAPER) {
            issues.add("Only paper strategies can be promoted to LIVE.");
        }
        if (strategy.status() == StrategyStatus.ARCHIVED) {
            issues.add("Archived strategies cannot be promoted to LIVE.");
        }
        if (!liveTradingEnabled) {
            issues.add("LIVE mode is disabled. Set trading.live.enabled=true in app.properties first.");
        }
        if (defaultStrategyMode != StrategyMode.LIVE) {
            issues.add("Switch the application connection to LIVE mode before promoting this strategy.");
        }
        List<String> validationErrors = validator.validate(strategy);
        if (!validationErrors.isEmpty()) {
            issues.add("Strategy validation must pass before live promotion.");
        }

        int pendingPaperOrders = (int) orderRepository.findByStrategyId(strategy.id()).stream()
                .filter(StrategyOrder::isPending)
                .count();

        boolean liveStrategyConflict = strategyRepository.findAll().stream()
                .filter(existing -> !existing.id().equals(strategy.id()))
                .filter(existing -> existing.mode() == StrategyMode.LIVE)
                .filter(existing -> existing.status() != StrategyStatus.ARCHIVED)
                .anyMatch(existing -> existing.symbol().equalsIgnoreCase(strategy.symbol()));
        if (liveStrategyConflict) {
            issues.add("A non-archived LIVE strategy for " + strategy.symbol() + " already exists.");
        }

        List<com.neuralarc.api.AlpacaOrderData> liveOpenOrders = alpacaClient.getOpenOrders(strategy.symbol());
        if (!liveOpenOrders.isEmpty()) {
            issues.add("The LIVE account already has " + liveOpenOrders.size() + " open order(s) for " + strategy.symbol() + ".");
        }
        Optional<com.neuralarc.api.AlpacaPositionData> livePosition = alpacaClient.getPosition(strategy.symbol());
        if (livePosition.isPresent() && livePosition.get().exists()) {
            issues.add("The LIVE account already has an open position for " + strategy.symbol() + ".");
        }

        AppSettingsService.AppSettings settings = appSettingsService.load();
        boolean marketSessionOpen = marketHoursService.isTradingSessionOpen(settings.extendedHoursTradingEnabled());
        return new LivePromotionPreview(
                strategy,
                issues.isEmpty(),
                List.copyOf(issues),
                List.copyOf(validationErrors),
                pendingPaperOrders,
                liveOpenOrders.size(),
                livePosition.filter(com.neuralarc.api.AlpacaPositionData::exists)
                        .map(com.neuralarc.api.AlpacaPositionData::quantity)
                        .orElse(BigDecimal.ZERO),
                marketSessionOpen
        );
    }

    public LivePromotionResult promotePaperStrategyToLive(String strategyId) {
        return promotePaperStrategyToLive(strategyId, null);
    }

    public LivePromotionResult promotePaperStrategyToLive(String strategyId, LivePromotionEdits edits) {
        LivePromotionPreview preview = previewLivePromotion(strategyId);
        if (!preview.exists()) {
            return LivePromotionResult.failed(preview.issues().isEmpty() ? "Strategy not found." : preview.issues().getFirst());
        }
        if (!preview.eligible()) {
            return LivePromotionResult.failed(String.join(" ", preview.issues()));
        }

        if (edits != null) {
            String validationError = validatePromotionEdits(edits, preview.strategy());
            if (validationError != null) {
                return LivePromotionResult.failed(validationError);
            }
        }

        Strategy paperStrategy = preview.strategy();

        LivePromotionEdits normalizedEdits = edits == null
                ? null
                : new LivePromotionEdits(
                        Monetary.round(edits.baseBuyPrice()),
                        edits.baseBuyQty(),
                        edits.buyLevel1Price() != null ? Monetary.round(edits.buyLevel1Price()) : null,
                        edits.buyLevel1Qty(),
                        edits.buyLevel2Price() != null ? Monetary.round(edits.buyLevel2Price()) : null,
                        edits.buyLevel2Qty(),
                        Monetary.round(edits.targetSellPrice()),
                        edits.lossBuyLevelsEnabled()
                );
        Strategy liveStrategy = liveStrategyPromotionFactory.cloneFromPaper(paperStrategy, normalizedEdits);
        StrategyCreationResult creationResult = createAndActivate(liveStrategy);
        if (!creationResult.success()) {
            return LivePromotionResult.failed(creationResult.error());
        }

        archivePaperStrategyAfterPromotion(paperStrategy, liveStrategy.id());
        return LivePromotionResult.success(
                paperStrategy.id(),
                liveStrategy.id(),
                creationResult.alpacaOrderId(),
                creationResult.clientOrderId()
        );
    }

    private String validatePromotionEdits(LivePromotionEdits edits, Strategy paperStrategy) {
        if (edits.baseBuyPrice() == null || edits.baseBuyPrice().compareTo(BigDecimal.ZERO) <= 0) {
            return "Base buy price must be greater than zero for live promotion.";
        }
        if (edits.baseBuyQty() != null && edits.baseBuyQty() <= 0) {
            return "Base buy quantity must be greater than zero for live promotion.";
        }

        boolean lossBuyLevelsEnabled = edits.lossBuyLevelsEnabled() != null
                ? edits.lossBuyLevelsEnabled()
                : paperStrategy.lossBuyLevelsEnabled();
        if (lossBuyLevelsEnabled) {
            BigDecimal level1Price = edits.buyLevel1Price() != null
                    ? edits.buyLevel1Price() : paperStrategy.buyLimit1Price();
            BigDecimal level2Price = edits.buyLevel2Price() != null
                    ? edits.buyLevel2Price() : paperStrategy.buyLimit2Price();

            if (level1Price.compareTo(BigDecimal.ZERO) <= 0) {
                return "Buy Level 1 price must be greater than zero.";
            }
            if (level1Price.compareTo(edits.baseBuyPrice()) >= 0) {
                return "Buy Level 1 price must be less than base buy price.";
            }
            if (edits.buyLevel1Qty() != null && edits.buyLevel1Qty() <= 0) {
                return "Buy Level 1 quantity must be greater than zero.";
            }
            if (level2Price.compareTo(BigDecimal.ZERO) <= 0) {
                return "Buy Level 2 price must be greater than zero.";
            }
            if (level2Price.compareTo(level1Price) >= 0) {
                return "Buy Level 2 price must be less than Buy Level 1 price.";
            }
            if (edits.buyLevel2Qty() != null && edits.buyLevel2Qty() <= 0) {
                return "Buy Level 2 quantity must be greater than zero.";
            }
        }

        if (edits.targetSellPrice() == null) {
            return "Target sell price is required for live promotion.";
        }
        if (paperStrategy.targetSellEnabled()) {
            if (edits.targetSellPrice().compareTo(BigDecimal.ZERO) <= 0) {
                return "Target sell price must be greater than zero when target sell is enabled.";
            }
            if (edits.targetSellPrice().compareTo(edits.baseBuyPrice()) < 0) {
                return "Target sell price must be greater than or equal to base buy price when target sell is enabled.";
            }
        } else if (edits.targetSellPrice().compareTo(BigDecimal.ZERO) < 0) {
            return "Target sell price cannot be negative.";
        }
        return null;
    }

    public List<Strategy> syncRemoteStrategies() {
        // Scoped to this service's mode: a paper row for a symbol must never block adopting the live
        // position of the same symbol, which left genuinely held stock untracked indefinitely.
        List<Strategy> localStrategies = strategyRepository.findAll().stream()
                .filter(strategy -> strategy != null && strategy.mode() == defaultStrategyMode)
                .filter(strategy -> strategy.symbol() != null && !strategy.symbol().isBlank())
                .toList();
        // Symbols the operator deleted. Their broker position/order usually still exists, so
        // without this they would be recreated on the very next sync.
        Set<String> suppressedSymbols = remoteSyncSuppressionRepository == null
                ? Set.of()
                : remoteSyncSuppressionRepository.suppressedSymbols(defaultStrategyMode);

        Map<String, List<com.neuralarc.api.AlpacaOrderData>> openOrdersBySymbol = alpacaClient.getOpenOrders().stream()
                .filter(order -> order.symbol() != null && !order.symbol().isBlank())
                .collect(Collectors.groupingBy(order -> order.symbol().toUpperCase(), HashMap::new, Collectors.toList()));
        Map<String, com.neuralarc.api.AlpacaPositionData> positionsBySymbol = alpacaClient.getPositions().stream()
                .filter(position -> position.symbol() != null && !position.symbol().isBlank())
                .collect(Collectors.toMap(position -> position.symbol().toUpperCase(), position -> position, (left, right) -> left, HashMap::new));

        Set<String> remoteSymbols = new HashSet<>(openOrdersBySymbol.keySet());
        remoteSymbols.addAll(positionsBySymbol.keySet());
        Set<String> localSymbols = RemoteSyncAdoption.symbolsOwnedLocally(localStrategies, positionsBySymbol);
        if (remoteSymbols.isEmpty()) {
            // The broker client turns a failed request into an empty list, so "nothing held" and
            // "could not read the account" arrive here identically. Say so rather than report a clean
            // pass: a silent zero is what hid five held symbols through several refreshes.
            LOGGER.warning("Broker adoption (" + defaultStrategyMode.name() + ") read no open orders and no"
                    + " positions. Either the account is genuinely empty or the request failed - the broker"
                    + " client cannot tell these apart, so nothing is adopted this pass.");
            return List.of();
        }

        List<Strategy> created = new java.util.ArrayList<>();
        for (String symbol : remoteSymbols) {
            if (localSymbols.contains(symbol)) {
                continue;
            }
            if (!RemoteSyncAdoption.isOrdinaryTicker(symbol)) {
                LOGGER.info("Not adopting " + symbol + ": it is not an ordinary tradable ticker (for example a"
                        + " contingent value right or option contract), so a strategy row could never trade it.");
                continue;
            }
            if (RemoteSyncAdoption.isFractionOnly(positionsBySymbol.get(symbol), openOrdersBySymbol.containsKey(symbol))) {
                LOGGER.info("Not adopting " + symbol + ": the broker holds " + positionsBySymbol.get(symbol).quantity()
                        .toPlainString() + " shares, less than one whole share. Sell the fraction at the broker.");
                continue;
            }
            if (RemoteSyncAdoption.skipSuppressed(symbol, suppressedSymbols, positionsBySymbol.get(symbol))) {
                continue;
            }
            if (suppressedSymbols.contains(symbol)) {
                LOGGER.info("Adopting suppressed symbol " + symbol
                        + ": shares are actually held at the broker, so leaving it untracked would hide a real position.");
            }
            Strategy strategy = buildRemoteStrategy(symbol, openOrdersBySymbol.getOrDefault(symbol, List.of()), positionsBySymbol.get(symbol));
            strategyRepository.save(strategy);
            for (com.neuralarc.api.AlpacaOrderData order : openOrdersBySymbol.getOrDefault(symbol, List.of())) {
                orderRepository.save(buildRemoteOrder(strategy, order));
            }
            stateMachine.transition(strategy, strategy.currentState(), StrategyEventType.STRATEGY_RESUMED,
                    "Remote Alpaca strategy synced and resumed", "{}");
            created.add(strategy);
        }
        return created;
    }

    public StrategyCreationResult buyMoreAtMarket(String strategyId, int quantity) {
        return manualBuyOrderSubmitter.submitMarket(strategyId, quantity);
    }

    public StrategyCreationResult buyMoreAtLimit(String strategyId, int quantity, BigDecimal limitPrice) {
        return buyMoreAtLimit(strategyId, quantity, limitPrice, false);
    }

    public StrategyCreationResult buyMoreAtLimit(
            String strategyId,
            int quantity,
            BigDecimal limitPrice,
            boolean repositionAfterExpiry
    ) {
        return buyMoreAtLimit(strategyId, quantity, limitPrice, repositionAfterExpiry, TimeInForce.DAY);
    }

    public StrategyCreationResult buyMoreAtLimit(
            String strategyId,
            int quantity,
            BigDecimal limitPrice,
            boolean repositionAfterExpiry,
            TimeInForce timeInForce
    ) {
        return manualBuyOrderSubmitter.submitLimit(strategyId, quantity, limitPrice, repositionAfterExpiry, timeInForce);
    }

    private static final int CANCEL_SETTLE_ATTEMPTS = 4;
    private static final long CANCEL_SETTLE_MILLIS = 700L;

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    public StrategyCreationResult closePosition(String strategyId) {
        return closePosition(strategyId, SellSubmissionType.LIMIT);
    }

    public StrategyCreationResult closePosition(String strategyId, SellSubmissionType submissionType) {
        return closePosition(strategyId, submissionType, SellExecutionSource.MANUAL_USER);
    }

    public StrategyCreationResult closePosition(
            String strategyId,
            SellSubmissionType submissionType,
            SellExecutionSource executionSource
    ) {
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return StrategyCreationResult.failed("Strategy not found");
        }
        Strategy strategy = maybeStrategy.get();
        if (!serviceModeMatches(strategy)) {
            return StrategyCreationResult.failed(serviceModeMismatchMessage(strategy));
        }
        Optional<com.neuralarc.api.AlpacaPositionData> position = alpacaClient.getPosition(strategy.symbol());
        if (position.isEmpty() || !position.get().exists()) {
            return StrategyCreationResult.failed("No open position to close");
        }
        // Extract marketPrice from position response (avoids redundant /trades/latest API call)
        BigDecimal latestPrice = position.get().marketPrice() != null && position.get().marketPrice().compareTo(BigDecimal.ZERO) > 0
                ? position.get().marketPrice()
                : alpacaClient.getLatestPrice(strategy.symbol());
        int quantity = sharedPositionCap.cap(strategy, position.get().quantity(), orderRepository.findByStrategyId(strategy.id()))
                .setScale(0, java.math.RoundingMode.DOWN).intValue();
        if (quantity <= 0) {
            return StrategyCreationResult.failed("No open quantity to close");
        }
        // Refuse before anything is cancelled: giving up the working orders and then declining to sell
        // would leave the position more exposed than it was.
        if (executionSource == SellExecutionSource.MANUAL_USER) {
            Optional<String> refusal = ManualSellLossGuard.refusal(
                    strategy.symbol(), quantity, position.get().avgEntryPrice(), latestPrice);
            if (refusal.isPresent()) {
                return StrategyCreationResult.failed(refusal.get());
            }
        }
        boolean cancelled = cancelPendingRemoteOrders(strategy);
        SellSubmissionType effectiveType = submissionType == null ? SellSubmissionType.LIMIT : submissionType;
        String clientOrderId;
        com.neuralarc.api.AlpacaOrderData submitted;
        int attempt = 0;
        do {
            // The broker frees a cancelled order's shares a moment after accepting the cancel.
            if (attempt > 0) {
                pause(CANCEL_SETTLE_MILLIS);
            }
            clientOrderId = buildClientOrderId(strategy, StrategyStage.MANUAL_EXIT, workspaceCodeResolver);
            submitted = effectiveType == SellSubmissionType.MARKET
                    ? alpacaClient.submitMarketSellOrder(strategy.symbol(), quantity, clientOrderId)
                    : alpacaClient.submitLimitSellOrder(strategy.symbol(), quantity, latestPrice, clientOrderId);
        } while (cancelled && ++attempt < CANCEL_SETTLE_ATTEMPTS && String.valueOf(submitted.rawJson())
                .toLowerCase(java.util.Locale.ROOT).contains("insufficient qty"));
        Instant submittedAt = submitted.submittedAt() == null ? Instant.now() : submitted.submittedAt();
        String enrichedRawJson = withExitMetadata(
                submitted.rawJson(), executionSource, effectiveType, position.get().avgEntryPrice());
        StrategyOrder order = new StrategyOrder(
                java.util.UUID.randomUUID().toString(),
                strategy.id(),
                StrategyStage.MANUAL_EXIT,
                submitted.orderId(),
                clientOrderId,
                strategy.symbol(),
                StrategyOrderSide.SELL,
                effectiveType == SellSubmissionType.MARKET ? StrategyOrderType.MARKET : StrategyOrderType.LIMIT,
                effectiveType == SellSubmissionType.MARKET ? BigDecimal.ZERO : latestPrice,
                BigDecimal.ZERO,
                BigDecimal.valueOf(quantity),
                submitted.filledQuantity(),
                submitted.filledAveragePrice(),
                mapOrderStatus(submitted.status()),
                submittedAt,
                Instant.now(),
                null,
                enrichedRawJson
        );
        orderRepository.save(order);
        strategy.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(submitted.status()));
        strategy.setLatestAlpacaOrderId(order.alpacaOrderId());
        strategy.setLastTriggeredRuleType("MANUAL_EXIT");
        if (order.status() == StrategyOrderStatus.REJECTED || order.status() == StrategyOrderStatus.FAILED) {
            // Nothing is working at the broker, so this must not read as a placed sell.
            String failure = BrokerRejectionMessageFormatter.failureMessage(submitted.rawJson(), StrategyStage.MANUAL_EXIT);
            strategy.setLastError(failure);
            strategyRepository.save(strategy);
            stateMachine.transition(strategy, strategy.currentState(), StrategyEventType.ORDER_STATUS_UPDATED,
                    failure, enrichedRawJson);
            return StrategyCreationResult.failed(failure);
        }
        strategyRepository.save(strategy);
        stateMachine.transition(
                strategy,
                StrategyLifecycleState.SELL_PLACED,
                StrategyEventType.ORDER_SUBMITTED,
                effectiveType == SellSubmissionType.MARKET ? "Manual market sell order submitted" : "Manual limit sell order submitted",
                enrichedRawJson
        );
        return StrategyCreationResult.success(
                strategy.id(),
                order.id(),
                order.alpacaOrderId(),
                order.clientOrderId(),
                submitted.filledQuantity(),
                submitted.filledAveragePrice()
        );
    }

    public StrategyCreationResult placeSellTriggerOrder(String strategyId) {
        return placeSellTriggerOrder(strategyId, SellExecutionSource.MANUAL_USER);
    }

    public StrategyCreationResult placeSellTriggerOrder(String strategyId, SellExecutionSource executionSource) {
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return StrategyCreationResult.failed("Strategy not found");
        }
        Strategy strategy = maybeStrategy.get();
        if (!serviceModeMatches(strategy)) {
            return StrategyCreationResult.failed(serviceModeMismatchMessage(strategy));
        }
        if (!strategy.targetSellEnabled() || strategy.targetSellPrice().compareTo(BigDecimal.ZERO) <= 0) {
            return StrategyCreationResult.failed("Sell trigger is not enabled or has an invalid target price");
        }
        Optional<com.neuralarc.api.AlpacaPositionData> position = alpacaClient.getPosition(strategy.symbol());
        if (position.isEmpty() || !position.get().exists()) {
            return StrategyCreationResult.failed("No open position to place a sell trigger");
        }
        int quantity = strategy.targetSellQuantity(
                        sharedPositionCap.cap(strategy, position.get().quantity(), orderRepository.findByStrategyId(strategy.id())))
                .setScale(0, java.math.RoundingMode.DOWN)
                .intValue();
        if (quantity <= 0) {
            return StrategyCreationResult.failed("No open quantity to place a sell trigger");
        }
        cancelPendingRemoteOrders(strategy);
        String clientOrderId = buildClientOrderId(strategy, StrategyStage.TARGET_SELL, workspaceCodeResolver);
        com.neuralarc.api.AlpacaOrderData submitted = alpacaClient.submitLimitSellOrder(
                strategy.symbol(),
                quantity,
                strategy.targetSellPrice(),
                clientOrderId,
                TimeInForce.GTC
        );
        Instant submittedAt = submitted.submittedAt() == null ? Instant.now() : submitted.submittedAt();
        // The trigger quantity comes from the broker's position, so it can exceed the shares this
        // strategy tracked; record the broker's cost so the fill is priced against what was paid.
        String enrichedRawJson = withExitMetadata(
                submitted.rawJson(), executionSource, SellSubmissionType.LIMIT, position.get().avgEntryPrice());
        StrategyOrder order = new StrategyOrder(
                java.util.UUID.randomUUID().toString(),
                strategy.id(),
                StrategyStage.TARGET_SELL,
                submitted.orderId(),
                clientOrderId,
                strategy.symbol(),
                StrategyOrderSide.SELL,
                StrategyOrderType.LIMIT,
                strategy.targetSellPrice(),
                BigDecimal.ZERO,
                BigDecimal.valueOf(quantity),
                submitted.filledQuantity(),
                submitted.filledAveragePrice(),
                mapOrderStatus(submitted.status()),
                submittedAt,
                Instant.now(),
                null,
                enrichedRawJson,
                TimeInForce.GTC
        );
        orderRepository.save(order);
        strategy.setLatestOrderStatus(BrokerOrderStatusUtil.normalize(submitted.status()));
        strategy.setLatestAlpacaOrderId(order.alpacaOrderId());
        strategy.setLastTriggeredRuleType("SELL_RULE");
        strategyRepository.save(strategy);
        stateMachine.transition(
                strategy,
                StrategyLifecycleState.SELL_PLACED,
                StrategyEventType.ORDER_SUBMITTED,
                "Sell trigger limit order submitted (GTC)",
                enrichedRawJson
        );
        return StrategyCreationResult.success(
                strategy.id(),
                order.id(),
                order.alpacaOrderId(),
                order.clientOrderId(),
                submitted.filledQuantity(),
                submitted.filledAveragePrice()
        );
    }

    private String withExitMetadata(
            String rawJson,
            SellExecutionSource executionSource,
            SellSubmissionType submissionType,
            BigDecimal brokerAverageEntry
    ) {
        try {
            JSONObject json = rawJson == null || rawJson.isBlank() ? new JSONObject() : new JSONObject(rawJson);
            json.put(EXIT_SOURCE_JSON_KEY, (executionSource == null ? SellExecutionSource.MANUAL_USER : executionSource).name());
            json.put(EXIT_SUBMISSION_TYPE_JSON_KEY, (submissionType == null ? SellSubmissionType.LIMIT : submissionType).name());
            // Only recorded when the broker actually reported a cost; the key's absence is meaningful.
            if (brokerAverageEntry != null && brokerAverageEntry.compareTo(BigDecimal.ZERO) > 0) {
                json.put(BROKER_AVERAGE_ENTRY_JSON_KEY, brokerAverageEntry.toPlainString());
            }
            return json.toString();
        } catch (Exception ignored) {
            return rawJson == null ? "" : rawJson;
        }
    }

    public enum SellExecutionSource {
        MANUAL_USER,
        PORTFOLIO_ACTION,
        PORTFOLIO_CAPTURE
    }

    /**
     * Builds a structured Alpaca {@code client_order_id} that embeds the strategy's mode, workspace
     * code, symbol and order stage (see {@link ClientOrderId}). The {@code resolver} maps the
     * strategy's workspace to its short code (or "ALL" when unassigned).
     */
    public static String buildClientOrderId(Strategy strategy, StrategyStage stage, WorkspaceCodeResolver resolver) {
        String code = resolver == null
                ? ClientOrderId.UNASSIGNED_CODE
                : resolver.codeForWorkspace(strategy.workspaceId());
        return ClientOrderId.build(strategy.mode(), code, strategy.symbol(), stage.name());
    }

    /**
     * The same id, built so that sending the same logical order twice is refused by the broker rather
     * than filled twice. {@code attempt} is the number of orders this strategy already has at this
     * stage, so a deliberate re-placement gets a fresh id and an accidental repeat does not.
     */
    public static String buildIdempotentClientOrderId(Strategy strategy, StrategyStage stage,
                                                      WorkspaceCodeResolver resolver, int attempt) {
        String code = resolver == null
                ? ClientOrderId.UNASSIGNED_CODE
                : resolver.codeForWorkspace(strategy.workspaceId());
        return ClientOrderId.deterministic(strategy.mode(), code, strategy.symbol(), stage.name(),
                strategy.id(), attempt);
    }

    /** Sets the workspace-code resolver and propagates it to the order-submitting collaborators. */
    public void setWorkspaceCodeResolver(WorkspaceCodeResolver resolver) {
        this.workspaceCodeResolver = resolver == null ? WorkspaceCodeResolver.unassigned() : resolver;
        strategyEngine.setWorkspaceCodeResolver(this.workspaceCodeResolver);
        manualBuyOrderSubmitter.setWorkspaceCodeResolver(this.workspaceCodeResolver);
    }

    public static StrategyOrderStatus mapOrderStatus(String alpacaStatus) {
        String normalized = alpacaStatus == null ? "" : alpacaStatus.trim().toLowerCase();
        return switch (normalized) {
            case "new", "accepted", "pending_new", "accepted_for_bidding" -> StrategyOrderStatus.SUBMITTED;
            case "partially_filled", "partial_fill" -> StrategyOrderStatus.PARTIALLY_FILLED;
            case "filled", "fill" -> StrategyOrderStatus.FILLED;
            case "canceled", "expired" -> StrategyOrderStatus.CANCELED;
            case "rejected", "suspended" -> StrategyOrderStatus.REJECTED;
            case "pending_cancel", "pending_replace", "calculated" -> StrategyOrderStatus.PENDING;
            case "failed_transport", "api_error", "failed" -> StrategyOrderStatus.FAILED;
            default -> StrategyOrderStatus.PENDING;
        };
    }

    /** @return true when at least one open broker order was canceled. */
    /**
     * Cancels the open broker orders that belong to this one position. Matching is by this strategy's
     * own order records, never by symbol: the same symbol can be held in several workspaces, and an
     * edit to one must not cancel the others' orders.
     */
    private boolean cancelOwnRemoteOrders(Strategy strategy) {
        List<StrategyOrder> own = orderRepository.findByStrategyId(strategy.id());
        java.util.Set<String> ownBrokerIds = new java.util.HashSet<>();
        java.util.Set<String> ownClientIds = new java.util.HashSet<>();
        for (StrategyOrder order : own) {
            if (order.alpacaOrderId() != null && !order.alpacaOrderId().isBlank()) {
                ownBrokerIds.add(order.alpacaOrderId());
            }
            if (order.clientOrderId() != null && !order.clientOrderId().isBlank()) {
                ownClientIds.add(order.clientOrderId());
            }
        }
        boolean canceledAny = false;
        boolean wholeSymbol = ownsEverythingOnSymbol(strategy, own);
        for (com.neuralarc.api.AlpacaOrderData open : alpacaClient.getOpenOrders(strategy.symbol())) {
            if (!wholeSymbol && !ownBrokerIds.contains(open.orderId()) && !ownClientIds.contains(open.clientOrderId())) {
                continue;
            }
            if (!alpacaClient.cancelOrder(open.orderId())) {
                continue;
            }
            canceledAny = true;
            for (StrategyOrder local : own) {
                if (local.isPending() && (open.orderId().equals(local.alpacaOrderId())
                        || open.clientOrderId().equals(local.clientOrderId()))) {
                    local.setStatus(StrategyOrderStatus.CANCELED);
                    local.setRawResponseJson(open.rawJson());
                    orderRepository.save(local);
                }
            }
        }
        // The open-orders list can miss a live order (queued for the next session, or a list that could not be
        // read). Cancelling only what the list shows would leave such an order working at the broker while its
        // record is marked cancelled and a replacement goes out - two orders, both filling. So every order the
        // app still believes is working is cancelled by its own id as well.
        for (StrategyOrder local : own) {
            if (!local.isPending() || local.alpacaOrderId() == null || local.alpacaOrderId().isBlank()) {
                continue;
            }
            if (alpacaClient.cancelOrder(local.alpacaOrderId())) {
                canceledAny = true;
                local.setStatus(StrategyOrderStatus.CANCELED);
                orderRepository.save(local);
            }
        }
        if (canceledAny) {
            stateMachine.transition(strategy, strategy.currentState(), StrategyEventType.ORDER_STATUS_UPDATED,
                    "Open Alpaca orders canceled for this position " + strategy.symbol(), "{}");
        }
        return canceledAny;
    }

    private boolean cancelPendingRemoteOrders(Strategy strategy) {
        return cancelOwnRemoteOrders(strategy);
    }

    /**
     * A position the app has no order records for, and that shares its symbol with no other position,
     * is a broker-only holding (an import): its orders can only be found by symbol, and nobody else's
     * can be caught by that.
     */
    private boolean ownsEverythingOnSymbol(Strategy strategy, List<StrategyOrder> own) {
        if (!own.isEmpty()) {
            return false;
        }
        return strategyRepository.findAll().stream()
                .noneMatch(other -> !other.id().equals(strategy.id())
                        && other.mode() == strategy.mode()
                        && other.symbol().equalsIgnoreCase(strategy.symbol())
                        && other.status() != StrategyStatus.ARCHIVED);
    }

    private Strategy buildRemoteStrategy(
            String symbol,
            List<com.neuralarc.api.AlpacaOrderData> openOrders,
            com.neuralarc.api.AlpacaPositionData position
    ) {
        com.neuralarc.api.AlpacaOrderData latestOpenOrder = openOrders.stream()
                .max(Comparator.comparing(com.neuralarc.api.AlpacaOrderData::orderId))
                .orElse(null);
        BigDecimal baseBuyPrice = position != null && position.avgEntryPrice().compareTo(BigDecimal.ZERO) > 0
                ? position.avgEntryPrice()
                : latestOpenOrder != null && latestOpenOrder.limitPrice().compareTo(BigDecimal.ZERO) > 0
                ? latestOpenOrder.limitPrice()
                : BigDecimal.ONE;
        int baseBuyQuantity = position != null && position.quantity().compareTo(BigDecimal.ZERO) > 0
                ? position.quantity().intValue()
                : requestedQuantity(latestOpenOrder);
        if (baseBuyQuantity <= 0) {
            baseBuyQuantity = 1;
        }
        StrategyLifecycleState state = determineRemoteState(latestOpenOrder, position);
        Strategy strategy = new Strategy(
                UUID.randomUUID().toString(),
                symbol + " Remote Strategy",
                symbol,
                defaultStrategyMode,
                StrategyStatus.ACTIVE,
                state,
                baseBuyPrice,
                baseBuyQuantity,
                BigDecimal.ZERO,
                0,
                BigDecimal.ZERO,
                0,
                false,
                StopLossType.FIXED_PRICE,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                false,
                BigDecimal.ZERO,
                false,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                true,
                false,
                ProfitHoldType.PERCENT_TRAILING,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                false,
                Math.max(baseBuyQuantity, baseBuyQuantity * 2),
                baseBuyPrice.multiply(BigDecimal.valueOf(Math.max(baseBuyQuantity, 1L) * 2L)),
                30,
                Instant.now(),
                Instant.now()
        );
        strategy.setLastEvent("Synced from Alpaca remote state");
        strategy.setLatestOrderStatus(latestOpenOrder == null ? "" : BrokerOrderStatusUtil.normalize(latestOpenOrder.status()));
        strategy.setLatestAlpacaOrderId(latestOpenOrder == null ? "" : latestOpenOrder.orderId());
        return strategy;
    }

    private void rememberResumeStateBeforePause(Strategy strategy) {
        if (strategy.currentState() != null && strategy.currentState() != StrategyLifecycleState.PAUSED) {
            strategy.setResumeStateBeforePause(strategy.currentState());
        }
    }

    private boolean hasOpenLocalExposure(List<StrategyOrder> orders) {
        BigDecimal quantity = BigDecimal.ZERO;
        for (StrategyOrder order : orders) {
            if (order == null || order.filledQuantity() == null
                    || order.filledQuantity().compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            if (order.side() == StrategyOrderSide.BUY) {
                quantity = quantity.add(order.filledQuantity());
            } else if (order.side() == StrategyOrderSide.SELL) {
                quantity = quantity.subtract(order.filledQuantity());
            }
        }
        return quantity.compareTo(BigDecimal.ZERO) > 0;
    }

    private StrategyLifecycleState stateAfterCanceledBuyWithExposure(
            StrategyLifecycleState currentState,
            List<StrategyOrder> orders
    ) {
        if (currentState == StrategyLifecycleState.BUY_LIMIT_2_PLACED
                || currentState == StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED) {
            return hasFilledBuyStage(orders, StrategyStage.BUY_LIMIT_2)
                    ? StrategyLifecycleState.BUY_LIMIT_2_FILLED
                    : latestFilledBuyState(orders);
        }
        if (currentState == StrategyLifecycleState.BUY_LIMIT_1_PLACED
                || currentState == StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED) {
            return hasFilledBuyStage(orders, StrategyStage.BUY_LIMIT_1)
                    ? StrategyLifecycleState.BUY_LIMIT_1_FILLED
                    : latestFilledBuyState(orders);
        }
        if (currentState == StrategyLifecycleState.BASE_BUY_PLACED
                || currentState == StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED
                || currentState == StrategyLifecycleState.PAUSED
                || currentState == StrategyLifecycleState.FAILED
                || currentState == null) {
            return latestFilledBuyState(orders);
        }
        return currentState;
    }

    private StrategyLifecycleState latestFilledBuyState(List<StrategyOrder> orders) {
        if (hasFilledBuyStage(orders, StrategyStage.BUY_LIMIT_2)) {
            return StrategyLifecycleState.BUY_LIMIT_2_FILLED;
        }
        if (hasFilledBuyStage(orders, StrategyStage.BUY_LIMIT_1)) {
            return StrategyLifecycleState.BUY_LIMIT_1_FILLED;
        }
        return StrategyLifecycleState.BASE_BUY_FILLED;
    }

    private boolean hasFilledBuyStage(List<StrategyOrder> orders, StrategyStage stage) {
        return orders.stream()
                .filter(order -> order != null && order.stage() == stage && order.side() == StrategyOrderSide.BUY)
                .anyMatch(order -> order.filledQuantity() != null
                        && order.filledQuantity().compareTo(BigDecimal.ZERO) > 0);
    }

    private boolean isProfitableExitStage(StrategyStage stage) {
        return stage == StrategyStage.TARGET_SELL
                || stage == StrategyStage.PROFIT_EXIT
                || stage == StrategyStage.MANUAL_EXIT;
    }

    private void archivePaperStrategyAfterPromotion(Strategy paperStrategy, String promotedLiveStrategyId) {
        paperStrategy.setStatus(StrategyStatus.ARCHIVED);
        paperStrategy.setCurrentState(StrategyLifecycleState.STOPPED);
        paperStrategy.setPauseReason(PauseReason.NONE);
        paperStrategy.setResumeStateBeforePause(StrategyLifecycleState.STOPPED);
        paperStrategy.setLastEvent("Archived after promotion to LIVE strategy " + promotedLiveStrategyId);
        paperStrategy.clearLastError();
        strategyRepository.save(paperStrategy);
        stateMachine.transition(
                paperStrategy,
                StrategyLifecycleState.STOPPED,
                StrategyEventType.STRATEGY_ARCHIVED,
                "Paper strategy archived after live promotion",
                "{}"
        );
    }


    private void restoreResumeStateAfterPause(Strategy strategy) {
        if (strategy.currentState() == StrategyLifecycleState.PAUSED) {
            StrategyLifecycleState restoreState = strategy.resumeStateBeforePause();
            strategy.setCurrentState(restoreState == null || restoreState == StrategyLifecycleState.PAUSED
                    ? StrategyLifecycleState.VALIDATED
                    : restoreState);
        }
    }

    private boolean shouldSuppressPollingForMarketClose(Strategy strategy) {
        AppSettingsService.AppSettings settings = appSettingsService.load();
        if (!settings.autoPausePollingWhenMarketClosed()) {
            return false;
        }
        boolean extendedEnabled = settings.extendedHoursTradingEnabled();
        if (!extendedEnabled) {
            return !marketHoursService.isTradingSessionOpen(false);
        }
        boolean overnightEligible = strategy != null && alpacaClient.supportsOvernightSession(strategy.symbol());
        return !marketHoursService.isTradingSessionOpen(Instant.now(), true, overnightEligible);
    }

    private StrategyOrder buildRemoteOrder(Strategy strategy, com.neuralarc.api.AlpacaOrderData remoteOrder) {
        Instant submittedAt = remoteOrder.submittedAt() == null ? Instant.now() : remoteOrder.submittedAt();
        return new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                mapRemoteStage(remoteOrder),
                remoteOrder.orderId(),
                remoteOrder.clientOrderId().isBlank() ? buildClientOrderId(strategy, mapRemoteStage(remoteOrder), workspaceCodeResolver) : remoteOrder.clientOrderId(),
                strategy.symbol(),
                "sell".equalsIgnoreCase(remoteOrder.side()) ? StrategyOrderSide.SELL : StrategyOrderSide.BUY,
                StrategyOrderType.LIMIT,
                remoteOrder.limitPrice(),
                BigDecimal.ZERO,
                BigDecimal.valueOf(requestedQuantity(remoteOrder)),
                remoteOrder.filledQuantity(),
                remoteOrder.filledAveragePrice(),
                mapOrderStatus(remoteOrder.status()),
                submittedAt,
                Instant.now(),
                null,
                remoteOrder.rawJson()
        );
    }

    private StrategyStage mapRemoteStage(com.neuralarc.api.AlpacaOrderData remoteOrder) {
        if ("sell".equalsIgnoreCase(remoteOrder.side())) {
            return StrategyStage.TARGET_SELL;
        }
        return StrategyStage.BASE_BUY;
    }

    private StrategyLifecycleState determineRemoteState(com.neuralarc.api.AlpacaOrderData latestOpenOrder, com.neuralarc.api.AlpacaPositionData position) {
        if (latestOpenOrder != null && "sell".equalsIgnoreCase(latestOpenOrder.side())) {
            return StrategyLifecycleState.SELL_PLACED;
        }
        if (position != null && position.exists()) {
            return StrategyLifecycleState.BASE_BUY_FILLED;
        }
        if (latestOpenOrder != null && "buy".equalsIgnoreCase(latestOpenOrder.side())) {
            return StrategyLifecycleState.BASE_BUY_PLACED;
        }
        return StrategyLifecycleState.VALIDATED;
    }

    private int requestedQuantity(com.neuralarc.api.AlpacaOrderData order) {
        if (order == null || order.rawJson() == null || order.rawJson().isBlank()) {
            return 0;
        }
        try {
            JSONObject json = new JSONObject(order.rawJson());
            return new BigDecimal(json.optString("qty", "0")).intValue();
        } catch (Exception ex) {
            return 0;
        }
    }

    public ArchiveResult archiveStrategy(String strategyId, String reason) {
        if (strategyId == null || strategyId.isBlank()) {
            return ArchiveResult.failed("Strategy id is missing");
        }
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return ArchiveResult.failed("Strategy not found");
        }
        Strategy strategy = maybeStrategy.get();
        strategy.setStatus(StrategyStatus.ARCHIVED);
        strategy.setCurrentState(StrategyLifecycleState.STOPPED);
        strategy.setPauseReason(PauseReason.NONE);
        strategy.setResumeStateBeforePause(StrategyLifecycleState.STOPPED);
        strategy.setLastEvent((reason == null || reason.isBlank())
                ? "Archived by portfolio action"
                : reason);
        strategy.clearLastError();
        strategyRepository.save(strategy);
        stateMachine.transition(
                strategy,
                StrategyLifecycleState.STOPPED,
                StrategyEventType.STRATEGY_ARCHIVED,
                strategy.lastEvent(),
                "{}"
        );
        return ArchiveResult.success(strategy.id());
    }

    public StrategyCreationResult repositionExpiredStrategy(String strategyId) {
        return repositionExpiredStrategy(strategyId, RepositionSubmissionType.LIMIT_BUY);
    }

    public StrategyCreationResult repositionExpiredStrategy(String strategyId, RepositionSubmissionType submissionType) {
        return repositionExpiredStrategy(strategyId, submissionType, null);
    }

    public StrategyCreationResult repositionExpiredStrategy(
            String strategyId,
            RepositionSubmissionType submissionType,
            TimeInForce timeInForce
    ) {
        if (strategyId == null || strategyId.isBlank()) {
            return StrategyCreationResult.failed("Strategy id is missing");
        }
        Optional<Strategy> maybeStrategy = strategyRepository.findById(strategyId);
        if (maybeStrategy.isEmpty()) {
            return StrategyCreationResult.failed("Strategy not found");
        }
        Strategy strategy = maybeStrategy.get();
        boolean expired = isExpiredEntryOrderState(strategy);
        if (!expired) {
            return StrategyCreationResult.failed("Strategy is not in an expired state");
        }
        if (!strategyEngine.canAutoResubmitExpiredEntryOrder(strategy)) {
            return StrategyCreationResult.failed("Expired order is not eligible for automatic resubmission");
        }

        // An entry the broker still has working must not be re-posted: both would fill.
        if (strategyEngine.hasLiveBrokerOrder(orderRepository.findByStrategyId(strategy.id()))) {
            return StrategyCreationResult.failed("An earlier order for this entry is still working at the broker; not placing another");
        }
        cancelPendingLocalOrders(strategy);
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.CREATED);
        strategy.setPauseReason(PauseReason.NONE);
        strategy.setLatestOrderStatus("");
        strategy.setLatestAlpacaOrderId("");
        if (submissionType != RepositionSubmissionType.MARKET_BUY) {
            strategy.setTimeInForce(timeInForce == null ? strategy.timeInForce() : timeInForce);
        }
        strategy.clearLastError();
        strategyRepository.save(strategy);
        stateMachine.transition(
                strategy,
                StrategyLifecycleState.CREATED,
                StrategyEventType.STRATEGY_RESUMED,
                "Expired strategy reposition requested",
                "{}"
        );

        if (submissionType == RepositionSubmissionType.MARKET_BUY) {
            return manualBuyOrderSubmitter.submitMarket(strategy.id(), strategy.baseBuyQuantity());
        }

        StrategyOrder order = strategyEngine.resubmitExpiredEntryOrder(strategy);
        if (order == null || order.alpacaOrderId() == null || order.alpacaOrderId().isBlank()) {
            strategy.setStatus(StrategyStatus.FAILED);
            strategy.setCurrentState(StrategyLifecycleState.FAILED);
            String error = strategy.lastError() == null || strategy.lastError().isBlank()
                    ? "Failed to resubmit expired order"
                    : strategy.lastError();
            strategy.setLastError(error);
            strategyRepository.save(strategy);
            stateMachine.transition(strategy, StrategyLifecycleState.FAILED, StrategyEventType.STRATEGY_FAILED, error, "{}");
            return StrategyCreationResult.failed(error);
        }
        return StrategyCreationResult.success(strategy.id(), order.id(), order.alpacaOrderId(), order.clientOrderId());
    }

    private boolean isExpiredEntryOrderState(Strategy strategy) {
        return strategy != null
                && "expired".equals(BrokerOrderStatusUtil.normalize(strategy.latestOrderStatus()))
                && (strategy.status() == StrategyStatus.FAILED
                || (strategy.status() == StrategyStatus.ACTIVE && isPendingBuyOrderState(strategy)));
    }

    private boolean isPendingBuyOrderState(Strategy strategy) {
        StrategyLifecycleState state = strategy.currentState();
        boolean pendingManualBuy = state == StrategyLifecycleState.BASE_BUY_FILLED
                && StrategyStageSupport.stageForRuleType(strategy.lastTriggeredRuleType())
                .filter(stage -> stage == StrategyStage.MANUAL_BUY)
                .isPresent();
        return state == StrategyLifecycleState.BASE_BUY_PLACED
                || state == StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED
                || pendingManualBuy;
    }

    public record StrategyCreationResult(
            boolean success,
            String strategyId,
            String strategyOrderId,
            String alpacaOrderId,
            String clientOrderId,
            String error,
            BigDecimal filledQuantity,
            BigDecimal filledAveragePrice
    ) {
        public static StrategyCreationResult success(String strategyId, String strategyOrderId, String alpacaOrderId, String clientOrderId) {
            return success(strategyId, strategyOrderId, alpacaOrderId, clientOrderId, BigDecimal.ZERO, BigDecimal.ZERO);
        }

        public static StrategyCreationResult success(
                String strategyId,
                String strategyOrderId,
                String alpacaOrderId,
                String clientOrderId,
                BigDecimal filledQuantity,
                BigDecimal filledAveragePrice
        ) {
            return new StrategyCreationResult(
                    true,
                    strategyId,
                    strategyOrderId,
                    alpacaOrderId,
                    clientOrderId,
                    null,
                    filledQuantity == null ? BigDecimal.ZERO : filledQuantity,
                    filledAveragePrice == null ? BigDecimal.ZERO : filledAveragePrice
            );
        }

        public static StrategyCreationResult failed(String error) {
            return new StrategyCreationResult(false, null, null, null, null, error == null ? "Unknown error" : error, BigDecimal.ZERO, BigDecimal.ZERO);
        }
    }

    public record ArchiveResult(boolean success, String strategyId, String error) {
        public static ArchiveResult success(String strategyId) {
            return new ArchiveResult(true, strategyId, null);
        }

        public static ArchiveResult failed(String error) {
            return new ArchiveResult(false, null, error == null ? "Unknown error" : error);
        }
    }

    public record LimitBuyCancelResult(boolean success, int canceledCount, String error) {
        public static LimitBuyCancelResult success(int canceledCount) {
            return new LimitBuyCancelResult(true, canceledCount, null);
        }

        public static LimitBuyCancelResult failed(String error) {
            return new LimitBuyCancelResult(false, 0, error == null ? "Unknown error" : error);
        }
    }

    public record LimitSellCancelResult(boolean success, int canceledCount, String error) {
        public static LimitSellCancelResult success(int canceledCount) {
            return new LimitSellCancelResult(true, canceledCount, null);
        }

        public static LimitSellCancelResult failed(String error) {
            return new LimitSellCancelResult(false, 0, error == null ? "Unknown error" : error);
        }
    }

    public record LivePromotionResult(
            boolean success,
            String paperStrategyId,
            String liveStrategyId,
            String alpacaOrderId,
            String clientOrderId,
            String error
    ) {
        public static LivePromotionResult success(String paperStrategyId, String liveStrategyId, String alpacaOrderId, String clientOrderId) {
            return new LivePromotionResult(true, paperStrategyId, liveStrategyId, alpacaOrderId, clientOrderId, null);
        }

        public static LivePromotionResult failed(String error) {
            return new LivePromotionResult(false, null, null, null, null, error == null ? "Unknown error" : error);
        }
    }

    public record LivePromotionEdits(
            BigDecimal baseBuyPrice,
            Integer baseBuyQty,
            BigDecimal buyLevel1Price,
            Integer buyLevel1Qty,
            BigDecimal buyLevel2Price,
            Integer buyLevel2Qty,
            BigDecimal targetSellPrice,
            Boolean lossBuyLevelsEnabled
    ) {
        /**
         * Convenience constructor that leaves the loss-buy-levels toggle unspecified
         * ({@code null}), so promotion falls back to the paper strategy's setting.
         */
        public LivePromotionEdits(
                BigDecimal baseBuyPrice,
                Integer baseBuyQty,
                BigDecimal buyLevel1Price,
                Integer buyLevel1Qty,
                BigDecimal buyLevel2Price,
                Integer buyLevel2Qty,
                BigDecimal targetSellPrice
        ) {
            this(baseBuyPrice, baseBuyQty, buyLevel1Price, buyLevel1Qty,
                    buyLevel2Price, buyLevel2Qty, targetSellPrice, null);
        }

        /** Convenience constructor for the price-only path used in older tests. */
        public LivePromotionEdits(BigDecimal baseBuyPrice, BigDecimal targetSellPrice) {
            this(baseBuyPrice, null, null, null, null, null, targetSellPrice, null);
        }
    }

    public record LivePromotionPreview(
            Strategy strategy,
            boolean eligible,
            List<String> issues,
            List<String> validationErrors,
            int pendingPaperOrders,
            int liveOpenOrders,
            BigDecimal livePositionQuantity,
            boolean marketSessionOpen
    ) {
        public static LivePromotionPreview missing(String issue) {
            return new LivePromotionPreview(null, false, List.of(issue), List.of(), 0, 0, BigDecimal.ZERO, false);
        }

        public boolean exists() {
            return strategy != null;
        }
    }
}
