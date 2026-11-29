package com.neuralarc.ui;

import com.neuralarc.api.AlpacaOrderData;
import com.neuralarc.api.AlpacaPositionData;
import com.neuralarc.api.HttpAlpacaClient;
import com.neuralarc.model.ApplicationMode;
import com.neuralarc.model.BrokerType;
import com.neuralarc.model.PauseReason;
import com.neuralarc.model.Position;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyOrder;
import com.neuralarc.model.StrategyOrderStatus;
import com.neuralarc.model.StrategyOrderSide;
import com.neuralarc.model.StrategyStage;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.StrategyStatus;
import com.neuralarc.util.BrokerOrderStatusUtil;
import com.neuralarc.service.RemoteSyncAdoption;
import com.neuralarc.service.StrategyExecutionEventRepository;
import com.neuralarc.service.StrategyRepository;
import com.neuralarc.service.StrategyOrderRepository;
import com.neuralarc.service.StrategyService;

import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class PortfolioRefreshController {
    private static final String REFRESH_ACTION_NAME = "Refresh & Reevaluate Portfolio";
    private static final int REFRESH_WATCHDOG_TIMEOUT_MILLIS = 45_000;
    private static final int REFRESH_RETRY_DELAY_MILLIS = 3_000;
    private static final int MAX_STUCK_REFRESH_RETRIES = 2;

    interface Gateway {
        /**
         * Whether refresh should read this mode's broker account. Live always; Paper only while it is the
         * selected mode, so a Live session does no Paper broker work. Defaults to both.
         */
        default boolean modeActive(StrategyMode mode) {
            return true;
        }

        boolean isConnected();
        BrokerType brokerType();
        HttpAlpacaClient alpacaClientForMode(ApplicationMode mode);
        void onRefreshStarted();
        void onRefreshFinished();
        void syncStrategies(List<Strategy> strategies);
        /**
         * Adopts broker symbols with no local strategy, returning how many were created. Refresh is
         * the only moment an operator asks for the app and the broker to agree, so a position held
         * with no local row must be picked up here rather than waiting for the next app start.
         */
        int adoptUnknownBrokerSymbols();
        void applyPositionSnapshots(Map<String, Position> snapshots);
        void handleInvalidBrokerMissingStrategies(List<Strategy> invalidStrategies);
        void refreshStrategyTableContent();
        void refreshPanels();
        void updateStatusBar();
        void log(String message);
        void showConnectionRequired();
        void showRefreshFailed(String message);
    }

    private final StrategyRepository strategyRepository;
    private final StrategyOrderRepository orderRepository;
    private final StrategyExecutionEventRepository eventRepository;
    private final ExecutorService executor;
    private final Gateway gateway;
    private final UserActionLogSupport actionLog;
    private final AtomicBoolean refreshInFlight = new AtomicBoolean(false);
    private final AtomicInteger refreshGeneration = new AtomicInteger();

    PortfolioRefreshController(
            StrategyRepository strategyRepository,
            StrategyOrderRepository orderRepository,
            StrategyExecutionEventRepository eventRepository,
            ExecutorService executor,
            Gateway gateway
    ) {
        this.strategyRepository = strategyRepository;
        this.orderRepository = orderRepository;
        this.eventRepository = eventRepository;
        this.executor = executor;
        this.gateway = gateway;
        this.actionLog = new UserActionLogSupport(gateway::log);
    }

    void refresh(boolean manualTrigger) {
        if (!refreshInFlight.compareAndSet(false, true)) {
            if (manualTrigger) {
                actionLog.skipped(REFRESH_ACTION_NAME, "Refresh already in progress.");
            }
            return;
        }
        if (!gateway.isConnected() || gateway.brokerType() != BrokerType.ALPACA) {
            refreshInFlight.set(false);
            if (manualTrigger) {
                actionLog.failed(REFRESH_ACTION_NAME, "Connect to Alpaca before refreshing the portfolio.");
                runOnEdt(gateway::showConnectionRequired);
            }
            return;
        }
        if (manualTrigger) {
            actionLog.started(REFRESH_ACTION_NAME);
        }
        runOnEdt(gateway::onRefreshStarted);
        startRefreshAttempt(manualTrigger, 0);
    }

    private void startRefreshAttempt(boolean manualTrigger, int attempt) {
        int generation = refreshGeneration.incrementAndGet();
        if (attempt > 0) {
            gateway.log("[ACTION][" + REFRESH_ACTION_NAME + "] Retry " + attempt
                    + " of " + MAX_STUCK_REFRESH_RETRIES + " after timeout.");
        }
        startRefreshWatchdog(generation, manualTrigger, attempt);
        executor.submit(() -> refreshInBackground(manualTrigger, generation));
    }

    private void refreshInBackground(boolean manualTrigger, int generation) {
        try {
            List<Strategy> stored = strategyRepository.findAll();
            int purgedCount = purgeNeverVisibleStaleStrategies(stored);
            if (purgedCount > 0) {
                stored = strategyRepository.findAll();
            }
            // Before snapshots, so a newly adopted symbol gets its broker position in the same pass
            // rather than showing an empty row until the following refresh.
            int adoptedCount = adoptUnknownBrokerSymbols();
            if (adoptedCount > 0) {
                stored = strategyRepository.findAll();
            }
            Map<String, Position> snapshots = loadPositionSnapshots(stored);
            int reconciledCount = reconcileLeftoverLocalBrokerState(stored, snapshots);
            if (reconciledCount > 0) {
                stored = strategyRepository.findAll();
            }
            if (completeExternallyClosedStrategies(stored) > 0) {
                stored = strategyRepository.findAll();
            }
            List<Strategy> invalidStrategies = new ArrayList<>(findInvalidBrokerMissingStrategies(stored));
            appendOverClaimedDuplicates(invalidStrategies, stored, snapshots);
            List<Strategy> refreshedStored = stored;
            runOnEdt(() -> applySuccessfulRefresh(generation, refreshedStored, snapshots, invalidStrategies));
        } catch (Exception ex) {
            runOnEdt(() -> applyFailedRefresh(generation, manualTrigger, ex));
        }
    }

    /** Picks up positions held at the broker that no local strategy owns. Never throws into refresh. */
    private int adoptUnknownBrokerSymbols() {
        if (gateway.brokerType() != BrokerType.ALPACA) {
            return 0;
        }
        try {
            int adopted = gateway.adoptUnknownBrokerSymbols();
            if (adopted > 0) {
                gateway.log("[Portfolio Refresh] Adopted " + adopted
                        + " broker position(s) that had no local strategy.");
            }
            return adopted;
        } catch (Exception ex) {
            // Adoption is a repair step; a failure here must not abandon the rest of the refresh.
            gateway.log("[Portfolio Refresh] Could not adopt unknown broker symbols: " + ex.getMessage());
            return 0;
        }
    }

    private int purgeNeverVisibleStaleStrategies(List<Strategy> stored) {
        if (stored == null || stored.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        List<String> untradableSymbols = new ArrayList<>();
        for (Strategy strategy : stored) {
            if (strategy == null || strategy.id() == null || strategy.id().isBlank()) {
                continue;
            }
            List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
            boolean untradable = isUntradableEmptyRow(strategy, orders);
            if (!untradable && !isNeverVisibleStaleStrategy(strategy, orders)) {
                continue;
            }
            orderRepository.deleteByStrategyId(strategy.id());
            eventRepository.deleteByStrategyId(strategy.id());
            strategyRepository.deleteById(strategy.id());
            deleted++;
            if (untradable) {
                untradableSymbols.add(strategy.symbol());
            }
        }
        int ordinary = deleted - untradableSymbols.size();
        if (ordinary > 0) {
            gateway.log("[Portfolio Refresh] Deleted " + ordinary
                    + " stale strategy record(s) that are never shown in current or history grids.");
        }
        if (!untradableSymbols.isEmpty()) {
            gateway.log("[Portfolio Refresh] Removed " + untradableSymbols.size()
                    + " row(s) for symbols that are not tradable tickers (" + String.join(", ", untradableSymbols)
                    + "). The broker position, if any, is untouched and still appears in reconciliation.");
        }
        return deleted;
    }

    /**
     * A row for a corporate-action or derivative identifier (a CVR such as 825CVR012) that never
     * traded: adopted from a broker position before such symbols were filtered out, and with nothing
     * of its own to lose. Orders that were only ever rejected do not count as history; a row with a
     * working or filled order is left for the operator.
     */
    private boolean isUntradableEmptyRow(Strategy strategy, List<StrategyOrder> orders) {
        return !RemoteSyncAdoption.isOrdinaryTicker(strategy.symbol())
                && strategy.symbol() != null && !strategy.symbol().isBlank()
                && !hasPendingOrders(orders)
                && !hasFillActivity(orders);
    }

    /** Any fill, partial or full: the row then really traded and is left for the operator. */
    private boolean hasFillActivity(List<StrategyOrder> orders) {
        return orders != null && orders.stream().anyMatch(order ->
                order.status() == StrategyOrderStatus.FILLED
                        || (order.filledQuantity() != null && order.filledQuantity().signum() > 0));
    }

    private boolean isNeverVisibleStaleStrategy(Strategy strategy, List<StrategyOrder> orders) {
        StrategyStatus status = strategy.status();
        if (status == null) {
            return false;
        }
        if (status == StrategyStatus.ARCHIVED || status == StrategyStatus.STOPPED) {
            return !hasFilledOrders(orders);
        }
        if (status == StrategyStatus.COMPLETED) {
            return strategy.restartAfterExitEnabled() && !hasFilledOrders(orders);
        }
        if (status != StrategyStatus.FAILED) {
            return false;
        }
        if (isFailedVisibleInCurrentGrid(strategy)) {
            return false;
        }
        if (hasPendingOrders(orders)) {
            return false;
        }
        return !hasFilledOrders(orders);
    }

    private boolean isFailedVisibleInCurrentGrid(Strategy strategy) {
        String normalized = BrokerOrderStatusUtil.normalize(strategy.latestOrderStatus());
        return "invalid".equals(normalized) || "expired".equals(normalized);
    }

    private boolean hasPendingOrders(List<StrategyOrder> orders) {
        return orders != null && orders.stream().anyMatch(StrategyOrder::isPending);
    }

    private boolean hasFilledOrders(List<StrategyOrder> orders) {
        return orders != null && orders.stream().anyMatch(order -> order.status() == StrategyOrderStatus.FILLED);
    }

    private void applySuccessfulRefresh(
            int generation,
            List<Strategy> stored,
            Map<String, Position> snapshots,
            List<Strategy> invalidStrategies
    ) {
        if (generation != refreshGeneration.get()) {
            return;
        }
        try {
            gateway.syncStrategies(stored);
            gateway.applyPositionSnapshots(snapshots);
            gateway.handleInvalidBrokerMissingStrategies(invalidStrategies);
            gateway.refreshStrategyTableContent();
            gateway.refreshPanels();
            gateway.updateStatusBar();
            actionLog.completed(REFRESH_ACTION_NAME, refreshSuccessMessage(stored, snapshots));
        } finally {
            finishRefresh();
        }
    }

    private String refreshSuccessMessage(List<Strategy> stored, Map<String, Position> snapshots) {
        long eligibleStoredCount = stored == null ? 0L : stored.stream().filter(this::includeInRefresh).count();
        return "Refreshed " + snapshots.size()
                + " position snapshot(s) for " + eligibleStoredCount
                + " current/recoverable strategy row(s) across all workspaces and modes. "
                + "The visible All Stocks grid may show fewer current rows because it is filtered by selected mode, "
                + "workspace scope, and current/history visibility.";
    }

    private void applyFailedRefresh(int generation, boolean manualTrigger, Exception ex) {
        if (generation != refreshGeneration.get()) {
            return;
        }
        try {
            actionLog.failed(REFRESH_ACTION_NAME, ex.getMessage());
            if (manualTrigger) {
                gateway.showRefreshFailed(ex.getMessage());
            }
        } finally {
            finishRefresh();
        }
    }

    private void finishRefresh() {
        refreshInFlight.set(false);
        gateway.onRefreshFinished();
    }

    private void startRefreshWatchdog(int generation, boolean manualTrigger, int attempt) {
        Timer timer = new Timer(REFRESH_WATCHDOG_TIMEOUT_MILLIS, ignored -> {
            if (generation != refreshGeneration.get()) {
                return;
            }
            if (!refreshInFlight.get()) {
                return;
            }
            if (attempt < MAX_STUCK_REFRESH_RETRIES) {
                scheduleRefreshRetry(generation, manualTrigger, attempt + 1);
                return;
            }
            if (!refreshInFlight.compareAndSet(true, false)) {
                return;
            }
            refreshGeneration.compareAndSet(generation, generation + 1);
            actionLog.failed(REFRESH_ACTION_NAME, "Refresh timed out after "
                    + (MAX_STUCK_REFRESH_RETRIES + 1)
                    + " attempt(s) while waiting for Alpaca portfolio data.");
            gateway.onRefreshFinished();
            if (manualTrigger) {
                gateway.showRefreshFailed("Refresh timed out while waiting for Alpaca portfolio data. "
                        + "The app retried automatically and has re-enabled the button.");
            }
        });
        timer.setRepeats(false);
        timer.start();
    }

    private void scheduleRefreshRetry(int generation, boolean manualTrigger, int nextAttempt) {
        if (!refreshInFlight.get()) {
            return;
        }
        actionLog.failed(REFRESH_ACTION_NAME, "Refresh attempt " + nextAttempt
                + " of " + (MAX_STUCK_REFRESH_RETRIES + 1)
                + " timed out while waiting for Alpaca portfolio data. Retrying automatically.");
        Timer retryTimer = new Timer(REFRESH_RETRY_DELAY_MILLIS, ignored -> {
            if (generation != refreshGeneration.get() || !refreshInFlight.get()) {
                return;
            }
            startRefreshAttempt(manualTrigger, nextAttempt);
        });
        retryTimer.setRepeats(false);
        retryTimer.start();
    }

    private Map<String, Position> loadPositionSnapshots(List<Strategy> stored) {
        if (stored == null || stored.isEmpty() || gateway.brokerType() != BrokerType.ALPACA) {
            return Map.of();
        }
        return BrokerSnapshotLoader.loadPositionSnapshots(
                stored,
                gateway::alpacaClientForMode,
                this::includeInRefresh,
                null,
                this::localShareClaim
        );
    }

    /** Shares this strategy's own filled orders account for; the allocator splits a shared position by it. */
    private int localShareClaim(Strategy strategy) {
        if (strategy == null || strategy.id() == null || strategy.id().isBlank()) {
            return 0;
        }
        return StrategyOrderFillSupport.netFilledShares(orderRepository.findByStrategyId(strategy.id()));
    }

    private boolean includeInRefresh(Strategy strategy) {
        if (strategy == null || !gateway.modeActive(strategy.mode())) {
            return false;
        }
        if (strategy.status() == StrategyStatus.ACTIVE
                || strategy.status() == StrategyStatus.PAUSED
                || strategy.status() == StrategyStatus.FAILED) {
            return true;
        }
        return strategy.status() == StrategyStatus.CREATED
                && StrategyRecommendationMarkers.isScannerRecommendationRow(strategy);
    }

    private List<Strategy> findInvalidBrokerMissingStrategies(List<Strategy> stored) {
        if (stored == null || stored.isEmpty() || gateway.brokerType() != BrokerType.ALPACA) {
            return List.of();
        }
        List<Strategy> invalid = new ArrayList<>();
        if (gateway.modeActive(StrategyMode.PAPER)) {
            invalid.addAll(findInvalidBrokerMissingStrategiesForMode(stored, StrategyMode.PAPER, ApplicationMode.PAPER));
        }
        if (gateway.modeActive(StrategyMode.LIVE)) {
            invalid.addAll(findInvalidBrokerMissingStrategiesForMode(stored, StrategyMode.LIVE, ApplicationMode.LIVE));
        }
        return invalid;
    }

    /**
     * Adds rows that claim a broker position another row already owns. The broker nets a symbol into
     * one position, so two local rows on one position used to show the same shares twice; whatever
     * the allocation could not cover is stale and is offered to the operator as invalid.
     */
    private void appendOverClaimedDuplicates(
            List<Strategy> invalid,
            List<Strategy> stored,
            Map<String, Position> snapshots
    ) {
        if (stored == null || stored.isEmpty() || snapshots == null || snapshots.isEmpty()) {
            return;
        }
        Set<String> alreadyInvalid = invalid.stream().map(Strategy::id).collect(Collectors.toSet());
        Map<String, List<Strategy>> byModeAndSymbol = new LinkedHashMap<>();
        for (Strategy strategy : stored) {
            if (!includeInRefresh(strategy) || !snapshots.containsKey(strategy.id())) {
                continue;
            }
            String key = strategy.mode() + ":" + strategy.symbol().toUpperCase(Locale.ROOT);
            byModeAndSymbol.computeIfAbsent(key, ignored -> new ArrayList<>()).add(strategy);
        }
        List<Strategy> flagged = new ArrayList<>();
        for (Map.Entry<String, List<Strategy>> entry : byModeAndSymbol.entrySet()) {
            List<Strategy> group = entry.getValue();
            if (group.size() < 2) {
                continue;
            }
            Map<String, Strategy> byId = new LinkedHashMap<>();
            List<DuplicatePositionReconciler.Row> rows = new ArrayList<>();
            for (Strategy strategy : group) {
                byId.put(strategy.id(), strategy);
                rows.add(new DuplicatePositionReconciler.Row(
                        strategy.id(),
                        strategy.currentState(),
                        localShareClaim(strategy),
                        snapshots.get(strategy.id()).getTotalShares(),
                        hasPendingOrders(orderRepository.findByStrategyId(strategy.id()))
                ));
            }
            for (String strategyId : DuplicatePositionReconciler.overClaimedStrategyIds(rows)) {
                Strategy strategy = byId.get(strategyId);
                if (strategy != null && alreadyInvalid.add(strategyId)) {
                    flagged.add(strategy);
                }
            }
        }
        if (flagged.isEmpty()) {
            return;
        }
        gateway.log("[Portfolio Refresh] Reconciled " + flagged.size()
                + " duplicate row(s) whose symbol has a single broker position already accounted for by another row: "
                + flagged.stream().map(Strategy::symbol).distinct().collect(Collectors.joining(", ")) + ".");
        invalid.addAll(flagged);
    }

    /**
     * Completes rows that still hold shares on paper but whose symbol the broker no longer holds —
     * the shares were sold outside the strategy, so no exit fill was ever recorded. Never throws into
     * refresh: a broker hiccup must leave the rows as they are.
     */
    private int completeExternallyClosedStrategies(List<Strategy> stored) {
        if (stored == null || stored.isEmpty() || gateway.brokerType() != BrokerType.ALPACA) {
            return 0;
        }
        int closed = 0;
        for (StrategyMode mode : StrategyMode.values()) {
            if (!gateway.modeActive(mode)) {
                continue;
            }
            try {
                closed += completeExternallyClosedForMode(stored, mode);
            } catch (Exception ex) {
                gateway.log("[Portfolio Refresh] Could not check " + mode + " rows against the broker: " + ex.getMessage());
            }
        }
        return closed;
    }

    private int completeExternallyClosedForMode(List<Strategy> stored, StrategyMode mode) {
        List<Strategy> candidates = stored.stream()
                .filter(strategy -> strategy != null && strategy.mode() == mode
                        && strategy.status() == StrategyStatus.ACTIVE
                        && strategy.currentState() != null)
                .filter(strategy -> ExternallyClosedPositionReconciler.needsBrokerCheck(
                        strategy, orderRepository.findByStrategyId(strategy.id()), Instant.now()))
                .toList();
        if (candidates.isEmpty()) {
            return 0;
        }
        HttpAlpacaClient client = gateway.alpacaClientForMode(mode == StrategyMode.LIVE ? ApplicationMode.LIVE : ApplicationMode.PAPER);
        if (client == null) {
            return 0;
        }
        Set<String> held = new java.util.HashSet<>();
        for (AlpacaPositionData position : client.getPositions()) {
            if (position != null && position.hasExposure() && position.symbol() != null) {
                held.add(position.symbol().toUpperCase(Locale.ROOT));
            }
        }
        // The client reports a failed call as an empty list, so an empty answer proves nothing until
        // another call to the same account succeeds.
        if (held.isEmpty() && client.getAccountEquity().isEmpty()) {
            return 0;
        }
        Set<String> openOrderSymbols = new java.util.HashSet<>();
        for (AlpacaOrderData order : client.getOpenOrders()) {
            if (order != null && order.symbol() != null) {
                openOrderSymbols.add(order.symbol().toUpperCase(Locale.ROOT));
            }
        }
        List<String> closedSymbols = new ArrayList<>();
        for (Strategy strategy : candidates) {
            if (ExternallyClosedPositionReconciler.reconcile(
                    strategy, orderRepository.findByStrategyId(strategy.id()), held, openOrderSymbols, Instant.now())) {
                strategyRepository.save(strategy);
                closedSymbols.add(strategy.symbol());
            }
        }
        if (!closedSymbols.isEmpty()) {
            gateway.log("[Portfolio Refresh] Completed " + closedSymbols.size()
                    + " row(s) whose shares the broker no longer holds: " + String.join(", ", closedSymbols));
        }
        return closedSymbols.size();
    }

    private int reconcileLeftoverLocalBrokerState(List<Strategy> stored, Map<String, Position> snapshots) {
        if (stored == null || stored.isEmpty() || gateway.brokerType() != BrokerType.ALPACA) {
            return 0;
        }
        int count = 0;
        if (gateway.modeActive(StrategyMode.PAPER)) {
            count += reconcileLeftoverLocalBrokerStateForMode(stored, snapshots, StrategyMode.PAPER, ApplicationMode.PAPER);
        }
        if (gateway.modeActive(StrategyMode.LIVE)) {
            count += reconcileLeftoverLocalBrokerStateForMode(stored, snapshots, StrategyMode.LIVE, ApplicationMode.LIVE);
        }
        return count;
    }

    private int reconcileLeftoverLocalBrokerStateForMode(
            List<Strategy> stored,
            Map<String, Position> snapshots,
            StrategyMode strategyMode,
            ApplicationMode applicationMode
    ) {
        List<Strategy> candidates = stored.stream()
                .filter(strategy -> strategy.mode() == strategyMode)
                .filter(this::isWaitingLocalOrderCandidate)
                .toList();
        if (candidates.isEmpty()) {
            return 0;
        }
        HttpAlpacaClient client = gateway.alpacaClientForMode(applicationMode);
        if (client == null) {
            return 0;
        }
        Map<String, AlpacaOrderData> openOrdersById = new LinkedHashMap<>();
        for (AlpacaOrderData order : client.getOpenOrders()) {
            if (order.orderId() != null && !order.orderId().isBlank()) {
                openOrdersById.put(order.orderId(), order);
            }
        }

        int reconciled = 0;
        for (Strategy strategy : candidates) {
            Optional<StrategyOrder> maybeOrder = latestTrackedOrder(strategy);
            if (maybeOrder.isEmpty()) {
                continue;
            }
            StrategyOrder order = maybeOrder.get();
            String orderId = order.alpacaOrderId();
            if (orderId == null || orderId.isBlank()) {
                continue;
            }
            AlpacaOrderData openOrder = openOrdersById.get(orderId);
            if (openOrder != null) {
                applyBrokerOrderStatus(strategy, order, openOrder);
                reconciled++;
                continue;
            }
            Optional<AlpacaOrderData> brokerOrder = client.getOrder(orderId);
            if (brokerOrder.isPresent()) {
                applyBrokerOrderStatus(strategy, order, brokerOrder.get());
                reconciled++;
                continue;
            }
            Position snapshot = snapshots.get(strategy.id());
            if (snapshot != null && snapshot.getTotalShares() > 0 && order.side() == StrategyOrderSide.BUY) {
                markLocalBuyFilledFromBrokerPosition(strategy, order);
                reconciled++;
            }
        }
        if (reconciled > 0) {
            gateway.log("[Portfolio Refresh] Reconciled " + reconciled
                    + " leftover local order status record(s) from Alpaca.");
        }
        return reconciled;
    }

    private Optional<StrategyOrder> latestTrackedOrder(Strategy strategy) {
        List<StrategyOrder> orders = orderRepository.findByStrategyId(strategy.id());
        String latestAlpacaOrderId = strategy.latestAlpacaOrderId();
        if (latestAlpacaOrderId != null && !latestAlpacaOrderId.isBlank()) {
            Optional<StrategyOrder> byLatestId = orders.stream()
                    .filter(order -> latestAlpacaOrderId.equals(order.alpacaOrderId()))
                    .findFirst();
            if (byLatestId.isPresent()) {
                return byLatestId;
            }
        }
        return orders.stream()
                .filter(order -> order.alpacaOrderId() != null && !order.alpacaOrderId().isBlank())
                .filter(order -> order.isPending() || isPendingOrCanceledLocalState(strategy.currentState()))
                .max(Comparator.comparing(StrategyOrder::updatedAt));
    }

    private void applyBrokerOrderStatus(Strategy strategy, StrategyOrder order, AlpacaOrderData brokerOrder) {
        String normalized = BrokerOrderStatusUtil.normalize(brokerOrder.status());
        StrategyOrderStatus mapped = StrategyService.mapOrderStatus(normalized);
        order.setStatus(mapped);
        order.setFilledQuantity(brokerOrder.filledQuantity());
        order.setFilledAveragePrice(brokerOrder.filledAveragePrice());
        order.setRawResponseJson(brokerOrder.rawJson());
        if (mapped == StrategyOrderStatus.FILLED && order.filledAt() == null) {
            order.setFilledAt(Instant.now());
        }
        orderRepository.save(order);

        strategy.setLatestOrderStatus(normalized);
        strategy.setLatestAlpacaOrderId(order.alpacaOrderId() == null ? "" : order.alpacaOrderId());
        if (mapped == StrategyOrderStatus.FILLED || mapped == StrategyOrderStatus.PARTIALLY_FILLED) {
            strategy.setCurrentState(filledLifecycleState(order.stage(), mapped, strategy.currentState()));
            strategy.clearLastError();
        } else if (isClosedBrokerStatus(normalized) && localShareClaim(strategy) <= 0) {
            // Shares still held: a closed order (e.g. a canceled exit) must not mark the row failed.
            strategy.setStatus(StrategyStatus.FAILED);
            strategy.setCurrentState(StrategyLifecycleState.FAILED);
            strategy.setLastError("Alpaca order " + BrokerOrderStatusUtil.displayLabel(normalized).toLowerCase(Locale.ROOT));
            strategy.setLastEvent("Updated during portfolio refresh from Alpaca order status: "
                    + BrokerOrderStatusUtil.displayLabel(normalized));
        }
        strategyRepository.save(strategy);
    }

    private void markLocalBuyFilledFromBrokerPosition(Strategy strategy, StrategyOrder order) {
        order.setStatus(StrategyOrderStatus.FILLED);
        if (order.filledAt() == null) {
            order.setFilledAt(Instant.now());
        }
        orderRepository.save(order);
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(filledLifecycleState(order.stage(), StrategyOrderStatus.FILLED, strategy.currentState()));
        strategy.setLatestOrderStatus("filled");
        strategy.setLatestAlpacaOrderId(order.alpacaOrderId() == null ? "" : order.alpacaOrderId());
        strategy.clearLastError();
        strategy.setLastEvent("Updated during portfolio refresh from Alpaca position snapshot.");
        strategyRepository.save(strategy);
    }

    private StrategyLifecycleState filledLifecycleState(
            StrategyStage stage,
            StrategyOrderStatus orderStatus,
            StrategyLifecycleState fallback
    ) {
        boolean partial = orderStatus == StrategyOrderStatus.PARTIALLY_FILLED;
        return switch (stage) {
            case BASE_BUY -> partial ? StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED : StrategyLifecycleState.BASE_BUY_FILLED;
            case BUY_LIMIT_1 -> partial ? StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED : StrategyLifecycleState.BUY_LIMIT_1_FILLED;
            case BUY_LIMIT_2 -> partial ? StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED : StrategyLifecycleState.BUY_LIMIT_2_FILLED;
            case TARGET_SELL, PROFIT_EXIT, STOP_LOSS, LOSS_EXIT, MANUAL_EXIT, CLOSE_POSITION ->
                    partial ? StrategyLifecycleState.SELL_PARTIALLY_FILLED : StrategyLifecycleState.COMPLETED;
            default -> fallback == null ? StrategyLifecycleState.VALIDATED : fallback;
        };
    }

    private boolean isClosedBrokerStatus(String normalizedStatus) {
        return "expired".equals(normalizedStatus)
                || "canceled".equals(normalizedStatus)
                || "cancelled".equals(normalizedStatus)
                || "rejected".equals(normalizedStatus)
                || "suspended".equals(normalizedStatus);
    }

    private boolean isWaitingLocalOrderCandidate(Strategy strategy) {
        if (strategy == null
                || strategy.status() == StrategyStatus.ARCHIVED
                || strategy.status() == StrategyStatus.STOPPED
                || strategy.status() == StrategyStatus.COMPLETED) {
            return false;
        }
        return BrokerOrderStatusUtil.isWaitingForFill(strategy.latestOrderStatus())
                || isPendingOrCanceledLocalState(strategy.currentState());
    }

    private List<Strategy> findInvalidBrokerMissingStrategiesForMode(
            List<Strategy> stored,
            StrategyMode strategyMode,
            ApplicationMode applicationMode
    ) {
        List<Strategy> candidates = stored.stream()
                .filter(strategy -> strategy.mode() == strategyMode)
                .filter(this::isInvalidCandidate)
                .toList();
        if (candidates.isEmpty()) {
            return List.of();
        }
        HttpAlpacaClient client = gateway.alpacaClientForMode(applicationMode);
        if (client == null) {
            return List.of();
        }
        Set<String> openOrderSymbols = new LinkedHashSet<>();
        for (AlpacaOrderData order : client.getOpenOrders()) {
            if (order.symbol() != null && !order.symbol().isBlank()) {
                openOrderSymbols.add(order.symbol().toUpperCase(Locale.ROOT));
            }
        }
        Map<String, AlpacaPositionData> positionsBySymbol = new LinkedHashMap<>();
        for (AlpacaPositionData position : client.getPositions()) {
            if (position.symbol() != null && !position.symbol().isBlank()) {
                positionsBySymbol.put(position.symbol().toUpperCase(Locale.ROOT), position);
            }
        }
        List<Strategy> invalid = new ArrayList<>();
        for (Strategy strategy : candidates) {
            String symbol = strategy.symbol().toUpperCase(Locale.ROOT);
            AlpacaPositionData position = positionsBySymbol.get(symbol);
            // A short counts as broker presence: without this a shorted symbol looked abandoned and
            // its row was treated as invalid.
            boolean hasPosition = position != null && position.hasExposure();
            boolean hasOpenOrder = openOrderSymbols.contains(symbol);
            if (!hasPosition && !hasOpenOrder) {
                invalid.add(strategy);
            }
        }
        return invalid;
    }

    private boolean isInvalidCandidate(Strategy strategy) {
        if (strategy == null
                || strategy.status() == StrategyStatus.ARCHIVED
                || strategy.status() == StrategyStatus.STOPPED
                || strategy.status() == StrategyStatus.COMPLETED) {
            return false;
        }
        String normalized = BrokerOrderStatusUtil.normalize(strategy.latestOrderStatus());
        if ("expired".equals(normalized)) {
            return false;
        }
        if ("invalid".equals(normalized) || "invalid_local".equals(normalized)) {
            return true;
        }
        if (strategy.status() == StrategyStatus.FAILED) {
            return true;
        }
        if ("failed_transport".equals(normalized) || "api_error".equals(normalized) || "failed".equals(normalized)) {
            return true;
        }
        if (("canceled".equals(normalized) || "cancelled".equals(normalized))
                && isPendingOrCanceledLocalState(strategy.currentState())) {
            return true;
        }
        return strategy.status() == StrategyStatus.PAUSED
                && (strategy.pauseReason() == PauseReason.MANUAL_LIMIT_BUY_CANCELED
                || strategy.pauseReason() == PauseReason.SYSTEM_ERROR)
                && isPendingOrCanceledLocalState(strategy.currentState());
    }

    private boolean isPendingOrCanceledLocalState(StrategyLifecycleState state) {
        return state == StrategyLifecycleState.BASE_BUY_PLACED
                || state == StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_1_PARTIALLY_FILLED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PLACED
                || state == StrategyLifecycleState.BUY_LIMIT_2_PARTIALLY_FILLED
                || state == StrategyLifecycleState.PAUSED
                || state == StrategyLifecycleState.FAILED;
    }

    private void runOnEdt(Runnable task) {
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            SwingUtilities.invokeLater(task);
        }
    }
}
