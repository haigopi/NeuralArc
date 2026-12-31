package com.neuralarc.ui;

import com.neuralarc.model.SellSubmissionType;
import com.neuralarc.model.ProfitControlMode;
import com.neuralarc.model.ProfitHoldType;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.TimeInForce;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.ThresholdType;
import com.neuralarc.api.AlpacaMarketDataApi;
import com.neuralarc.service.StrategyService;

import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPopupMenu;
import javax.swing.SwingWorker;
import javax.swing.border.EmptyBorder;
import java.awt.Color;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class PortfolioActionsController {
    interface Gateway {
        /** The strategy's orders, for checks the grid row alone cannot answer. */
        default List<com.neuralarc.model.StrategyOrder> ordersForStrategy(String strategyId) {
            return List.of();
        }

        /** Shows the Change Shares & Time In Force editor; empty when the operator cancels. */
        default Optional<List<SharesAndTimeInForcePlan.Change>> chooseSharesAndTimeInForce(SharesAndTimeInForcePlan plan) {
            return Optional.empty();
        }

        /** The broker's orders for a symbol since {@code after}; empty where no broker client is wired. */
        default List<com.neuralarc.api.AlpacaOrderData> brokerOrderHistory(StrategyMode mode, String symbol, java.time.Instant after) {
            return List.of();
        }

        /** The local record, from any strategy, of a broker order. */
        default Optional<com.neuralarc.model.StrategyOrder> findOrderByBrokerId(String brokerOrderId) {
            return Optional.empty();
        }

        default void saveStrategyOrder(com.neuralarc.model.StrategyOrder order) {
        }

        /** Shows the Reconcile from Broker Fills review; the ticked fixes, or empty when cancelled. */
        default Optional<List<BrokerFillReconciler.Proposal>> chooseBrokerFillFixes(List<BrokerFillReconciler.Proposal> proposals) {
            return Optional.empty();
        }

        /** Opens the read-only AI analyst; does nothing where no analyst is wired. */
        default void openAgentAnalyst() {
        }

        /** Permanently deletes an archived past position that never filled; re-checked before deleting. */
        default StrategyService.ArchiveResult deleteArchivedPosition(String strategyId) {
            return StrategyService.ArchiveResult.failed("Not supported");
        }

        /** True when polling is paused for the viewed mode and workspace, directly or through All Stocks. */
        default boolean pollingPausedForScope() {
            return false;
        }

        /** True when the pause on the viewed workspace comes from All Stocks, so it can only be lifted there. */
        default boolean pollingPausedThroughAllStocks() {
            return false;
        }

        /** Pauses or resumes polling for every position in the viewed mode and workspace. */
        default void setPollingPausedForScope(boolean paused) {
        }

        /** The viewed workspace's name, or "All Stocks", for messages. */
        default String scopeDisplayName() {
            return "this workspace";
        }

        List<ManagedStrategy> strategies();
        List<ManagedStrategy> currentStrategies();
        List<ManagedStrategy> scopedStrategies();
        StrategyService strategyService();
        StrategyService strategyServiceForMode(StrategyMode mode);
        StrategyMode selectedViewMode();
        StrategyService.ArchiveResult archiveStrategy(String strategyId, String reason);
        StrategyService.ArchiveResult deleteLocalTradeHistoryStrategy(String strategyId);
        StrategyService.ArchiveResult deleteLocalPaperStrategy(String strategyId);
        StrategyService.ArchiveResult deletePendingBaseBuyStrategy(String strategyId);
        StrategyService.ArchiveResult deleteCleanableGridStrategy(String strategyId);
        StrategyService.StrategyCreationResult sellPosition(
                Strategy strategy,
                SellSubmissionType submissionType,
                StrategyService.SellExecutionSource executionSource
        );
        StrategyService.StrategyCreationResult placeSellTriggerOrder(
                Strategy strategy,
                StrategyService.SellExecutionSource executionSource
        );
        StrategyService.StrategyCreationResult placePendingBaseBuy(Strategy strategy);
        StrategyService.StrategyCreationResult readjustLosingPendingBaseBuy(ManagedStrategy entry);
        Optional<BigDecimal> chooseSellProfitThresholdPercent(List<ManagedStrategy> targets);
        Optional<Strategy> updateStrategy(Strategy strategy);
        Optional<AverageLosingPositionsSelection> chooseAverageLosingPositions(List<ManagedStrategy> targets);

        /** Reviews the positions a profit/loss threshold would sell; empty when the operator cancels. */
        default Optional<ThresholdSellSelection> chooseThresholdSell(List<ManagedStrategy> scope) {
            return Optional.empty();
        }

        /** Net realized P&L this year for the viewed mode: the gains a loss harvest may offset. */
        default BigDecimal realizedGainsYearToDate() {
            return BigDecimal.ZERO;
        }

        /**
         * Scores how much each losing symbol is worth holding, from its price history. Slow (one market
         * data request per symbol), so implementations show progress while it runs; the operator waits.
         * Symbols missing from the result are ranked as neutral.
         */
        default java.util.Map<String, com.neuralarc.analytics.HoldConviction.Assessment> assessHoldConviction(
                List<String> symbols) {
            return java.util.Map.of();
        }

        /** Lists the positions smaller than one share and closes the ones the operator ticks. */
        default void closeFractionalPositions() {
        }

        /** Reviews the losers a harvest would sell; empty when the operator declines. */
        /** False when the operator backs out of buying a recently harvested symbol. */
        default boolean confirmRepurchase(List<String> symbols, StrategyMode mode) {
            return true;
        }

        /** Remembers a harvested symbol so buying it back within 30 days is warned about. */
        default void recordHarvestSale(Strategy strategy) {
        }

        default Optional<LossHarvestSelection> chooseLossHarvest(LossHarvestPlanner.Plan plan) {
            return Optional.empty();
        }

        /** Which buy kinds to cancel, given a count per kind; empty when the operator backs out. */
        default Optional<java.util.Set<CancelBuyOrdersSelection.Kind>> chooseCancelBuyOrders(
                java.util.Map<CancelBuyOrdersSelection.Kind, Integer> counts) {
            return Optional.empty();
        }

        /** Which clean-up kinds to run, given a count per kind; empty when the operator backs out. */
        default Optional<java.util.Set<CleanUpGridsSelection.Kind>> chooseCleanUpGrids(
                java.util.Map<CleanUpGridsSelection.Kind, Integer> counts) {
            return Optional.empty();
        }

        StrategyService.StrategyCreationResult buyMoreAtMarket(Strategy strategy, int quantity);
        StrategyService.StrategyCreationResult buyMoreAtLimit(Strategy strategy, int quantity, BigDecimal limitPrice, TimeInForce timeInForce);
        ManualPortfolioImportService.ImportResult importManualStocks(List<PortfolioStockImportDialog.ImportedStockDraft> drafts);
        AlpacaMarketDataApi marketDataApiForMode(StrategyMode mode);
        int defaultStrategyPollingSeconds();
        boolean defaultRepeatCycleAfterProfitExitEnabled();
        boolean defaultResubmitOnExpiryEnabled();
        boolean allowDuplicateSymbols();
        String selectedWorkspaceForNewStrategy();
        String selectedModeLabel();
        JMenuItem createMenuItem(String text, String iconPath, Runnable action);
        JMenuItem createMenuItem(String label, String description, String iconPath, Runnable action);
        JMenu createSubMenu(String label, String iconPath);
        int confirm(Object message, String title, int optionType, int messageType);
        void showMessage(Object message, String title, int messageType);
        void syncStrategiesFromRepository();
        void refreshStrategyTableData();
        void updateSelectedStrategy();
        void refreshPanels();
        void updateStatusBar();
        void log(String message);
        void actionStarted(String actionName);
        void actionCompleted(String actionName, String detail);
        void actionSkipped(String actionName, String reason);
        void actionCanceled(String actionName);
        void actionFailed(String actionName, String reason);

        /** A passing note that needs no click; the default falls back to the dialog where none exists. */
        default void showToast(String text, boolean warning) {
            showMessage(text, "Portfolio Actions", warning ? JOptionPane.WARNING_MESSAGE : JOptionPane.INFORMATION_MESSAGE);
        }

        /**
         * Opens the progress window for a run of {@code total} items. The default is a silent handle,
         * which is what a headless test gets and what a one-item run deserves.
         */
        default BulkProgressHandle beginBulkProgress(String title, int total) {
            return BulkProgressHandle.NONE;
        }
    }

    private static final Color MENU_BACKGROUND = new Color(46, 49, 60);
    private static final Color MENU_BORDER = new Color(70, 76, 90);

    private final PortfolioActionsSupport support = new PortfolioActionsSupport();
    private final Gateway gateway;
    /**
     * The window watching the run that is in flight, so the parallel runner can report each stock as
     * it lands without every operation having to carry a progress argument. Bulk actions are started
     * one at a time from the menu; if two ever overlapped, the later one's window would collect both
     * runs' lines, which is untidy but harmless.
     */
    private volatile BulkProgressHandle activeProgress = BulkProgressHandle.NONE;
    private volatile long batchPauseMillis = BulkPlacementRunner.DEFAULT_PAUSE_BETWEEN_BATCHES_MILLIS;

    PortfolioActionsController(Gateway gateway) {
        this.gateway = gateway;
    }

    List<PortfolioActionsMenu.Group> menuGroups() {
        return PortfolioActionsMenuBuilder.groups(this, gateway.selectedViewMode() == StrategyMode.LIVE);
    }

    /** The same menu, flattened for the command palette: every entry keeps its group and its action. */
    List<CommandMatcher.Command> commands() {
        List<CommandMatcher.Command> commands = new java.util.ArrayList<>();
        for (PortfolioActionsMenu.Group group : menuGroups()) {
            for (PortfolioActionsMenu.Entry entry : group.entries()) {
                commands.add(new CommandMatcher.Command(
                        entry.label(),
                        group.title(),
                        entry.enabled() ? entry.description() : entry.disabledTooltip(),
                        entry.enabled(),
                        entry.action()));
            }
        }
        return commands;
    }

    void showMenu(AbstractButton anchor) {
        gateway.actionStarted("Portfolio Actions");
        JPopupMenu menu = new JPopupMenu();
        menu.setBackground(MENU_BACKGROUND);
        menu.setOpaque(true);
        menu.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(MENU_BORDER, 1, true),
                new EmptyBorder(4, 4, 4, 4)
        ));
        for (PortfolioActionsMenu.Group group : menuGroups()) {
            JMenu submenu = gateway.createSubMenu(group.title(), group.iconPath());
            for (PortfolioActionsMenu.Entry entry : group.entries()) {
                JMenuItem item = gateway.createMenuItem(
                        entry.label(), entry.description(), entry.iconPath(), entry.action());
                if (!entry.enabled()) {
                    item.setEnabled(false);
                    item.setToolTipText(entry.disabledTooltip());
                }
                submenu.add(item);
            }
            menu.add(submenu);
        }
        menu.show(anchor, 0, anchor.getHeight());
        gateway.actionCompleted("Portfolio Actions", "Menu opened.");
    }

    /**
     * Cancels every armed or working stop loss. Deliberately a separate action from the sell-order
     * cancels: this one removes protection rather than an order the operator placed, so it confirms
     * with the count and spells out what the positions are left without.
     */
    void handleCancelAllStopLosses() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.CANCEL_STOP_LOSSES;
        List<ManagedStrategy> targets = support.filterTargets(strategiesFor(action), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }
        runBulkAction(action, targets, () -> cancelStopLossTargets(targets));
    }

    PortfolioActionsSupport.BatchResult cancelStopLossTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService modeAwareService = modeAwareService(entry);
            if (modeAwareService == null) {
                return missingBrokerService(entry);
            }
            StrategyService.LimitSellCancelResult result = modeAwareService.cancelStopLoss(entry.strategy.id());
            if (!result.success()) {
                return StrategyService.NO_STOP_LOSS_TO_CANCEL.equals(result.error())
                        ? TargetResult.skipped(entry.strategy.symbol() + ": no stop loss was armed")
                        : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
            }
            return TargetResult.success(entry.strategy.symbol()
                    + (result.canceledCount() > 0 ? " (" + result.canceledCount() + " order(s) canceled)" : ""));
        });
    }

    /**
     * The one entry point for withdrawing buys: counts each kind, lets the operator tick what to
     * cancel, then runs every chosen row through a single throttled run behind one progress window.
     */
    void handleCancelBuyOrders() {
        java.util.Map<CancelBuyOrdersSelection.Kind, List<ManagedStrategy>> byKind = new java.util.EnumMap<>(CancelBuyOrdersSelection.Kind.class);
        java.util.Map<CancelBuyOrdersSelection.Kind, Integer> counts = CancelBuyOrdersSelection.emptyCounts();
        for (CancelBuyOrdersSelection.Kind kind : CancelBuyOrdersSelection.Kind.values()) {
            List<ManagedStrategy> matching = support.filterTargets(strategiesFor(kind.matcher()), kind.matcher());
            byKind.put(kind, matching);
            counts.put(kind, matching.size());
        }
        String menuLabel = "Cancel Buy Orders";
        gateway.actionStarted(menuLabel);
        if (CancelBuyOrdersSelection.available(counts).isEmpty()) {
            String message = "There are no buy orders or pending buy recommendations to cancel.";
            gateway.actionSkipped(menuLabel, message);
            gateway.showMessage(message, menuLabel, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Optional<java.util.Set<CancelBuyOrdersSelection.Kind>> chosen = gateway.chooseCancelBuyOrders(counts);
        if (chosen.isEmpty()) {
            gateway.actionCanceled(menuLabel);
            return;
        }
        java.util.Set<CancelBuyOrdersSelection.Kind> kinds = CancelBuyOrdersSelection.effective(chosen.get(), counts);
        if (kinds.isEmpty()) {
            gateway.actionSkipped(menuLabel, "Nothing was selected.");
            return;
        }
        java.util.Map<String, CancelBuyOrdersSelection.Kind> kindByStrategyId = new java.util.HashMap<>();
        List<ManagedStrategy> targets = new ArrayList<>();
        for (CancelBuyOrdersSelection.Kind kind : kinds) {
            for (ManagedStrategy entry : byKind.get(kind)) {
                if (kindByStrategyId.putIfAbsent(entry.strategy.id(), kind) == null) {
                    targets.add(entry);
                }
            }
        }
        int choice = gateway.confirm("<html><body style='width:380px'><b>Cancel "
                        + targets.size() + " buy(s)?</b><br><br>"
                        + kinds.stream().map(kind -> kind.label() + ": " + counts.get(kind))
                                .collect(java.util.stream.Collectors.joining("<br>"))
                        + "<br><br>Cancelled broker buys pause their strategy; it can be restarted with"
                        + " Place Limit Buy Again.</body></html>",
                menuLabel, JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) {
            gateway.actionCanceled(menuLabel);
            return;
        }
        runBulkAction(PortfolioActionsSupport.BulkAction.CANCEL_BUY_ORDERS, targets,
                () -> cancelBuyOrderTargets(targets, kindByStrategyId));
    }

    PortfolioActionsSupport.BatchResult cancelBuyOrderTargets(
            List<ManagedStrategy> targets, java.util.Map<String, CancelBuyOrdersSelection.Kind> kindByStrategyId) {
        return runTargetsInParallel(targets, entry -> {
            CancelBuyOrdersSelection.Kind kind = kindByStrategyId.get(entry.strategy.id());
            if (kind == null) {
                return TargetResult.skipped(entry.strategy.symbol() + ": not selected");
            }
            if (!kind.touchesBroker()) {
                gateway.log("[Cancel Buy Orders] deleting pending recommendation for " + entry.strategy.symbol() + ".");
                StrategyService.ArchiveResult result = gateway.deletePendingBaseBuyStrategy(entry.strategy.id());
                return result.success()
                        ? TargetResult.success(entry.strategy.symbol())
                        : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
            }
            return cancelStagedBuy(entry, kind == CancelBuyOrdersSelection.Kind.LOSS_LEVEL
                    ? StrategyService.LOSS_LEVEL_BUY_STAGES
                    : StrategyService.ENTRY_BUY_STAGES);
        });
    }

    private TargetResult cancelStagedBuy(ManagedStrategy entry, java.util.Set<com.neuralarc.model.StrategyStage> stages) {
        StrategyService modeAwareService = modeAwareService(entry);
        if (modeAwareService == null) {
            return missingBrokerService(entry);
        }
        StrategyService.LimitBuyCancelResult result = modeAwareService.cancelPendingLimitBuys(entry.strategy.id(), stages);
        if (!result.success()) {
            return StrategyService.NO_PENDING_LIMIT_BUYS.equals(result.error())
                    ? TargetResult.skipped(entry.strategy.symbol() + ": nothing of that kind was working")
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        }
        return TargetResult.success(entry.strategy.symbol() + " (" + result.canceledCount() + ")");
    }

    void handlePlacePendingBaseBuys() {
        handlePlacePendingBaseBuys(PortfolioActionsSupport.BulkAction.PLACE_PENDING_BASE_BUYS);
    }

    void handleImportStocks() {
        PortfolioStockImportDialog.ImportSelection selection = PortfolioStockImportDialog.show(null);
        if (selection == null || selection.drafts().isEmpty()) {
            gateway.actionCanceled("Import Stocks");
            return;
        }
        gateway.actionStarted("Import Stocks");
        // Record what the paste actually resolved to. A list that silently loses entries — a copy
        // whose line breaks did not survive, say — is otherwise invisible after the dialog closes.
        gateway.log("[Import Stocks] Parsed " + selection.drafts().size() + " symbol(s): "
                + selection.drafts().stream()
                        .map(PortfolioStockImportDialog.ImportedStockDraft::symbol)
                        .collect(java.util.stream.Collectors.joining(", ")));
        new SwingWorker<ManualPortfolioImportService.ImportResult, Void>() {
            @Override
            protected ManualPortfolioImportService.ImportResult doInBackground() {
                return gateway.importManualStocks(selection.drafts());
            }

            @Override
            protected void done() {
                try {
                    ManualPortfolioImportService.ImportResult result = get();
                    refreshAfterAction();
                    gateway.actionCompleted("Import Stocks", "Imported=" + result.importedSymbols().size()
                            + ", skipped=" + result.skippedReasons().size() + ".");
                    if (!result.skippedReasons().isEmpty()) {
                        result.skippedReasons().forEach(reason -> gateway.log("[Import Stocks] Skipped " + reason));
                    }
                    gateway.showMessage(
                            result.summary(gateway.selectedModeLabel()),
                            "Import Stocks",
                            result.skippedReasons().isEmpty() ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.WARNING_MESSAGE
                    );
                } catch (Exception ex) {
                    gateway.actionFailed("Import Stocks", ex.getMessage());
                    gateway.showMessage("Failed to import stocks: " + ex.getMessage(),
                            "Import Stocks", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    void handleAverageLosingPositions() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.AVERAGE_LOSING_POSITIONS;
        // The dialog reviews every losing position in scope, including ones locked by a working sell,
        // so it receives the whole scope; only the ticked, still-eligible rows are submitted.
        List<ManagedStrategy> scope = strategiesFor(action);
        if (!AverageDownCandidates.anyLosingOpenPosition(scope)) {
            gateway.actionSkipped(action.menuLabel(), action.emptyMessage());
            gateway.showMessage(action.emptyMessage(), action.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Optional<AverageLosingPositionsSelection> selection = gateway.chooseAverageLosingPositions(scope);
        if (selection.isEmpty()) {
            gateway.actionCanceled(action.menuLabel());
            return;
        }
        List<ManagedStrategy> targets = selection.get().selectedFrom(scope, action::matches);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        gateway.log(action.logPrefix() + " preparing " + targets.size()
                + " losing position(s) for averaging.");
        if (!confirmRepurchase(action.menuLabel(), targets, null)) {
            return;
        }
        runBulkAction(action, targets, () -> averageLosingPositionTargets(targets, selection.get()));
    }

    void handlePlacePendingBaseBuys(PortfolioActionsSupport.BulkAction action) {
        List<ManagedStrategy> targets = support.filterTargets(strategiesFor(action), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        gateway.log(action.logPrefix() + " preparing " + targets.size()
                + " pending base-buy recommendation(s) for placement.");
        if (!confirmRepurchase(action.menuLabel(), targets, null)) {
            return;
        }
        runBulkAction(action, targets, () -> placePendingBaseBuyTargets(targets));
    }

    void handleReadjustLosingPendingBaseBuys() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.READJUST_AMBER_PENDING_BASE_BUYS;
        List<ManagedStrategy> targets = support.filterTargets(strategiesFor(action), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        gateway.log(action.logPrefix() + " preparing to readjust " + targets.size()
                + " losing pending base-buy recommendation(s).");
        if (!confirmRepurchase(action.menuLabel(), targets, null)) {
            return;
        }
        runBulkAction(action, targets, () -> readjustLosingPendingBaseBuyTargets(targets));
    }

    void handleCancelAllPendingLimitSells() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.CANCEL_PENDING_LIMIT_SELLS;
        List<ManagedStrategy> targets = support.filterTargets(strategiesFor(action), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        runBulkAction(action, targets, () -> cancelPendingLimitSellTargets(targets));
    }

    void handlePromoteAllToLive() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.PROMOTE_ALL_TO_LIVE;
        if (gateway.selectedViewMode() == StrategyMode.LIVE) {
            String reason = "Promote All to Live is disabled while viewing LIVE mode.";
            gateway.actionSkipped(action.menuLabel(), reason);
            gateway.showMessage(reason, action.dialogTitle(), JOptionPane.WARNING_MESSAGE);
            return;
        }
        List<ManagedStrategy> targets = support.filterTargets(strategiesFor(action), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        if (!confirmRepurchase(action.menuLabel(), targets, StrategyMode.LIVE)) {
            return;
        }
        runBulkAction(action, targets, () -> promoteAllToLiveTargets(targets));
    }

    void handlePositionAllSellTriggers() {
        PortfolioActionsSupport.Scope scope = PortfolioActionsSupport.Scope.POSITION_ALL_SELL_TRIGGERS;
        List<ManagedStrategy> targets = support.filterTargets(gateway.currentStrategies(), scope);
        if (targets.isEmpty()) {
            gateway.actionSkipped(scope.menuLabel(), scope.emptyMessage());
            gateway.showMessage(scope.emptyMessage(), scope.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        int choice = gateway.confirm(
                support.buildConfirmationMessage(scope, targets),
                scope.dialogTitle(),
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (choice != JOptionPane.YES_OPTION) {
            gateway.actionCanceled(scope.menuLabel());
            return;
        }
        runSellAction(SellReport.of(scope), targets, () -> placeSellTriggerTargets(targets));
    }

    void handlePositionAllSellProfitThresholdPercentage() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.POSITION_SELL_PROFIT_THRESHOLD_PERCENTAGE;
        List<ManagedStrategy> targets = support.filterTargets(gateway.currentStrategies(), action);
        if (targets.isEmpty()) {
            gateway.actionSkipped(action.menuLabel(), action.emptyMessage());
            gateway.showMessage(action.emptyMessage(), action.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Optional<BigDecimal> trailingPercent = gateway.chooseSellProfitThresholdPercent(targets);
        if (trailingPercent.isEmpty()) {
            gateway.actionCanceled(action.menuLabel());
            return;
        }
        int choice = gateway.confirm(
                support.buildConfirmationMessage(action, targets)
                        .replace("</body></html>",
                                "<br><br><b>Trailing pullback:</b> "
                                        + trailingPercent.get().toPlainString()
                                        + "%</body></html>"),
                action.dialogTitle(),
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (choice != JOptionPane.YES_OPTION) {
            gateway.actionCanceled(action.menuLabel());
            return;
        }
        runBulkAction(action, targets, () -> positionSellProfitThresholdTargets(targets, trailingPercent.get()));
    }

    boolean pollingPaused() {
        return gateway.pollingPausedForScope();
    }

    boolean pollingPausedThroughAllStocks() {
        return gateway.pollingPausedThroughAllStocks();
    }

    String pollingScopeName() {
        return gateway.scopeDisplayName();
    }

    /**
     * Temporarily stops polling every position in the viewed workspace. Nothing about the positions
     * changes, so it is confirmed rather than run behind a progress window: the cost of a pause is
     * unwatched positions, and the operator should read that before agreeing.
     */
    void handlePausePolling() {
        String label = "Pause Polling";
        gateway.actionStarted(label);
        String scope = gateway.scopeDisplayName();
        if (gateway.pollingPausedForScope()) {
            String reason = "Polling is already paused for " + scope + ".";
            gateway.actionSkipped(label, reason);
            gateway.showMessage(reason, label, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        long watched = gateway.scopedStrategies().stream()
                .filter(entry -> entry.strategy != null
                        && entry.strategy.status() == com.neuralarc.model.StrategyStatus.ACTIVE)
                .count();
        if (watched == 0) {
            String reason = "There are no active positions in " + scope + " to pause.";
            gateway.actionSkipped(label, reason);
            gateway.showMessage(reason, label, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        int choice = gateway.confirm(
                "<html><b>Pause polling for " + watched + " active position(s) in " + scope + "?</b><br><br>"
                        + "While paused, this workspace's positions are not checked: no price, order-status,"
                        + " stop-loss, sell-trigger or loss-buy evaluation, and no orders are placed for them.<br>"
                        + "Orders already resting at the broker stay live and can still fill.<br><br>"
                        + "Use Resume Polling to start again. Restarting the app also resumes polling.</html>",
                label,
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) {
            gateway.actionCanceled(label);
            return;
        }
        gateway.setPollingPausedForScope(true);
        gateway.log("[Portfolio Actions] Polling paused for " + scope + " (" + watched + " active position(s)).");
        gateway.updateStatusBar();
        gateway.actionCompleted(label, "Paused polling for " + scope + ".");
    }

    /** Lifts a pause made by {@link #handlePausePolling()}; the next poll cycle picks the positions up. */
    void handleResumePolling() {
        String label = "Resume Polling";
        gateway.actionStarted(label);
        String scope = gateway.scopeDisplayName();
        if (!gateway.pollingPausedForScope()) {
            String reason = "Polling is not paused for " + scope + ".";
            gateway.actionSkipped(label, reason);
            gateway.showMessage(reason, label, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (gateway.pollingPausedThroughAllStocks()) {
            String reason = "Polling for " + scope + " is paused from All Stocks. Resume it from the All Stocks tab.";
            gateway.actionSkipped(label, reason);
            gateway.showMessage(reason, label, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        gateway.setPollingPausedForScope(false);
        gateway.log("[Portfolio Actions] Polling resumed for " + scope + ".");
        gateway.updateStatusBar();
        gateway.actionCompleted(label, "Resumed polling for " + scope + ".");
    }

    void handleResumeAll() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.RESUME_ALL;
        List<ManagedStrategy> targets = support.filterTargets(strategiesFor(action), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        runBulkAction(action, targets, () -> resumeTargets(targets));
    }

    /**
     * The one grid clean-up. Counts each kind, lets the operator tick what to clear, confirms, then runs the
     * chosen rows through a single throttled run behind one progress window. Replaces five overlapping
     * actions; see {@link CleanUpGridsSelection}.
     */
    void handleCleanUpGrids() {
        String menuLabel = PortfolioActionsSupport.BulkAction.CLEAN_UP_GRIDS.menuLabel();
        gateway.actionStarted(menuLabel);
        java.util.Map<CleanUpGridsSelection.Kind, List<ManagedStrategy>> byKind =
                CleanUpGridsSelection.group(gateway.currentStrategies());
        java.util.Map<CleanUpGridsSelection.Kind, Integer> counts = CleanUpGridsSelection.counts(byKind);
        if (CleanUpGridsSelection.available(counts).isEmpty()) {
            String message = PortfolioActionsSupport.BulkAction.CLEAN_UP_GRIDS.emptyMessage();
            gateway.actionSkipped(menuLabel, message);
            gateway.showMessage(message, menuLabel, JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Optional<java.util.Set<CleanUpGridsSelection.Kind>> chosen = gateway.chooseCleanUpGrids(counts);
        if (chosen.isEmpty()) {
            gateway.actionCanceled(menuLabel);
            return;
        }
        java.util.Set<CleanUpGridsSelection.Kind> kinds = CleanUpGridsSelection.effective(chosen.get(), counts);
        if (kinds.isEmpty()) {
            gateway.actionSkipped(menuLabel, "Nothing was selected.");
            return;
        }
        List<ManagedStrategy> targets = new ArrayList<>();
        kinds.forEach(kind -> targets.addAll(byKind.get(kind)));
        boolean deletes = kinds.stream().anyMatch(CleanUpGridsSelection.Kind::deletes);
        int choice = gateway.confirm("<html><body style='width:380px'><b>Clean " + targets.size() + " row(s) off the grids?</b><br><br>"
                        + kinds.stream().map(kind -> kind.label() + ": " + counts.get(kind))
                                .collect(java.util.stream.Collectors.joining("<br>"))
                        + "<br><br>Archived rows keep their history. "
                        + (deletes ? "<b>Deleted rows cannot be recovered.</b>" : "Nothing is deleted.")
                        + "</body></html>",
                menuLabel, JOptionPane.YES_NO_OPTION, deletes ? JOptionPane.WARNING_MESSAGE : JOptionPane.QUESTION_MESSAGE);
        if (choice != JOptionPane.YES_OPTION) {
            gateway.actionCanceled(menuLabel);
            return;
        }
        gateway.log(PortfolioActionsSupport.BulkAction.CLEAN_UP_GRIDS.logPrefix() + " cleaning " + targets.size()
                + " row(s): " + kinds.stream().map(kind -> kind.name() + "=" + byKind.get(kind).size())
                .collect(java.util.stream.Collectors.joining(", ")));
        runBulkAction(PortfolioActionsSupport.BulkAction.CLEAN_UP_GRIDS, targets, () -> cleanUpTargets(kinds, byKind));
    }

    PortfolioActionsSupport.BatchResult cleanUpTargets(
            java.util.Set<CleanUpGridsSelection.Kind> kinds,
            java.util.Map<CleanUpGridsSelection.Kind, List<ManagedStrategy>> byKind
    ) {
        List<String> successes = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (CleanUpGridsSelection.Kind kind : CleanUpGridsSelection.Kind.values()) {
            if (!kinds.contains(kind)) {
                continue;
            }
            List<ManagedStrategy> rows = byKind.get(kind);
            PortfolioActionsSupport.BatchResult result = switch (kind) {
                case NEVER_PLACED -> deleteNeverPlacedTargets(rows);
                case FINISHED -> archiveClosedTargets(rows, "Archived by Clean Up Grids: finished trade holding nothing");
                case NOTHING_HELD -> deleteHoldingNothingTargets(rows);
            };
            successes.addAll(result.successes());
            failures.addAll(result.failures());
            skipped.addAll(result.skipped());
        }
        return new PortfolioActionsSupport.BatchResult(successes, failures, skipped);
    }

    /** Archived first so the row stops being polled, then removed with its orders and events. */
    private PortfolioActionsSupport.BatchResult deleteHoldingNothingTargets(List<ManagedStrategy> rows) {
        return runTargetsInParallel(rows, entry -> {
            StrategyService.ArchiveResult result = gateway.archiveStrategy(entry.strategy.id(),
                    "Deleted by Clean Up Grids: no shares held at the broker and no order working");
            if (result.success()) {
                result = gateway.deleteLocalTradeHistoryStrategy(entry.strategy.id());
            }
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    /** Pending recommendations and rows cancelled by the operator go through the grid delete; invalid records through the history delete. */
    private PortfolioActionsSupport.BatchResult deleteNeverPlacedTargets(List<ManagedStrategy> rows) {
        List<ManagedStrategy> invalid = rows.stream().filter(PortfolioActionMatchers::isInvalidLocalRecord).toList();
        List<ManagedStrategy> cleanable = rows.stream().filter(entry -> !invalid.contains(entry)).toList();
        PortfolioActionsSupport.BatchResult first = cleanable.isEmpty()
                ? new PortfolioActionsSupport.BatchResult(List.of(), List.of()) : deleteCleanableGridTargets(cleanable);
        PortfolioActionsSupport.BatchResult second = invalid.isEmpty()
                ? new PortfolioActionsSupport.BatchResult(List.of(), List.of()) : deleteLocalTradeHistoryTargets(invalid);
        List<String> successes = new ArrayList<>(first.successes());
        successes.addAll(second.successes());
        List<String> failures = new ArrayList<>(first.failures());
        failures.addAll(second.failures());
        List<String> skipped = new ArrayList<>(first.skipped());
        skipped.addAll(second.skipped());
        return new PortfolioActionsSupport.BatchResult(successes, failures, skipped);
    }

    void handleDeleteAllPaperModeEntries() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.DELETE_ALL_PAPER_MODE_ENTRIES;
        if (gateway.selectedViewMode() == StrategyMode.LIVE) {
            String reason = "Paper cleanup is disabled while viewing LIVE mode.";
            gateway.actionSkipped(action.menuLabel(), reason);
            gateway.showMessage(reason, action.dialogTitle(), JOptionPane.WARNING_MESSAGE);
            return;
        }
        List<ManagedStrategy> targets = support.filterTargets(gateway.scopedStrategies(), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        runBulkAction(action, targets, () -> deleteAllPaperModeTargets(targets));
    }

    void handleRepositionExpired() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.REPOSITION_EXPIRED;
        List<ManagedStrategy> targets = support.filterTargets(strategiesFor(action), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        runBulkAction(action, targets, () -> repositionExpiredTargets(targets));
    }

    PortfolioActionsSupport.BatchResult repositionExpiredTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, this::repositionExpiredTarget);
    }

    /** {@code mode} is where the buys will land, or null when each strategy buys in its own mode. */
    private boolean confirmRepurchase(String label, List<ManagedStrategy> targets, StrategyMode mode) {
        List<String> symbols = targets.stream()
                .filter(entry -> mode != null || entry.strategy.mode() == StrategyMode.LIVE)
                .map(entry -> entry.strategy.symbol())
                .toList();
        if (symbols.isEmpty() || gateway.confirmRepurchase(symbols, StrategyMode.LIVE)) {
            return true;
        }
        gateway.actionCanceled(label);
        return false;
    }

    private PortfolioActionsSupport.BatchResult harvestTargets(
            List<ManagedStrategy> targets, SellSubmissionType submissionType) {
        return sellTargets(targets, submissionType, gateway::recordHarvestSale);
    }

    PortfolioActionsSupport.BatchResult sellTargets(List<ManagedStrategy> targets, SellSubmissionType submissionType) {
        return sellTargets(targets, submissionType, strategy -> { });
    }

    private PortfolioActionsSupport.BatchResult sellTargets(
            List<ManagedStrategy> targets,
            SellSubmissionType submissionType,
            java.util.function.Consumer<Strategy> onSold
    ) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService.StrategyCreationResult result = gateway.sellPosition(
                    entry.strategy,
                    submissionType,
                    StrategyService.SellExecutionSource.PORTFOLIO_ACTION
            );
            if (result.success()) {
                onSold.accept(entry.strategy);
            }
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult placeSellTriggerTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService.StrategyCreationResult result = gateway.placeSellTriggerOrder(
                    entry.strategy,
                    StrategyService.SellExecutionSource.PORTFOLIO_ACTION
            );
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult positionSellProfitThresholdTargets(
            List<ManagedStrategy> targets,
            BigDecimal trailingPercent
    ) {
        return runTargetsInParallel(targets, entry -> {
            Strategy strategy = entry.strategy;
            StrategyService modeAwareService = modeAwareService(entry);
            if (modeAwareService == null) {
                return missingBrokerService(entry);
            }
            BigDecimal baseBuy = strategy.baseBuyLimitPrice();
            BigDecimal sellTrigger = strategy.targetSellPrice();
            if (baseBuy == null || baseBuy.compareTo(BigDecimal.ZERO) <= 0
                    || sellTrigger == null || sellTrigger.compareTo(BigDecimal.ZERO) <= 0) {
                return TargetResult.skipped(strategy.symbol() + ": missing valid base or sell trigger price");
            }
            BigDecimal activationAmount = sellTrigger.subtract(baseBuy);
            if (activationAmount.compareTo(BigDecimal.ZERO) <= 0) {
                return TargetResult.skipped(strategy.symbol() + ": sell trigger must be above base buy to map threshold");
            }

            strategy.setProfitControlMode(ProfitControlMode.PROFIT_HOLD);
            strategy.setAutomaticStopSellThresholdType(ThresholdType.FIXED_AMOUNT);
            strategy.setAutomaticStopSellThreshold(activationAmount);
            strategy.setProfitHoldEnabled(true);
            strategy.setProfitHoldType(ProfitHoldType.PERCENT_TRAILING);
            strategy.setProfitHoldPercent(trailingPercent);
            strategy.setAlpacaTrailingStopEnabled(false);
            strategy.setHighestObservedPriceAfterTarget(BigDecimal.ZERO);
            strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
            strategy.setLatestOrderStatus("");
            strategy.setLatestAlpacaOrderId("");
            strategy.setLastTriggeredRuleType("PROFIT_HOLD");
            strategy.setLastEvent("Portfolio action converted sell trigger to profit threshold with trailing "
                    + trailingPercent.toPlainString() + "%");

            Optional<Strategy> updated = gateway.updateStrategy(strategy);
            if (updated.isEmpty()) {
                return TargetResult.failure(strategy.symbol() + ": failed to update strategy");
            }
            return TargetResult.success(strategy.symbol());
        });
    }

    PortfolioActionsSupport.BatchResult placePendingBaseBuyTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            gateway.log("[Place Pending Base Buys] evaluating " + entry.strategy.symbol()
                    + " for pending base-buy placement.");
            if (gateway.strategyServiceForMode(entry.strategy.mode()) == null) {
                return missingBrokerService(entry);
            }
            StrategyService.StrategyCreationResult result = gateway.placePendingBaseBuy(entry.strategy);
            if (result.success()) {
                gateway.log("[Place Pending Base Buys] placed " + entry.strategy.symbol()
                        + " clientOrderId=" + result.clientOrderId() + ".");
                return TargetResult.success(entry.strategy.symbol());
            }
            gateway.log("[Place Pending Base Buys] failed " + entry.strategy.symbol() + ": " + result.error());
            return TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult readjustLosingPendingBaseBuyTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            gateway.log("[Readjust Losing Pending Base Buy Positions] evaluating " + entry.strategy.symbol()
                    + " for base-buy readjustment.");
            StrategyService.StrategyCreationResult result = gateway.readjustLosingPendingBaseBuy(entry);
            if (result.success()) {
                gateway.log("[Readjust Losing Pending Base Buy Positions] readjusted " + entry.strategy.symbol() + ".");
                return TargetResult.success(entry.strategy.symbol());
            }
            gateway.log("[Readjust Losing Pending Base Buy Positions] failed " + entry.strategy.symbol()
                    + ": " + result.error());
            return TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult averageLosingPositionTargets(
            List<ManagedStrategy> targets,
            AverageLosingPositionsSelection selection
    ) {
        return runTargetsInParallel(targets, entry -> {
            int quantity = selection.quantityFor(entry.cachedPosition());
            if (quantity <= 0) {
                return TargetResult.skipped(entry.strategy.symbol() + ": quantity must be greater than zero");
            }
            StrategyService.StrategyCreationResult result;
            if (selection.orderType() == AverageLosingPositionsSelection.OrderType.MARKET) {
                result = gateway.buyMoreAtMarket(entry.strategy, quantity);
            } else {
                BigDecimal limitPrice = selection.limitPriceFor(entry.cachedPosition());
                if (limitPrice.compareTo(BigDecimal.ZERO) <= 0) {
                    return TargetResult.skipped(entry.strategy.symbol() + ": current market price is unavailable");
                }
                result = gateway.buyMoreAtLimit(entry.strategy, quantity, limitPrice, selection.timeInForce());
            }
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol() + " (" + quantity + ")")
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult cancelPendingLimitSellTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService modeAwareService = modeAwareService(entry);
            if (modeAwareService == null) {
                return missingBrokerService(entry);
            }
            StrategyService.LimitSellCancelResult result = modeAwareService.cancelPendingLimitSells(entry.strategy.id());
            if (!result.success()) {
                return TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
            }
            return result.canceledCount() > 0
                    ? TargetResult.success(entry.strategy.symbol() + " (" + result.canceledCount() + ")")
                    : TargetResult.skipped(entry.strategy.symbol() + ": no pending limit sell orders were cancelable");
        });
    }

    PortfolioActionsSupport.BatchResult promoteAllToLiveTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService liveService = gateway.strategyServiceForMode(StrategyMode.LIVE);
            if (liveService == null) {
                return TargetResult.failure(entry.strategy.symbol() + ": LIVE strategy service is not configured");
            }
            StrategyService.LivePromotionPreview preview = liveService.previewLivePromotion(entry.strategy.id());
            if (!preview.eligible()) {
                return TargetResult.failure(entry.strategy.symbol() + ": " + String.join(" ", preview.issues()));
            }
            StrategyService.LivePromotionResult result = liveService.promotePaperStrategyToLive(entry.strategy.id());
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult resumeTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService modeAwareService = modeAwareService(entry);
            if (modeAwareService == null) {
                return missingBrokerService(entry);
            }
            modeAwareService.resume(entry.strategy.id());
            return TargetResult.success(entry.strategy.symbol());
        });
    }

    /**
     * Archives closed rows. A failed row can still have a base buy marked working — it failed while its
     * order was open — and archiving it as-is would leave that order at the broker with nothing tracking
     * it. So its working buys are cancelled first, and the row is archived only once that succeeds.
     */
    PortfolioActionsSupport.BatchResult archiveClosedTargets(List<ManagedStrategy> targets, String reason) {
        return runTargetsInParallel(targets, entry -> {
            if (entry.strategy.status() == com.neuralarc.model.StrategyStatus.FAILED) {
                StrategyService modeAwareService = modeAwareService(entry);
                if (modeAwareService == null) {
                    return missingBrokerService(entry);
                }
                StrategyService.LimitBuyCancelResult cancel = modeAwareService.cancelPendingLimitBuys(entry.strategy.id());
                if (!cancel.success() && !StrategyService.NO_PENDING_LIMIT_BUYS.equals(cancel.error())) {
                    return TargetResult.failure(entry.strategy.symbol() + ": kept, its working buy could not be cancelled ("
                            + cancel.error() + ")");
                }
            }
            StrategyService.ArchiveResult result = gateway.archiveStrategy(entry.strategy.id(), reason);
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult archiveTargets(List<ManagedStrategy> targets, String reason) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService.ArchiveResult result = gateway.archiveStrategy(entry.strategy.id(), reason);
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult deleteLocalTradeHistoryTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService.ArchiveResult result = gateway.deleteLocalTradeHistoryStrategy(entry.strategy.id());
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult deleteAllPaperModeTargets(List<ManagedStrategy> targets) {
        if (gateway.selectedViewMode() == StrategyMode.LIVE) {
            return new PortfolioActionsSupport.BatchResult(
                    List.of(),
                    List.of("Paper cleanup blocked because the current view mode is LIVE.")
            );
        }
        return runTargetsInParallel(targets, entry -> {
            if (entry.strategy.mode() != StrategyMode.PAPER) {
                return TargetResult.skipped(entry.strategy.symbol() + ": skipped non-PAPER strategy");
            }
            StrategyService.ArchiveResult result = gateway.deleteLocalPaperStrategy(entry.strategy.id());
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    PortfolioActionsSupport.BatchResult deleteCleanableGridTargets(List<ManagedStrategy> targets) {
        String logPrefix = PortfolioActionsSupport.BulkAction.CLEAN_PENDING_AND_CANCELED.logPrefix();
        return runTargetsInParallel(targets, entry -> {
            gateway.log(logPrefix + " deleting " + entry.strategy.symbol() + ".");
            StrategyService.ArchiveResult result = gateway.deleteCleanableGridStrategy(entry.strategy.id());
            if (result.success()) {
                return TargetResult.success(entry.strategy.symbol());
            }
            gateway.log(logPrefix + " failed " + entry.strategy.symbol() + ": " + result.error());
            return TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    /** Deletes pending recommendations, labelled by the action that asked; used by the amber/green cancels. */
    PortfolioActionsSupport.BatchResult deletePendingBaseBuyTargets(
            List<ManagedStrategy> targets,
            String logPrefix
    ) {
        return runTargetsInParallel(targets, entry -> {
            gateway.log(logPrefix + " deleting pending recommendation for " + entry.strategy.symbol() + ".");
            StrategyService.ArchiveResult result = gateway.deletePendingBaseBuyStrategy(entry.strategy.id());
            if (result.success()) {
                gateway.log(logPrefix + " deleted " + entry.strategy.symbol() + ".");
                return TargetResult.success(entry.strategy.symbol());
            }
            gateway.log(logPrefix + " failed " + entry.strategy.symbol() + ": " + result.error());
            return TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    private PortfolioActionsSupport.BatchResult runTargetsInParallel(
            List<ManagedStrategy> targets,
            TargetOperation operation
    ) {
        if (targets == null || targets.isEmpty()) {
            return new PortfolioActionsSupport.BatchResult(List.of(), List.of());
        }
        // Read once: the run reports to the window that was open when it started.
        BulkProgressHandle progress = activeProgress;
        int threadCount = parallelThreadCount(targets.size());
        ExecutorService executor = Executors.newFixedThreadPool(threadCount, runnable -> {
            Thread thread = new Thread(runnable, "neuralarc-portfolio-action");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<String> successes = new ArrayList<>();
            List<String> failures = new ArrayList<>();
            List<String> skipped = new ArrayList<>();
            // One batch is submitted, awaited, and only then is the next one queued. Hundreds of
            // targets otherwise queue hundreds of broker calls at once, which leaves the action
            // looking stuck and gives the broker no gap between bursts.
            List<List<ManagedStrategy>> batches =
                    BulkPlacementRunner.batches(targets, BulkPlacementRunner.DEFAULT_BATCH_SIZE);
            int completed = 0;
            for (List<ManagedStrategy> batch : batches) {
                List<CompletableFuture<TargetResult>> futures = batch.stream()
                        .map(entry -> CompletableFuture.supplyAsync(() -> runTarget(entry, operation), executor))
                        .toList();
                for (CompletableFuture<TargetResult> future : futures) {
                    TargetResult result = future.join();
                    switch (result.status()) {
                        case SUCCESS -> successes.add(result.message());
                        case FAILURE -> failures.add(result.message());
                        case SKIPPED -> skipped.add(result.message());
                    }
                    progress.advance(result.message(), switch (result.status()) {
                        case SUCCESS -> BulkProgress.Outcome.DONE;
                        case FAILURE -> BulkProgress.Outcome.FAILED;
                        case SKIPPED -> BulkProgress.Outcome.SKIPPED;
                    });
                }
                completed += batch.size();
                if (completed < targets.size()) {
                    gateway.log("[Portfolio Actions] Processed " + completed + " of " + targets.size()
                            + " target(s); continuing with the next batch.");
                    if (!pauseBetweenBatches()) {
                        break;
                    }
                }
            }
            return new PortfolioActionsSupport.BatchResult(successes, failures, skipped);
        } finally {
            executor.shutdownNow();
            try {
                if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                    gateway.log("[Portfolio Actions] Timed out waiting for parallel workers to stop.");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Gives the broker room to breathe between batches; false when the run was interrupted. */
    private boolean pauseBetweenBatches() {
        if (batchPauseMillis <= 0L) {
            return !Thread.currentThread().isInterrupted();
        }
        try {
            Thread.sleep(batchPauseMillis);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Test seam: tests with many targets should not wait out the real pause. */
    void setBatchPauseMillis(long millis) {
        this.batchPauseMillis = Math.max(0L, millis);
    }

    private TargetResult runTarget(ManagedStrategy entry, TargetOperation operation) {
        try {
            return operation.apply(entry);
        } catch (Exception ex) {
            return TargetResult.failure(entry.strategy.symbol() + ": " + ex.getMessage());
        }
    }

    private TargetResult repositionExpiredTarget(ManagedStrategy entry) {
        StrategyService modeAwareService = modeAwareService(entry);
        if (modeAwareService == null) {
            return missingBrokerService(entry);
        }
        StrategyService.StrategyCreationResult result = modeAwareService.repositionExpiredStrategy(entry.strategy.id());
        return result.success()
                ? TargetResult.success(entry.strategy.symbol())
                : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
    }

    private StrategyService modeAwareService(ManagedStrategy entry) {
        return gateway.strategyServiceForMode(entry.strategy.mode());
    }

    private TargetResult missingBrokerService(ManagedStrategy entry) {
        return TargetResult.failure(entry.strategy.symbol() + ": broker client is not configured for "
                + entry.strategy.mode().name());
    }

    private int parallelThreadCount(int targetCount) {
        int perBatch = Math.min(targetCount, BulkPlacementRunner.DEFAULT_BATCH_SIZE);
        return Math.max(1, Math.min(perBatch, Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors()))));
    }

    /**
     * Archived past positions that never filled, across every workspace of the selected mode — what
     * Clean Archived Positions would delete. Shown as the count on its menu entry.
     */
    List<ManagedStrategy> cleanableArchivedPositions() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.CLEAN_ARCHIVED_POSITIONS;
        StrategyMode mode = gateway.selectedViewMode();
        return gateway.strategies().stream()
                .filter(entry -> entry.strategy != null && entry.strategy.mode() == mode)
                .filter(action::matches)
                .filter(entry -> ArchivedPositionCleanup.isCleanable(entry.strategy, gateway.ordersForStrategy(entry.strategy.id())))
                .toList();
    }

    /** Hands off to the frame's analyst dialog; nothing here trades, so there is nothing to confirm. */
    void handleAskAnalyst() {
        gateway.openAgentAnalyst();
    }

    void handleCleanArchivedPositions() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.CLEAN_ARCHIVED_POSITIONS;
        List<ManagedStrategy> targets = cleanableArchivedPositions();
        if (!confirmBulkAction(action, targets)) {
            return;
        }
        runBulkAction(action, targets, () -> deleteArchivedPositionTargets(targets));
    }

    PortfolioActionsSupport.BatchResult deleteArchivedPositionTargets(List<ManagedStrategy> targets) {
        return runTargetsInParallel(targets, entry -> {
            StrategyService.ArchiveResult result = gateway.deleteArchivedPosition(entry.strategy.id());
            return result.success()
                    ? TargetResult.success(entry.strategy.symbol())
                    : TargetResult.failure(entry.strategy.symbol() + ": " + result.error());
        });
    }

    /**
     * Change Shares & Time In Force: edit the share count and DAY/GTC of every unfilled entry in view —
     * globally, individually, or globally except a few — then cancel and re-place the working ones.
     */
    void handleChangeSharesAndTimeInForce() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.CHANGE_SHARES_AND_TIME_IN_FORCE;
        gateway.actionStarted(action.menuLabel());
        List<ManagedStrategy> targets = support.filterTargets(gateway.currentStrategies(), action);
        if (targets.isEmpty()) {
            gateway.actionSkipped(action.menuLabel(), action.emptyMessage());
            gateway.showMessage(action.emptyMessage(), action.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        SharesAndTimeInForcePlan plan = new SharesAndTimeInForcePlan(targets.stream()
                .map(entry -> SharesAndTimeInForcePlan.rowFor(entry.strategy, SharesAndTimeInForceTargets.isWorkingEntry(entry)))
                .toList());
        Optional<List<SharesAndTimeInForcePlan.Change>> chosen = gateway.chooseSharesAndTimeInForce(plan);
        if (chosen.isEmpty()) {
            gateway.actionCanceled(action.menuLabel());
            return;
        }
        if (chosen.get().isEmpty()) {
            gateway.actionSkipped(action.menuLabel(), "Nothing was changed.");
            return;
        }
        java.util.Map<String, SharesAndTimeInForcePlan.Change> byId = new java.util.HashMap<>();
        chosen.get().forEach(change -> byId.put(change.strategyId(), change));
        List<ManagedStrategy> changing = targets.stream().filter(entry -> byId.containsKey(entry.strategy.id())).toList();
        runBulkAction(action, changing, () -> changeSharesAndTimeInForceTargets(changing, byId));
    }

    /**
     * Applies each change through the strategy editor's own save: for an entry working at the broker that
     * save cancels the open order and places it again with the new share count and time in force.
     */
    PortfolioActionsSupport.BatchResult changeSharesAndTimeInForceTargets(
            List<ManagedStrategy> targets, java.util.Map<String, SharesAndTimeInForcePlan.Change> changes) {
        return runTargetsInParallel(targets, entry -> {
            SharesAndTimeInForcePlan.Change change = changes.get(entry.strategy.id());
            Strategy strategy = entry.strategy;
            SharesAndTimeInForcePlan.apply(strategy, change.quantity(), change.timeInForce());
            Optional<Strategy> updated = gateway.updateStrategy(strategy);
            return updated.isPresent()
                    ? TargetResult.success(strategy.symbol() + " " + change.quantity() + " sh " + change.timeInForce())
                    : TargetResult.failure(strategy.symbol() + ": the strategy service rejected the change");
        });
    }

    /** Reconcile from Broker Fills: see {@link BrokerFillReconcileFlow}. */
    void handleReconcileFromBrokerFills() {
        new BrokerFillReconcileFlow(gateway, this::refreshAfterAction).run();
    }

    void handleCleanTradeHistory() {
        PortfolioActionsSupport.BulkAction action = PortfolioActionsSupport.BulkAction.CLEAN_TRADE_HISTORY;
        List<ManagedStrategy> targets = support.filterTargets(strategiesFor(action), action);
        if (!confirmBulkAction(action, targets)) {
            return;
        }

        runBulkAction(action, targets, () -> deleteLocalTradeHistoryTargets(targets));
    }

    private boolean confirmBulkAction(PortfolioActionsSupport.BulkAction action, List<ManagedStrategy> targets) {
        if (targets.isEmpty()) {
            gateway.actionSkipped(action.menuLabel(), action.emptyMessage());
            gateway.showMessage(action.emptyMessage(), action.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return false;
        }
        int choice = gateway.confirm(
                support.buildConfirmationMessage(action, targets),
                action.dialogTitle(),
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        boolean confirmed = choice == JOptionPane.YES_OPTION;
        if (!confirmed) {
            gateway.actionCanceled(action.menuLabel());
        }
        return confirmed;
    }

    /**
     * Runs one bulk action off the EDT behind the shared progress window.
     *
     * <p>The window is what the operator watches instead of a frozen grid, and it closes itself when
     * every target went through. Only a run with failures ends in something to read.
     */
    private void runBulkAction(
            PortfolioActionsSupport.BulkAction action,
            List<ManagedStrategy> targets,
            java.util.function.Supplier<PortfolioActionsSupport.BatchResult> work
    ) {
        BulkProgressHandle handle = progressWindowFor(action.dialogTitle(), targets);
        activeProgress = handle;
        new SwingWorker<PortfolioActionsSupport.BatchResult, Void>() {
            @Override
            protected PortfolioActionsSupport.BatchResult doInBackground() {
                return work.get();
            }

            @Override
            protected void done() {
                activeProgress = BulkProgressHandle.NONE;
                handleBulkActionResult(action, this, handle);
            }
        }.execute();
    }

    /** The sell actions, which report under their own wording rather than a bulk action's. */
    private void runSellAction(
            SellReport report,
            List<ManagedStrategy> targets,
            java.util.function.Supplier<PortfolioActionsSupport.BatchResult> work
    ) {
        BulkProgressHandle handle = progressWindowFor(report.dialogTitle(), targets);
        activeProgress = handle;
        new SwingWorker<PortfolioActionsSupport.BatchResult, Void>() {
            @Override
            protected PortfolioActionsSupport.BatchResult doInBackground() {
                return work.get();
            }

            @Override
            protected void done() {
                activeProgress = BulkProgressHandle.NONE;
                handleSellActionResult(report, this, handle);
            }
        }.execute();
    }

    /**
     * A window for a run worth watching. One row finishes before a window could be read, so it gets a
     * toast at the end instead.
     */
    private BulkProgressHandle progressWindowFor(String title, List<ManagedStrategy> targets) {
        int total = targets == null ? 0 : targets.size();
        return total > 1 ? gateway.beginBulkProgress(title, total) : BulkProgressHandle.NONE;
    }

    private void handleBulkActionResult(
            PortfolioActionsSupport.BulkAction action,
            SwingWorker<PortfolioActionsSupport.BatchResult, Void> worker,
            BulkProgressHandle progress
    ) {
        try {
            PortfolioActionsSupport.BatchResult result = worker.get();
            refreshAfterAction();
            gateway.log(action.logPrefix() + " completed for " + result.successes().size() + " strategy(ies).");
            if (!result.failures().isEmpty()) {
                gateway.log(action.logPrefix() + " failures: " + String.join(" | ", result.failures()));
            }
            gateway.actionCompleted(action.menuLabel(), "Succeeded=" + result.successes().size()
                    + ", failed=" + result.failures().size() + ".");
            progress.finish(result.successes(), result.skipped(), result.failures());
            reportWithoutAWindow(progress, action.dialogTitle(),
                    action.resultSuccessLabel() + ": " + result.successes().size(),
                    support.buildResultMessage(action, result), result);
        } catch (Exception ex) {
            gateway.actionFailed(action.menuLabel(), ex.getMessage());
            progress.abort("Failed to complete portfolio action: " + ex.getMessage());
        }
    }

    /**
     * Sell by Profit / Loss Threshold: the operator sets a cut-off, reviews the positions it picks in a
     * grid (all ticked, each one skippable), and only the ticked rows are sold.
     */
    void handleSellByThreshold() {
        SellReport report = SellReport.named("Sell by Profit / Loss Threshold");
        List<ManagedStrategy> scope = gateway.currentStrategies();
        String empty = "There are no open positions to sell.";
        if (scope.stream().noneMatch(ThresholdSellCandidates::isSellable)) {
            gateway.actionSkipped(report.menuLabel(), empty);
            gateway.showMessage(empty, report.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Optional<ThresholdSellSelection> selection = gateway.chooseThresholdSell(scope);
        if (selection.isEmpty()) {
            gateway.actionCanceled(report.menuLabel());
            return;
        }
        ThresholdSellSelection chosen = selection.get();
        List<ManagedStrategy> targets = chosen.selectedFrom(scope,
                entry -> ThresholdSellCandidates.isSellable(entry) && chosen.rule().matches(entry.cachedPosition()));
        if (targets.isEmpty()) {
            gateway.actionSkipped(report.menuLabel(), "No selected position is still sellable.");
            gateway.showMessage("None of the selected positions can be sold any more.",
                    report.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        gateway.log(report.logPrefix() + " selling " + targets.size() + " position(s) with "
                + chosen.rule().describe() + " (" + chosen.submissionType() + ").");
        runSellAction(report, targets, () -> sellTargets(targets, chosen.submissionType()));
    }

    /**
     * Year-end loss harvesting: sells losing positions whose combined loss offsets this year's realized
     * gains, never more. {@code automatic} is the mouse-triggered prompt, which stays silent when there
     * is nothing to harvest; the menu entry explains instead.
     *
     * @return true when the prompt was shown to the operator
     */
    void handleCloseFractionalPositions() {
        gateway.closeFractionalPositions();
    }

    boolean handleLossHarvest(boolean automatic) {
        SellReport report = SellReport.named("Year-End Loss Harvesting");
        BigDecimal gains = gateway.realizedGainsYearToDate();
        List<ThresholdSellCandidates.Candidate> candidates = lossHarvestCandidates(gateway.currentStrategies());
        // Cheap check first: whether any loser fits inside the gains does not depend on conviction, so
        // there is no point analysing price history when nothing could be sold anyway.
        LossHarvestPlanner.Plan quick = LossHarvestPlanner.plan(gains, candidates);
        // The menu shows every loser even when none is recommended, so the operator can still pick.
        boolean nothingToOffer = quick.target().signum() <= 0 || quick.decisions().isEmpty();
        if (nothingToOffer || (automatic && quick.isEmpty())) {
            if (!automatic) {
                String reason = quick.target().signum() <= 0
                        ? "There are no net realized gains this year to offset, so there is nothing to harvest."
                        : "No open position is losing, so there is nothing to harvest.";
                gateway.actionSkipped(report.menuLabel(), reason);
                gateway.showMessage(reason, report.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            }
            return false;
        }
        // Then think before recommending: score every loser and sell the weakest first, keeping the
        // high-conviction ones. The plan is shown even if it keeps everything, so the operator sees why.
        List<String> worthAnalysing = LossHarvestPlanner.losingSymbols(candidates);
        java.util.Map<String, com.neuralarc.analytics.HoldConviction.Assessment> convictions =
                worthAnalysing.isEmpty() ? java.util.Map.of() : gateway.assessHoldConviction(worthAnalysing);
        LossHarvestPlanner.Plan plan = LossHarvestPlanner.plan(gains, candidates, convictions);
        gateway.log(report.logPrefix() + " " + plan.rationale());
        Optional<LossHarvestSelection> selection = gateway.chooseLossHarvest(plan);
        if (selection.isEmpty()) {
            gateway.actionCanceled(report.menuLabel());
            return true;
        }
        LossHarvestSelection chosen = selection.get();
        // Prices and fills move while the prompt is open: re-plan against live numbers so a loser that
        // no longer fits inside the gains is dropped instead of over-harvesting.
        List<ManagedStrategy> scope = gateway.currentStrategies();
        // Unless the operator ticked past the gains on purpose: then exactly the ticked losers are sold.
        BigDecimal realized = gateway.realizedGainsYearToDate();
        List<ThresholdSellCandidates.Candidate> live = lossHarvestCandidates(scope);
        BigDecimal cap = chosen.pastGains()
                ? live.stream()
                        .filter(candidate -> chosen.strategyIds().contains(candidate.strategyId()))
                        .map(candidate -> candidate.unrealizedPnl().negate().max(BigDecimal.ZERO))
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                : realized;
        LossHarvestPlanner.Plan confirmed = LossHarvestPlanner.replanChosen(
                cap, live, chosen.strategyIds(), convictions);
        java.util.Set<String> confirmedIds = new java.util.HashSet<>();
        confirmed.sales().forEach(sale -> confirmedIds.add(sale.strategyId()));
        List<ManagedStrategy> targets = new LossHarvestSelection(chosen.submissionType(), confirmedIds)
                .selectedFrom(scope, ThresholdSellCandidates::isHarvestable);
        if (targets.size() < chosen.strategyIds().size()) {
            gateway.log(report.logPrefix() + " " + (chosen.strategyIds().size() - targets.size())
                    + " selected position(s) were left out: no longer a loss, no longer sellable, or past the realized gains.");
        }
        if (targets.isEmpty()) {
            gateway.actionSkipped(report.menuLabel(), "No selected position still qualifies.");
            gateway.showMessage("None of the selected positions can be harvested any more.",
                    report.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return true;
        }
        gateway.log(report.logPrefix() + " selling " + targets.size() + " losing position(s) to realize $"
                + confirmed.harvested().toPlainString() + " against $" + realized.toPlainString()
                + " of realized gains (" + chosen.submissionType() + ").");
        java.util.Set<String> sellingIds = new java.util.HashSet<>();
        targets.forEach(target -> sellingIds.add(target.strategy.id()));
        confirmed.decisions().stream()
                .filter(decision -> sellingIds.contains(decision.candidate().strategyId()))
                .forEach(decision -> gateway.log(report.logPrefix() + " " + decision.candidate().symbol() + ": "
                        + decision.reason()));
        runSellAction(report, targets, () -> harvestTargets(targets, chosen.submissionType()));
        return true;
    }

    private static List<ThresholdSellCandidates.Candidate> lossHarvestCandidates(List<ManagedStrategy> scope) {
        return ThresholdSellCandidates.collectForHarvest(scope);
    }

    void handleSellAction(PortfolioActionsSupport.Scope scope, SellSubmissionType submissionType) {
        List<ManagedStrategy> targets = support.filterTargets(gateway.currentStrategies(), scope);
        if (targets.isEmpty()) {
            gateway.actionSkipped(scope.menuLabel(), scope.emptyMessage());
            gateway.showMessage(scope.emptyMessage(), scope.dialogTitle(), JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        int choice = gateway.confirm(
                support.buildConfirmationMessage(scope, targets),
                scope.dialogTitle(),
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
        );
        if (choice != JOptionPane.YES_OPTION) {
            gateway.actionCanceled(scope.menuLabel());
            return;
        }

        runSellAction(SellReport.of(scope), targets, () -> sellTargets(targets, submissionType));
    }

    /**
     * A one-row action opens no progress window, and leaving it silent would be worse than the dialog
     * it replaced. So it still reports: a toast when it worked, and the full message when it did not.
     */
    private void reportWithoutAWindow(BulkProgressHandle progress, String title, String shortText,
                                      String fullMessage, PortfolioActionsSupport.BatchResult result) {
        if (progress != BulkProgressHandle.NONE) {
            return;
        }
        if (result.failures().isEmpty()) {
            gateway.showToast(title + " — " + shortText, false);
        } else {
            gateway.showMessage(fullMessage, title, JOptionPane.WARNING_MESSAGE);
        }
    }

    private void handleSellActionResult(
            SellReport report,
            SwingWorker<PortfolioActionsSupport.BatchResult, Void> worker,
            BulkProgressHandle progress
    ) {
        try {
            PortfolioActionsSupport.BatchResult result = worker.get();
            refreshAfterAction();
            gateway.log(report.logPrefix() + " submitted for " + result.successes().size() + " strategy(ies).");
            if (!result.failures().isEmpty()) {
                gateway.log(report.logPrefix() + " failures: " + String.join(" | ", result.failures()));
            }
            gateway.actionCompleted(report.menuLabel(), "Submitted=" + result.successes().size()
                    + ", failed=" + result.failures().size() + ".");
            progress.finish(result.successes(), result.skipped(), result.failures());
            reportWithoutAWindow(progress, report.dialogTitle(),
                    "Submitted: " + result.successes().size(),
                    support.buildResultMessage(report.menuLabel(), "Submitted", result), result);
        } catch (Exception ex) {
            gateway.actionFailed(report.menuLabel(), ex.getMessage());
            progress.abort("Failed to submit the requested sell orders: " + ex.getMessage());
        }
    }

    private void refreshAfterAction() {
        gateway.syncStrategiesFromRepository();
        gateway.refreshStrategyTableData();
        gateway.updateSelectedStrategy();
        gateway.refreshPanels();
        gateway.updateStatusBar();
    }

    private List<ManagedStrategy> strategiesFor(PortfolioActionsSupport.BulkAction action) {
        if (action == PortfolioActionsSupport.BulkAction.CLEAN_TRADE_HISTORY) {
            return gateway.scopedStrategies();
        }
        return gateway.currentStrategies();
    }

    @FunctionalInterface
    private interface TargetOperation {
        TargetResult apply(ManagedStrategy entry) throws Exception;
    }

    private enum TargetStatus {
        SUCCESS,
        FAILURE,
        SKIPPED
    }

    private record TargetResult(TargetStatus status, String message) {
        static TargetResult success(String message) {
            return new TargetResult(TargetStatus.SUCCESS, message);
        }

        static TargetResult failure(String message) {
            return new TargetResult(TargetStatus.FAILURE, message);
        }

        static TargetResult skipped(String message) {
            return new TargetResult(TargetStatus.SKIPPED, message);
        }
    }
}
