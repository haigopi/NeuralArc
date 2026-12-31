package com.neuralarc.ui;

import com.neuralarc.model.ProfitControlMode;
import com.neuralarc.model.ProfitHoldType;
import com.neuralarc.model.Position;
import com.neuralarc.model.SellSubmissionType;
import com.neuralarc.model.StopLossType;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.TimeInForce;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.StrategyStatus;
import com.neuralarc.model.ThresholdType;
import com.neuralarc.api.AlpacaMarketDataApi;
import com.neuralarc.service.StrategyService;
import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortfolioActionsControllerTest {
    @Test
    void repositionExpiredTargetsRunInParallel() {
        BlockingRepositionService service = new BlockingRepositionService();
        PortfolioActionsController controller = new PortfolioActionsController(new FakeGateway(service));
        List<ManagedStrategy> targets = List.of(
                managed("AAPL"),
                managed("MSFT")
        );

        PortfolioActionsSupport.BatchResult result = controller.repositionExpiredTargets(targets);

        assertTrue(result.failures().isEmpty());
        assertTrue(service.maxConcurrent.get() >= 2, "Expected at least two reposition calls in flight at once");
    }

    @Test
    void sellTargetsRunInParallel() {
        BlockingRepositionService service = new BlockingRepositionService();
        FakeGateway gateway = new FakeGateway(service);
        gateway.blockSell = true;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        List<ManagedStrategy> targets = List.of(
                managed("AAPL"),
                managed("MSFT")
        );

        PortfolioActionsSupport.BatchResult result = controller.sellTargets(targets, SellSubmissionType.LIMIT);

        assertTrue(result.failures().isEmpty());
        assertTrue(gateway.maxConcurrentSells.get() >= 2, "Expected at least two sell calls in flight at once");
    }

    @Test
    void placeSellTriggerTargetsRunInParallel() {
        BlockingRepositionService service = new BlockingRepositionService();
        FakeGateway gateway = new FakeGateway(service);
        gateway.blockSell = true;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        List<ManagedStrategy> targets = List.of(
                managed("AAPL"),
                managed("MSFT")
        );

        PortfolioActionsSupport.BatchResult result = controller.placeSellTriggerTargets(targets);

        assertTrue(result.failures().isEmpty());
        assertTrue(gateway.maxConcurrentSellTriggers.get() >= 2,
                "Expected at least two sell-trigger calls in flight at once");
    }

    @Test
    void deleteAllPaperModeTargetsDeletePaperAndSkipLive() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        ManagedStrategy paper = managed("AAPL");
        ManagedStrategy live = managed("MSFT");
        live.strategy.setMode(StrategyMode.LIVE);

        PortfolioActionsSupport.BatchResult result = controller.deleteAllPaperModeTargets(List.of(paper, live));

        assertEquals(List.of("AAPL"), result.successes());
        assertEquals(List.of("MSFT: skipped non-PAPER strategy"), result.skipped());
        assertTrue(result.failures().isEmpty());
        assertEquals(List.of("AAPL-id"), gateway.deletedPaperStrategyIds);
    }

    @Test
    void deleteAllPaperModeTargetsAreBlockedInLiveView() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.selectedViewMode = StrategyMode.LIVE;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsSupport.BatchResult result = controller.deleteAllPaperModeTargets(List.of(managed("AAPL")));

        assertTrue(result.successes().isEmpty());
        assertTrue(result.failures().getFirst().contains("LIVE"));
        assertTrue(gateway.deletedPaperStrategyIds.isEmpty());
    }

    @Test
    void placePendingBaseBuyTargetsSubmitThroughGateway() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsSupport.BatchResult result = controller.placePendingBaseBuyTargets(List.of(managed("AAPL")));

        assertEquals(List.of("AAPL"), result.successes());
        assertTrue(result.failures().isEmpty());
        assertEquals(List.of("AAPL-id"), gateway.placedPendingStrategyIds);
    }

    @Test
    void readjustLosingPendingBaseBuyTargetsSubmitThroughGateway() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        ManagedStrategy pending = managed("AAPL");
        pending.strategy.setLatestOrderStatus("ORB_RECOMMENDED");
        pending.strategy.setBaseBuyLimitPrice(new BigDecimal("101.00"));
        Position position = new Position("AAPL");
        position.setLastPrice(new BigDecimal("100.00"));
        pending.setCachedPosition(position);

        PortfolioActionsSupport.BatchResult result = controller.readjustLosingPendingBaseBuyTargets(List.of(pending));

        assertEquals(List.of("AAPL"), result.successes());
        assertTrue(result.failures().isEmpty());
        assertEquals(List.of("AAPL-id"), gateway.readjustedPendingStrategyIds);
    }

    @Test
    void averageLosingPositionTargetsUseCurrentPositionQuantityAndDiscountedLimit() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsSupport.BatchResult result = controller.averageLosingPositionTargets(
                List.of(managedWithPosition("AAPL", 6, "10.00", "8.00")),
                new AverageLosingPositionsSelection(
                        AverageLosingPositionsSelection.OrderType.LIMIT_BELOW_MARKET,
                        AverageLosingPositionsSelection.QuantityMode.CURRENT_POSITION_QUANTITY,
                        1,
                        new BigDecimal("2.50")
                )
        );

        assertEquals(List.of("AAPL (6)"), result.successes());
        assertTrue(result.failures().isEmpty());
        assertEquals("AAPL-id", gateway.limitBuyStrategyId);
        assertEquals(6, gateway.limitBuyQuantity);
        assertEquals(0, new BigDecimal("7.80").compareTo(gateway.limitBuyPrice));
    }

    @Test
    void averageLosingPositionTargetsSubmitTheSelectedTimeInForce() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.averageLosingPositionTargets(
                List.of(managedWithPosition("AAPL", 6, "10.00", "8.00")),
                new AverageLosingPositionsSelection(
                        AverageLosingPositionsSelection.OrderType.LIMIT_BELOW_MARKET,
                        AverageLosingPositionsSelection.QuantityMode.CURRENT_POSITION_QUANTITY,
                        0,
                        new BigDecimal("2"),
                        TimeInForce.GTC
                )
        );

        assertEquals(TimeInForce.GTC, gateway.limitBuyTimeInForce);
    }

    @Test
    void averageLosingPositionTargetsCanUseFixedQuantityMarketBuy() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsSupport.BatchResult result = controller.averageLosingPositionTargets(
                List.of(managedWithPosition("AAPL", 6, "10.00", "8.00")),
                new AverageLosingPositionsSelection(
                        AverageLosingPositionsSelection.OrderType.MARKET,
                        AverageLosingPositionsSelection.QuantityMode.FIXED_INPUT_QUANTITY,
                        3,
                        BigDecimal.ZERO
                )
        );

        assertEquals(List.of("AAPL (3)"), result.successes());
        assertTrue(result.failures().isEmpty());
        assertEquals("AAPL-id", gateway.marketBuyStrategyId);
        assertEquals(3, gateway.marketBuyQuantity);
    }

    @Test
    void cleanableGridTargetsDeleteThroughGateway() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsSupport.BatchResult result = controller.deleteCleanableGridTargets(List.of(managed("AAPL")));

        assertEquals(List.of("AAPL"), result.successes());
        assertTrue(result.failures().isEmpty());
        assertEquals(List.of("AAPL-id"), gateway.cleanedGridStrategyIds);
    }

    @Test
    void deletePendingBaseBuyTargetsDeleteThroughGateway() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsSupport.BatchResult result = controller.deletePendingBaseBuyTargets(
                List.of(managed("AAPL")), "[Cancel Red Pending Buys]");

        assertEquals(List.of("AAPL"), result.successes());
        assertTrue(result.failures().isEmpty());
        assertEquals(List.of("AAPL-id"), gateway.deletedPendingBaseBuyIds);
    }

    @Test
    void positionSellProfitThresholdTargetsConvertMatchingStrategies() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        ManagedStrategy first = managedWithPosition("AAPL", 10, "9.50", "11.00");
        first.strategy.setTargetSellEnabled(true);
        first.strategy.setTargetSellPrice(new BigDecimal("12.00"));
        first.strategy.setBaseBuyLimitPrice(new BigDecimal("10.00"));
        ManagedStrategy second = managedWithPosition("MSFT", 4, "18.00", "21.00");
        second.strategy.setTargetSellEnabled(true);
        second.strategy.setTargetSellPrice(new BigDecimal("24.00"));
        second.strategy.setBaseBuyLimitPrice(new BigDecimal("20.00"));

        PortfolioActionsSupport.BatchResult result = controller.positionSellProfitThresholdTargets(
                List.of(first, second),
                new BigDecimal("3.50")
        );

        assertEquals(List.of("AAPL", "MSFT"), result.successes());
        assertTrue(result.failures().isEmpty());
        assertTrue(result.skipped().isEmpty());
        assertEquals(List.of("AAPL-id", "MSFT-id"), gateway.updatedStrategyIds.stream().sorted().toList());
        assertEquals(ProfitControlMode.PROFIT_HOLD, first.strategy.profitControlMode());
        assertEquals(ThresholdType.FIXED_AMOUNT, first.strategy.automaticStopSellThresholdType());
        assertEquals(0, new BigDecimal("2.00").compareTo(first.strategy.automaticStopSellThreshold()));
        assertEquals(0, new BigDecimal("3.50").compareTo(first.strategy.profitHoldPercent()));
        assertEquals(StrategyLifecycleState.BASE_BUY_FILLED, first.strategy.currentState());
        assertEquals("", first.strategy.latestOrderStatus());
        assertEquals("", first.strategy.latestAlpacaOrderId());
    }

    @Test
    void pausePollingAsksFirstAndThenPausesTheViewedWorkspace() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.scoped = List.of(managedWithStatus("AAPL", StrategyStatus.ACTIVE));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handlePausePolling();

        assertEquals(1, gateway.confirmCalls, "pausing leaves positions unwatched, so it is confirmed");
        assertTrue(gateway.pollingPaused);
        assertTrue(gateway.logs.stream().anyMatch(log -> log.contains("Polling paused for Swing")));
    }

    @Test
    void pausePollingDoesNothingWhenTheOperatorDeclines() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.scoped = List.of(managedWithStatus("AAPL", StrategyStatus.ACTIVE));
        gateway.confirmChoice = javax.swing.JOptionPane.NO_OPTION;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handlePausePolling();

        assertFalse(gateway.pollingPaused);
    }

    @Test
    void pausePollingExplainsWhenThereIsNothingActiveToPause() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.scoped = List.of(managedWithStatus("AAPL", StrategyStatus.COMPLETED));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handlePausePolling();

        assertEquals(0, gateway.confirmCalls);
        assertFalse(gateway.pollingPaused);
        assertTrue(gateway.shownMessages.stream().anyMatch(m -> m.contains("no active positions")));
    }

    @Test
    void pausePollingIsANoOpWhenAlreadyPaused() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.scoped = List.of(managedWithStatus("AAPL", StrategyStatus.ACTIVE));
        gateway.pollingPaused = true;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handlePausePolling();

        assertEquals(0, gateway.confirmCalls);
        assertTrue(gateway.shownMessages.stream().anyMatch(m -> m.contains("already paused")));
    }

    @Test
    void resumePollingLiftsThePauseWithoutAsking() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.pollingPaused = true;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleResumePolling();

        assertFalse(gateway.pollingPaused);
        assertEquals(0, gateway.confirmCalls);
        assertTrue(gateway.logs.stream().anyMatch(log -> log.contains("Polling resumed for Swing")));
    }

    @Test
    void resumePollingOnAWorkspaceTellsYouWhenAllStocksHoldsThePause() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.pollingPaused = true;
        gateway.pollingPausedThroughAllStocks = true;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleResumePolling();

        assertTrue(gateway.pollingPaused, "the All Stocks pause is untouched");
        assertTrue(gateway.shownMessages.stream().anyMatch(m -> m.contains("All Stocks")));
    }

    @Test
    void resumePollingWhenNothingIsPausedSaysSo() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleResumePolling();

        assertTrue(gateway.shownMessages.stream().anyMatch(m -> m.contains("not paused")));
    }

    @Test
    void theMenuOffersPauseWhenRunningAndResumeWhenPaused() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsMenu.Entry pause = lifecycleEntry(controller, "Pause Polling");
        PortfolioActionsMenu.Entry resume = lifecycleEntry(controller, "Resume Polling");
        assertTrue(pause.enabled());
        assertFalse(resume.enabled());

        gateway.pollingPaused = true;
        pause = lifecycleEntry(controller, "Pause Polling");
        resume = lifecycleEntry(controller, "Resume Polling");
        assertFalse(pause.enabled());
        assertTrue(resume.enabled());

        gateway.pollingPausedThroughAllStocks = true;
        resume = lifecycleEntry(controller, "Resume Polling");
        assertFalse(resume.enabled(), "a workspace cannot lift an All Stocks pause");
        assertTrue(resume.disabledTooltip().contains("All Stocks"));
    }

    private static PortfolioActionsMenu.Entry lifecycleEntry(PortfolioActionsController controller, String label) {
        return controller.menuGroups().stream()
                .filter(group -> group.title().equals("Lifecycle"))
                .flatMap(group -> group.entries().stream())
                .filter(entry -> entry.label().equals(label))
                .findFirst()
                .orElseThrow();
    }

    private static ManagedStrategy managedWithStatus(String symbol, StrategyStatus status) {
        ManagedStrategy entry = managed(symbol);
        entry.strategy.setStatus(status);
        return entry;
    }

    private static ManagedStrategy managed(String symbol) {
        Strategy strategy = new Strategy(
                symbol + "-id",
                symbol + " Strategy",
                symbol,
                StrategyMode.PAPER,
                StrategyStatus.FAILED,
                StrategyLifecycleState.FAILED,
                new BigDecimal("8.00"),
                10,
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
                false,
                false,
                ProfitHoldType.PERCENT_TRAILING,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                false,
                25,
                new BigDecimal("300.00"),
                2,
                Instant.now(),
                Instant.now()
        );
        strategy.setLatestOrderStatus("expired");
        return new ManagedStrategy(strategy);
    }

    private static ManagedStrategy managedWithPosition(String symbol, int shares, String averageCost, String lastPrice) {
        ManagedStrategy managed = managed(symbol);
        managed.strategy.setStatus(StrategyStatus.ACTIVE);
        managed.strategy.setCurrentState(StrategyLifecycleState.BUY_LIMIT_1_FILLED);
        Position position = new Position(symbol);
        position.applyBuy(shares, new BigDecimal(averageCost));
        position.setLastPrice(new BigDecimal(lastPrice));
        managed.setCachedPosition(position);
        return managed;
    }

    @Test
    void aFailedClosedRowHasItsWorkingBuyCancelledBeforeItIsArchived() {
        // DTSS and DLXY: FAILED, no shares, but a base buy still marked working at the broker.
        CancelRecordingService service = new CancelRecordingService(StrategyService.LimitBuyCancelResult.success(1));
        FakeGateway gateway = new FakeGateway(service);
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsSupport.BatchResult result = controller.archiveClosedTargets(List.of(managed("DTSS")), "test");

        assertTrue(result.failures().isEmpty(), result.failures().toString());
        assertEquals(List.of("DTSS-id"), service.cancelled);
        assertEquals(List.of("DTSS-id"), gateway.archivedStrategyIds);
    }

    @Test
    void aFailedRowWithNothingWorkingIsArchivedStraightAway() {
        CancelRecordingService service = new CancelRecordingService(
                StrategyService.LimitBuyCancelResult.failed(StrategyService.NO_PENDING_LIMIT_BUYS));
        FakeGateway gateway = new FakeGateway(service);

        new PortfolioActionsController(gateway).archiveClosedTargets(List.of(managed("BIAF")), "test");

        assertEquals(List.of("BIAF-id"), gateway.archivedStrategyIds);
    }

    @Test
    void aRowWhoseWorkingBuyCannotBeCancelledIsKept() {
        CancelRecordingService service = new CancelRecordingService(
                StrategyService.LimitBuyCancelResult.failed("Broker unreachable"));
        FakeGateway gateway = new FakeGateway(service);

        PortfolioActionsSupport.BatchResult result = new PortfolioActionsController(gateway)
                .archiveClosedTargets(List.of(managed("DLXY")), "test");

        assertTrue(gateway.archivedStrategyIds.isEmpty(), "never orphan a live order");
        assertTrue(result.failures().get(0).contains("could not be cancelled"), result.failures().toString());
    }

    @Test
    void cleanArchivedPositionsCountsOnlyTheSelectedModeAcrossEveryWorkspaceAndDeletesThem() {
        FakeGateway gateway = new FakeGateway(new CancelRecordingService(StrategyService.LimitBuyCancelResult.success(0)));
        ManagedStrategy archivedGrowth = managed("DTSS");
        archivedGrowth.strategy.setStatus(StrategyStatus.ARCHIVED);
        archivedGrowth.strategy.setWorkspaceId("growth");
        ManagedStrategy archivedAllStocks = managed("DLXY");
        archivedAllStocks.strategy.setStatus(StrategyStatus.ARCHIVED);
        ManagedStrategy failedInGrid = managed("BIAF"); // FAILED: may still show in the grid
        ManagedStrategy archivedLive = managed("NVDA");
        archivedLive.strategy.setStatus(StrategyStatus.ARCHIVED);
        archivedLive.strategy.setMode(StrategyMode.LIVE);
        gateway.allStrategies = List.of(archivedGrowth, archivedAllStocks, failedInGrid, archivedLive);
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        List<ManagedStrategy> cleanable = controller.cleanableArchivedPositions();
        controller.deleteArchivedPositionTargets(cleanable);

        assertEquals(List.of("DTSS", "DLXY"), cleanable.stream().map(entry -> entry.strategy.symbol()).toList());
        assertEquals(List.of("DTSS-id", "DLXY-id"), gateway.deletedArchivedIds.stream().sorted(java.util.Comparator.reverseOrder()).toList());
    }

    @Test
    void changingSharesAndTimeInForceSavesEachChosenRowThroughTheStrategyEditor() {
        FakeGateway gateway = new FakeGateway(new CancelRecordingService(StrategyService.LimitBuyCancelResult.success(0)));
        ManagedStrategy aapl = managed("AAPL");
        ManagedStrategy msft = managed("MSFT");
        java.util.Map<String, SharesAndTimeInForcePlan.Change> changes = java.util.Map.of(
                "AAPL-id", new SharesAndTimeInForcePlan.Change("AAPL-id", "AAPL", true, 7, com.neuralarc.model.TimeInForce.GTC));

        PortfolioActionsSupport.BatchResult result = new PortfolioActionsController(gateway)
                .changeSharesAndTimeInForceTargets(List.of(aapl), changes);

        assertTrue(result.failures().isEmpty(), result.failures().toString());
        assertEquals(List.of("AAPL-id"), gateway.updatedStrategyIds, "MSFT was not chosen and is not touched");
        assertEquals(7, aapl.strategy.baseBuyQuantity());
        assertEquals(com.neuralarc.model.TimeInForce.GTC, aapl.strategy.timeInForce());
        assertEquals(msft.strategy.baseBuyQuantity(), managed("MSFT").strategy.baseBuyQuantity());
    }

    private static final class CancelRecordingService extends StrategyService {
        private final StrategyService.LimitBuyCancelResult result;
        private final List<String> cancelled = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

        private CancelRecordingService(StrategyService.LimitBuyCancelResult result) {
            super(null, null, null, null, null, true, StrategyMode.PAPER);
            this.result = result;
        }

        private final List<java.util.Set<com.neuralarc.model.StrategyStage>> cancelledStages =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());

        @Override
        public LimitBuyCancelResult cancelPendingLimitBuys(String strategyId) {
            cancelled.add(strategyId);
            return result;
        }

        @Override
        public LimitBuyCancelResult cancelPendingLimitBuys(String strategyId, java.util.Set<com.neuralarc.model.StrategyStage> stages) {
            cancelled.add(strategyId);
            cancelledStages.add(stages);
            return result;
        }
    }

    private static ManagedStrategy entryBuy(String symbol) {
        ManagedStrategy entry = managed(symbol);
        entry.strategy.setStatus(StrategyStatus.ACTIVE);
        entry.strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        return entry;
    }

    @Test
    void cancelBuyOrdersCancelsOnlyTheTickedKindsInOneRun() throws Exception {
        CancelRecordingService service = new CancelRecordingService(StrategyService.LimitBuyCancelResult.success(1));
        FakeGateway gateway = new FakeGateway(service);
        gateway.current = List.of(entryBuy("AAPL"), entryBuy("MSFT"));
        gateway.cancelBuyChoice = Optional.of(java.util.EnumSet.of(CancelBuyOrdersSelection.Kind.ENTRY));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        controller.setBatchPauseMillis(0L);

        controller.handleCancelBuyOrders();

        assertTrue(gateway.progress.awaitFinish());
        assertEquals(2, gateway.progress.total, "one window for the whole run");
        assertEquals(List.of("AAPL-id", "MSFT-id"), service.cancelled.stream().sorted().toList());
        assertEquals(List.of(StrategyService.ENTRY_BUY_STAGES, StrategyService.ENTRY_BUY_STAGES), service.cancelledStages);
        assertTrue(gateway.deletedPendingBaseBuyIds.isEmpty(), "recommendations were not ticked");
    }

    @Test
    void cancelBuyOrdersDoesNothingWhenTheOperatorBacksOut() {
        CancelRecordingService service = new CancelRecordingService(StrategyService.LimitBuyCancelResult.success(1));
        FakeGateway gateway = new FakeGateway(service);
        gateway.current = List.of(entryBuy("AAPL"));
        gateway.cancelBuyChoice = Optional.empty();

        new PortfolioActionsController(gateway).handleCancelBuyOrders();

        assertTrue(service.cancelled.isEmpty());
    }

    @Test
    void cancelBuyOrdersSaysSoWhenThereIsNothingToCancel() {
        FakeGateway gateway = new FakeGateway(new CancelRecordingService(StrategyService.LimitBuyCancelResult.success(0)));
        gateway.current = List.of(paused("AAPL"));

        new PortfolioActionsController(gateway).handleCancelBuyOrders();

        assertEquals(1, gateway.shownMessages.size());
        assertTrue(gateway.shownMessages.get(0).contains("no buy orders"));
    }

    @Test
    void cancelBuyOrderTargetsRoutesEachKindToItsOwnCancel() {
        CancelRecordingService service = new CancelRecordingService(StrategyService.LimitBuyCancelResult.success(1));
        FakeGateway gateway = new FakeGateway(service);
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        controller.setBatchPauseMillis(0L);
        java.util.Map<String, CancelBuyOrdersSelection.Kind> kinds = java.util.Map.of(
                "AAPL-id", CancelBuyOrdersSelection.Kind.ENTRY,
                "MSFT-id", CancelBuyOrdersSelection.Kind.LOSS_LEVEL,
                "TSLA-id", CancelBuyOrdersSelection.Kind.LOSING_PENDING);

        PortfolioActionsSupport.BatchResult result = controller.cancelBuyOrderTargets(
                List.of(managed("AAPL"), managed("MSFT"), managed("TSLA")), kinds);

        assertEquals(3, result.successes().size(), result.failures().toString());
        assertEquals(List.of("AAPL-id", "MSFT-id"), service.cancelled.stream().sorted().toList());
        assertTrue(service.cancelledStages.contains(StrategyService.ENTRY_BUY_STAGES));
        assertTrue(service.cancelledStages.contains(StrategyService.LOSS_LEVEL_BUY_STAGES));
        assertEquals(List.of("TSLA-id"), gateway.deletedPendingBaseBuyIds, "recommendations are deleted locally, not cancelled at the broker");
    }

    private static final class BlockingRepositionService extends StrategyService {
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger maxConcurrent = new AtomicInteger();
        private final CountDownLatch bothEntered = new CountDownLatch(2);

        private BlockingRepositionService() {
            super(null, null, null, null, null, true, StrategyMode.PAPER);
        }

        @Override
        public StrategyCreationResult repositionExpiredStrategy(String strategyId) {
            int current = active.incrementAndGet();
            maxConcurrent.accumulateAndGet(current, Math::max);
            bothEntered.countDown();
            try {
                bothEntered.await(1, TimeUnit.SECONDS);
                Thread.sleep(50L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
            }
            return StrategyCreationResult.success(strategyId, "order-" + strategyId, "alpaca-" + strategyId, "client-" + strategyId);
        }
    }

    @Test
    void everyPortfolioActionIsGroupedAndCarriesAOneLineDescription() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        List<PortfolioActionsMenu.Group> groups = controller.menuGroups();

        assertFalse(groups.isEmpty());
        List<String> labels = new java.util.ArrayList<>();
        for (PortfolioActionsMenu.Group group : groups) {
            assertFalse(group.title().isBlank(), "every group needs a title");
            assertFalse(group.entries().isEmpty(), group.title() + " has no actions");
            assertTrue(group.entries().size() <= 6,
                    group.title() + " has " + group.entries().size() + " actions; keep groups small enough to scan");
            for (PortfolioActionsMenu.Entry entry : group.entries()) {
                assertFalse(entry.label().isBlank());
                assertNotNull(entry.description(), entry.label() + " has no description");
                assertFalse(entry.description().isBlank(), entry.label() + " has a blank description");
                labels.add(entry.label());
            }
        }
        assertEquals(labels.size(), new java.util.HashSet<>(labels).size(), "menu labels must be unique");
    }

    @Test
    void oneCleanUpGridsActionReplacesTheFiveOverlappingOnes() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        PortfolioActionsMenu.Group cleanUp = controller.menuGroups().stream()
                .filter(group -> group.title().equals("Clean Up Grids"))
                .findFirst()
                .orElseThrow();

        assertEquals(List.of("Clean Up Grids…"), cleanUp.entries().stream().map(PortfolioActionsMenu.Entry::label).toList());
        String description = cleanUp.entries().get(0).description().toLowerCase(java.util.Locale.ROOT);
        assertTrue(description.contains("history is kept"), "the description must say history is kept");
        List<String> allLabels = controller.menuGroups().stream().flatMap(group -> group.entries().stream())
                .map(PortfolioActionsMenu.Entry::label).toList();
        for (String retired : List.of("Remove All Closed Positions", "Remove Inactive List", "Clean All Expired",
                "Clean Pending and Cancelled Rows", "Clean Invalid Strategies")) {
            assertFalse(allLabels.contains(retired), retired + " is folded into Clean Up Grids");
        }
    }

    private static ManagedStrategy holdingNothing(String symbol) {
        // Active in name and recorded as bought, but the broker holds no shares: the MOVE / SMX / WFF rows.
        ManagedStrategy entry = managed(symbol);
        entry.strategy.setStatus(StrategyStatus.ACTIVE);
        entry.strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        entry.strategy.setLatestOrderStatus("filled");
        return entry;
    }

    private static ManagedStrategy finishedTrade(String symbol) {
        ManagedStrategy entry = managed(symbol);
        entry.strategy.setStatus(StrategyStatus.COMPLETED);
        entry.strategy.setCurrentState(StrategyLifecycleState.COMPLETED);
        entry.strategy.setLatestOrderStatus("filled");
        return entry;
    }

    private static ManagedStrategy cancelledByUser(String symbol) {
        ManagedStrategy entry = managed(symbol);
        entry.strategy.setStatus(StrategyStatus.PAUSED);
        entry.strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        entry.strategy.setPauseReason(com.neuralarc.model.PauseReason.MANUAL_LIMIT_BUY_CANCELED);
        entry.strategy.setLatestOrderStatus("canceled");
        return entry;
    }

    @Test
    void cleanUpGridsArchivesTheTickedKindsInOneRunAndDeletesNothingUnticked() throws Exception {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.current = List.of(holdingNothing("MOVE"), holdingNothing("SMX"), finishedTrade("AMZN"), cancelledByUser("ZS"));
        gateway.cleanUpChoice = Optional.of(java.util.EnumSet.of(
                CleanUpGridsSelection.Kind.FINISHED, CleanUpGridsSelection.Kind.NOTHING_HELD));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        controller.setBatchPauseMillis(0L);

        controller.handleCleanUpGrids();

        assertTrue(gateway.progress.awaitFinish());
        assertEquals(3, gateway.progress.total, "one window for the whole run");
        assertEquals(List.of("AMZN-id", "MOVE-id", "SMX-id"), gateway.archivedStrategyIds.stream().sorted().toList());
        assertEquals(List.of("MOVE-id", "SMX-id"), gateway.deletedHistoryStrategyIds.stream().sorted().toList(),
                "rows holding nothing are deleted; the finished trade keeps its history");
        assertTrue(gateway.cleanedGridStrategyIds.isEmpty(), "the cancelled row was not ticked, so it is not deleted");
    }

    @Test
    void cleanUpGridsDeletesNeverPlacedRowsOnlyWhenTheyAreTicked() throws Exception {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.current = List.of(cancelledByUser("ZS"), cancelledByUser("WFF"), holdingNothing("MOVE"));
        gateway.cleanUpChoice = Optional.of(java.util.EnumSet.of(CleanUpGridsSelection.Kind.NEVER_PLACED));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        controller.setBatchPauseMillis(0L);

        controller.handleCleanUpGrids();

        assertTrue(gateway.progress.awaitFinish());
        assertEquals(List.of("WFF-id", "ZS-id"), gateway.cleanedGridStrategyIds.stream().sorted().toList());
        assertTrue(gateway.archivedStrategyIds.isEmpty(), "the empty active row was not ticked");
    }

    @Test
    void cleanUpGridsDoesNothingWhenTheOperatorBacksOut() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.current = List.of(holdingNothing("MOVE"));
        gateway.cleanUpChoice = Optional.empty();

        new PortfolioActionsController(gateway).handleCleanUpGrids();

        assertTrue(gateway.archivedStrategyIds.isEmpty());
        assertTrue(gateway.cleanedGridStrategyIds.isEmpty());
    }

    @Test
    void cleanUpGridsDoesNothingWhenTheOperatorDeclinesTheConfirmation() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.current = List.of(holdingNothing("MOVE"));
        gateway.cleanUpChoice = Optional.of(java.util.EnumSet.of(CleanUpGridsSelection.Kind.NOTHING_HELD));
        gateway.confirmChoice = javax.swing.JOptionPane.NO_OPTION;

        new PortfolioActionsController(gateway).handleCleanUpGrids();

        assertTrue(gateway.archivedStrategyIds.isEmpty());
    }

    @Test
    void cleanUpGridsSaysSoWhenThereIsNothingToClean() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.current = List.of(managedWithPosition("AAPL", 10, "8.00", "9.00"));

        new PortfolioActionsController(gateway).handleCleanUpGrids();

        assertEquals(1, gateway.shownMessages.size());
        assertTrue(gateway.shownMessages.get(0).contains("nothing to clean up"));
    }

    @Test
    void paperOnlyActionsAreDisabledWithAReasonWhileViewingLive() {
        FakeGateway gateway = new FakeGateway(new BlockingRepositionService());
        gateway.selectedViewMode = StrategyMode.LIVE;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        List<PortfolioActionsMenu.Entry> disabled = controller.menuGroups().stream()
                .flatMap(group -> group.entries().stream())
                .filter(entry -> !entry.enabled())
                .toList();

        assertEquals(
                List.of("Delete All Paper Mode Entries", "Resume Polling", "Promote All to Live"),
                disabled.stream().map(PortfolioActionsMenu.Entry::label).toList());
        disabled.forEach(entry -> assertFalse(entry.disabledTooltip().isBlank()));
    }

    /** Stands in for the progress window: what it was told, and when the run ended. */
    private static final class RecordingProgress implements BulkProgressHandle {
        private final java.util.List<String> advanced =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final CountDownLatch finished = new CountDownLatch(1);
        private String title;
        private int total;
        private java.util.List<String> successes = java.util.List.of();
        private java.util.List<String> failures = java.util.List.of();

        @Override
        public void advance(String item, BulkProgress.Outcome outcome) {
            advanced.add(item);
        }

        @Override
        public void finish(java.util.List<String> successes, java.util.List<String> skipped,
                           java.util.List<String> failures) {
            this.successes = successes;
            this.failures = failures;
            finished.countDown();
        }

        private boolean awaitFinish() throws InterruptedException {
            return finished.await(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aBulkRunTellsTheProgressWindowAboutEveryStockAsItLands() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(paused("AAPL"), paused("MSFT"), paused("TSLA"));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleResumeAll();

        assertTrue(gateway.progress.awaitFinish(), "the run must end by telling the window it is over");
        assertEquals("Resume All", gateway.progress.title);
        assertEquals(3, gateway.progress.total, "the window is sized by the run, not guessed at");
        assertEquals(List.of("AAPL", "MSFT", "TSLA"), gateway.progress.advanced);
        assertEquals(3, gateway.progress.successes.size());
        assertTrue(gateway.progress.failures.isEmpty());
    }

    @Test
    void aThreeHundredFiftyStockRunIsPacedInBatchesAndReportsEveryStock() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        List<ManagedStrategy> many = new java.util.ArrayList<>();
        for (int index = 0; index < 350; index++) {
            many.add(paused("S" + index));
        }
        gateway.current = many;
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        controller.setBatchPauseMillis(1L);

        controller.handleResumeAll();

        assertTrue(gateway.progress.awaitFinish(), "a large run must still finish");
        assertEquals(350, gateway.progress.total);
        assertEquals(350, gateway.progress.advanced.size(), "every stock moves the bar");
        assertEquals(350, gateway.progress.successes.size());
        long batchLogs = gateway.logs.stream().filter(line -> line.contains("continuing with the next batch")).count();
        assertEquals(69, batchLogs, "350 stocks in batches of 5 is 70 batches, 69 hand-offs");
    }

    @Test
    void interruptingTheRunStopsItBetweenBatches() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        List<ManagedStrategy> many = new java.util.ArrayList<>();
        for (int index = 0; index < 20; index++) {
            many.add(paused("S" + index));
        }
        PortfolioActionsController controller = new PortfolioActionsController(gateway);
        controller.setBatchPauseMillis(0L);
        Thread.currentThread().interrupt();
        try {
            PortfolioActionsSupport.BatchResult result = controller.resumeTargets(many);
            assertTrue(result.successes().size() < 20, "an interrupted run must not push on to the end");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aOneRowActionStillSaysWhatHappenedWithoutStoppingForAClick() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(paused("AAPL"));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleResumeAll();

        assertTrue(awaitUntil(() -> !gateway.toasts.isEmpty()),
                "no window for one row, so the toast is the whole report");
        assertEquals(0, gateway.progress.total, "one row is not worth a window");
        assertTrue(gateway.shownMessages.isEmpty(), "nothing failed, so nothing to dismiss");
    }

    @Test
    void aOneRowFailureIsStillPutInFrontOfTheOperator() throws Exception {
        ResumeRecordingService service = new ResumeRecordingService();
        service.failing = "AAPL-id";
        FakeGateway gateway = new FakeGateway(service);
        gateway.current = List.of(paused("AAPL"));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleResumeAll();

        assertTrue(awaitUntil(() -> !gateway.shownMessages.isEmpty()),
                "an order that did not go in is worth a dialog");
        assertTrue(gateway.toasts.isEmpty());
    }

    @Test
    void aRunWithNothingToDoNeverOpensAWindow() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleResumeAll();

        assertEquals(0, gateway.progress.total, "no targets, no window");
        assertTrue(gateway.progress.advanced.isEmpty());
    }

    @Test
    void whatFailedReachesTheWindowSoItStaysOpen() throws Exception {
        ResumeRecordingService service = new ResumeRecordingService();
        service.failing = "MSFT-id";
        FakeGateway gateway = new FakeGateway(service);
        gateway.current = List.of(paused("AAPL"), paused("MSFT"));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleResumeAll();

        assertTrue(gateway.progress.awaitFinish());
        assertEquals(1, gateway.progress.failures.size());
        assertTrue(gateway.progress.failures.getFirst().startsWith("MSFT"));
    }

    private static boolean awaitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int attempt = 0; attempt < 100; attempt++) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(50L);
        }
        return false;
    }

    private static ManagedStrategy paused(String symbol) {
        ManagedStrategy entry = managed(symbol);
        entry.strategy.setStatus(StrategyStatus.PAUSED);
        return entry;
    }

    /** Resumes without a broker behind it, and can be told to throw for one strategy. */
    private static final class ResumeRecordingService extends StrategyService {
        private String failing;

        private ResumeRecordingService() {
            super(null, null, null, null, null, true, StrategyMode.PAPER);
        }

        @Override
        public void resume(String strategyId) {
            if (strategyId.equals(failing)) {
                throw new IllegalStateException("broker unreachable");
            }
        }
    }

    @Test
    void thresholdSellSellsOnlyTheTickedRowsAndReportsUnderItsOwnName() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        ManagedStrategy winner = AverageDownTestEntries.position("WIN", 10, "10", "12");
        ManagedStrategy second = AverageDownTestEntries.position("TWO", 10, "10", "12");
        ManagedStrategy kept = AverageDownTestEntries.position("KEEP", 10, "10", "13");
        ManagedStrategy loser = AverageDownTestEntries.position("LOSE", 10, "10", "8");
        gateway.current = List.of(winner, second, kept, loser);
        ThresholdSellRule rule = new ThresholdSellRule(ThresholdSellRule.Side.PROFIT,
                ThresholdSellRule.Comparison.MORE_THAN, ThresholdSellRule.Unit.PERCENT, new BigDecimal("5"));
        gateway.thresholdChoice = Optional.of(new ThresholdSellSelection(
                rule, SellSubmissionType.MARKET, java.util.Set.of("WIN-id", "TWO-id", "LOSE-id")));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleSellByThreshold();

        assertTrue(gateway.progress.awaitFinish());
        assertEquals("Sell by Profit / Loss Threshold", gateway.progress.title);
        assertEquals(java.util.Set.of("WIN-id", "TWO-id"), new java.util.HashSet<>(gateway.soldStrategyIds),
                "KEEP was unticked and LOSE no longer matches the rule, so neither is sold");
        assertEquals(List.of(SellSubmissionType.MARKET, SellSubmissionType.MARKET), gateway.soldTypes);
    }

    @Test
    void thresholdSellDoesNothingWhenTheOperatorCancels() {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(AverageDownTestEntries.position("WIN", 10, "10", "12"));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleSellByThreshold();

        assertTrue(gateway.soldStrategyIds.isEmpty());
    }

    @Test
    void thresholdSellExplainsWhenThereIsNothingToSell() {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(AverageDownTestEntries.withWorkingSell(AverageDownTestEntries.position("BUSY", 10, "10", "12")));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleSellByThreshold();

        assertEquals(1, gateway.shownMessages.size());
        assertTrue(gateway.soldStrategyIds.isEmpty());
    }

    @Test
    void lossHarvestSellsOnlyTheTickedLosersThatStillFitInsideTheGains() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        ManagedStrategy big = AverageDownTestEntries.position("BIG", 10, "10", "5");      // -50
        ManagedStrategy mid = AverageDownTestEntries.position("MID", 10, "10", "8");      // -20 (under the minimum)
        ManagedStrategy small = AverageDownTestEntries.position("SMALL", 10, "10", "6.5"); // -35
        ManagedStrategy winner = AverageDownTestEntries.position("WIN", 10, "10", "12");
        gateway.current = List.of(big, mid, small, winner);
        gateway.harvestGains = new BigDecimal("60");
        gateway.harvestChoice = Optional.of(new LossHarvestSelection(
                SellSubmissionType.MARKET, java.util.Set.of("BIG-id", "SMALL-id", "WIN-id")));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        assertTrue(controller.handleLossHarvest(false));

        assertTrue(awaitUntil(() -> !gateway.soldStrategyIds.isEmpty()));
        assertEquals(java.util.List.of("BIG"), gateway.harvestPlansShown.get(0).sales().stream()
                        .map(ThresholdSellCandidates.Candidate::symbol).toList(),
                "BIG (-50) fits inside the $60 of gains; SMALL (-35) would push the total to $85");
        assertEquals(java.util.Set.of("BIG-id"), new java.util.HashSet<>(gateway.soldStrategyIds),
                "SMALL was ticked but does not fit, WIN is not a loser");
        assertEquals(List.of(SellSubmissionType.MARKET), gateway.soldTypes);
    }

    @Test
    void lossHarvestDropsALoserThatFellPastTheGainsWhileThePromptWasOpen() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        ManagedStrategy first = AverageDownTestEntries.position("ONE", 10, "10", "7");   // -30
        ManagedStrategy second = AverageDownTestEntries.position("TWO", 10, "10", "7.5"); // -25
        gateway.current = List.of(first, second);
        gateway.harvestGains = new BigDecimal("60");
        gateway.harvestChoice = Optional.of(new LossHarvestSelection(
                SellSubmissionType.LIMIT, java.util.Set.of("ONE-id", "TWO-id")));
        gateway.onHarvestChoice = () -> gateway.harvestGains = new BigDecimal("40");
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleLossHarvest(false);

        assertTrue(awaitUntil(() -> !gateway.soldStrategyIds.isEmpty()));
        assertEquals(java.util.Set.of("ONE-id"), new java.util.HashSet<>(gateway.soldStrategyIds),
                "the gains shrank to $40, so only the $30 loser still fits");
    }

    @Test
    void lossHarvestSellsTheLowConvictionLoserAndKeepsTheHighConvictionOne() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        ManagedStrategy strong = AverageDownTestEntries.position("STRONG", 10, "10", "5"); // -50, bigger loss
        ManagedStrategy weak = AverageDownTestEntries.position("WEAK", 10, "10", "6");     // -40
        gateway.current = List.of(strong, weak);
        gateway.harvestGains = new BigDecimal("60");
        gateway.convictions = java.util.Map.of(
                "STRONG", conviction("STRONG", 82, com.neuralarc.analytics.HoldConviction.Level.HIGH),
                "WEAK", conviction("WEAK", 22, com.neuralarc.analytics.HoldConviction.Level.LOW));
        gateway.harvestChoice = Optional.of(new LossHarvestSelection(SellSubmissionType.LIMIT, java.util.Set.of("WEAK-id")));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleLossHarvest(false);

        assertEquals(1, gateway.assessedSymbols.size(), "analysed once, before planning");
        assertEquals(java.util.Set.of("STRONG", "WEAK"), java.util.Set.copyOf(gateway.assessedSymbols.get(0)),
                "every loser is analysed");
        LossHarvestPlanner.Plan shown = gateway.harvestPlansShown.get(0);
        assertEquals(List.of("WEAK"), shown.sales().stream().map(ThresholdSellCandidates.Candidate::symbol).toList(),
                "the weak stock is sold although the strong one has the bigger loss");
        assertEquals(List.of("STRONG"), shown.kept().stream().map(decision -> decision.candidate().symbol()).toList());
        assertTrue(shown.rationale().contains("keeps STRONG"), shown.rationale());
        assertTrue(awaitUntil(() -> !gateway.soldStrategyIds.isEmpty()));
        assertEquals(java.util.Set.of("WEAK-id"), new java.util.HashSet<>(gateway.soldStrategyIds));
    }

    @Test
    void lossHarvestDoesNotAnalyseWhenNoLoserFitsInsideTheGains() {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(AverageDownTestEntries.position("BIG", 10, "10", "5")); // -50
        gateway.harvestGains = new BigDecimal("30");
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        assertFalse(controller.handleLossHarvest(true));
        assertTrue(gateway.assessedSymbols.isEmpty(), "no price history is fetched when nothing could be sold");
    }

    private static com.neuralarc.analytics.HoldConviction.Assessment conviction(
            String symbol, int score, com.neuralarc.analytics.HoldConviction.Level level) {
        return new com.neuralarc.analytics.HoldConviction.Assessment(symbol, score, level,
                List.of(new com.neuralarc.analytics.HoldConviction.Factor(score - 50, symbol + " test signal")), 250);
    }

    @Test
    void lossHarvestSellsAPositionRestingOnItsTargetSellAndEveryTickedRowPastTheGains() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        ManagedStrategy resting = AverageDownTestEntries.withWorkingTargetSell(
                AverageDownTestEntries.position("REST", 10, "10", "5"));     // -50
        ManagedStrategy other = AverageDownTestEntries.position("OTHER", 10, "10", "6"); // -40
        ManagedStrategy exiting = AverageDownTestEntries.withWorkingSell(
                AverageDownTestEntries.position("EXITING", 10, "10", "5"));
        gateway.current = List.of(resting, other, exiting);
        gateway.harvestGains = new BigDecimal("60");
        gateway.harvestChoice = Optional.of(new LossHarvestSelection(
                SellSubmissionType.LIMIT, java.util.Set.of("REST-id", "OTHER-id"), true));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleLossHarvest(false);

        assertTrue(awaitUntil(() -> gateway.soldStrategyIds.size() == 2));
        assertEquals(java.util.Set.of("REST-id", "OTHER-id"), new java.util.HashSet<>(gateway.soldStrategyIds));
        assertEquals(java.util.Set.of("REST", "OTHER"), gateway.harvestPlansShown.get(0).decisions().stream()
                        .map(decision -> decision.candidate().symbol()).collect(java.util.stream.Collectors.toSet()),
                "a position already being sold by another order is not offered");
        assertEquals(java.util.Set.of("REST", "OTHER"), new java.util.HashSet<>(gateway.harvestSalesRecorded),
                "each harvested symbol is remembered for the wash-sale warning");
    }

    @Test
    void theMenuListsSmallLosersEvenWhenNoneIsRecommendedButTheAutomaticPromptDoesNot() {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(AverageDownTestEntries.position("TINY", 1, "10", "8"));
        gateway.harvestGains = new BigDecimal("100");
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        assertFalse(controller.handleLossHarvest(true));
        assertTrue(gateway.harvestPlansShown.isEmpty());

        assertTrue(controller.handleLossHarvest(false));
        assertEquals(1, gateway.harvestPlansShown.get(0).decisions().size());
    }

    @Test
    void lossHarvestDoesNothingWhenTheOperatorSaysNotNow() {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(AverageDownTestEntries.position("BIG", 10, "10", "5"));
        gateway.harvestGains = new BigDecimal("100");
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        assertTrue(controller.handleLossHarvest(true), "the prompt was shown, so the day counts as prompted");

        assertTrue(gateway.soldStrategyIds.isEmpty());
    }

    @Test
    void automaticLossHarvestStaysSilentWithoutGainsButTheMenuExplains() {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(AverageDownTestEntries.position("BIG", 10, "10", "5"));
        gateway.harvestGains = new BigDecimal("-20");
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        assertFalse(controller.handleLossHarvest(true));
        assertTrue(gateway.shownMessages.isEmpty());
        assertTrue(gateway.harvestPlansShown.isEmpty());

        assertFalse(controller.handleLossHarvest(false));
        assertEquals(1, gateway.shownMessages.size());
        assertTrue(gateway.harvestPlansShown.isEmpty());
    }

    @Test
    void reconcileAddsTheMissingBrokerFillAfterTheOperatorApproves() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        ManagedStrategy rdw = AverageDownTestEntries.position("RDW", 4, "10", "11");
        rdw.setUntrackedShares(4);
        gateway.current = List.of(rdw);
        gateway.brokerHistory = List.of(new com.neuralarc.api.AlpacaOrderData("b1", "", "RDW", "buy", "market",
                BigDecimal.ZERO, new BigDecimal("10.50"), new BigDecimal("4"), "filled", "{}", java.time.Instant.now()));
        gateway.reconcileChoice = Optional.of(List.of());
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleReconcileFromBrokerFills();

        assertTrue(awaitUntil(() -> !gateway.savedOrders.isEmpty()), "the approved fix must be saved");
        assertEquals("b1", gateway.savedOrders.get(0).alpacaOrderId());
        assertEquals("RDW-id", gateway.savedOrders.get(0).strategyId());
        assertEquals(1, gateway.reconcileOffered.size());
    }

    @Test
    void reconcileSavesNothingWhenTheOperatorCancels() throws Exception {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        ManagedStrategy rdw = AverageDownTestEntries.position("RDW", 4, "10", "11");
        rdw.setUntrackedShares(4);
        gateway.current = List.of(rdw);
        gateway.brokerHistory = List.of(new com.neuralarc.api.AlpacaOrderData("b1", "", "RDW", "buy", "market",
                BigDecimal.ZERO, new BigDecimal("10.50"), new BigDecimal("4"), "filled", "{}", java.time.Instant.now()));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleReconcileFromBrokerFills();

        assertTrue(awaitUntil(() -> !gateway.reconcileOffered.isEmpty()), "the review should have been offered");
        assertTrue(gateway.savedOrders.isEmpty());
    }

    @Test
    void reconcileTellsTheOperatorWhenEveryPositionIsAlreadyExplained() {
        FakeGateway gateway = new FakeGateway(new ResumeRecordingService());
        gateway.current = List.of(AverageDownTestEntries.position("AAPL", 3, "10", "11"));
        PortfolioActionsController controller = new PortfolioActionsController(gateway);

        controller.handleReconcileFromBrokerFills();

        assertEquals(1, gateway.shownMessages.size());
        assertTrue(gateway.savedOrders.isEmpty());
    }

    private static final class FakeGateway implements PortfolioActionsController.Gateway {
        private final StrategyService service;
        private final java.util.List<String> logs = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final AtomicInteger activeSells = new AtomicInteger();
        private final AtomicInteger maxConcurrentSells = new AtomicInteger();
        private final CountDownLatch sellsEntered = new CountDownLatch(2);
        private final java.util.List<String> deletedPaperStrategyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final java.util.List<String> placedPendingStrategyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final java.util.List<String> cleanedGridStrategyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final java.util.List<String> readjustedPendingStrategyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final java.util.List<String> deletedPendingBaseBuyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final AtomicInteger activeSellTriggers = new AtomicInteger();
        private final AtomicInteger maxConcurrentSellTriggers = new AtomicInteger();
        private final CountDownLatch sellTriggersEntered = new CountDownLatch(2);
        private final java.util.List<String> updatedStrategyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private Optional<ThresholdSellSelection> thresholdChoice = Optional.empty();
        private BigDecimal harvestGains = BigDecimal.ZERO;
        private Optional<LossHarvestSelection> harvestChoice = Optional.empty();
        private Runnable onHarvestChoice = () -> { };
        private final List<LossHarvestPlanner.Plan> harvestPlansShown = new java.util.ArrayList<>();
        private java.util.Map<String, com.neuralarc.analytics.HoldConviction.Assessment> convictions = java.util.Map.of();
        private final List<List<String>> assessedSymbols = new java.util.ArrayList<>();
        private Optional<java.util.Set<CancelBuyOrdersSelection.Kind>> cancelBuyChoice = Optional.empty();
        private Optional<java.util.Set<CleanUpGridsSelection.Kind>> cleanUpChoice = Optional.empty();
        private java.util.List<com.neuralarc.api.AlpacaOrderData> brokerHistory = java.util.List.of();
        private final java.util.List<com.neuralarc.model.StrategyOrder> savedOrders = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private Optional<List<BrokerFillReconciler.Proposal>> reconcileChoice = Optional.empty();
        private List<BrokerFillReconciler.Proposal> reconcileOffered = List.of();
        private final java.util.List<String> soldStrategyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final java.util.List<SellSubmissionType> soldTypes = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private String marketBuyStrategyId;
        private int marketBuyQuantity;
        private String limitBuyStrategyId;
        private int limitBuyQuantity;
        private BigDecimal limitBuyPrice;
        private TimeInForce limitBuyTimeInForce;
        private StrategyMode selectedViewMode = StrategyMode.PAPER;
        private boolean blockSell;

        private FakeGateway(StrategyService service) {
            this.service = service;
        }

        private List<ManagedStrategy> allStrategies = List.of();
        private final java.util.List<String> deletedArchivedIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        @Override public List<ManagedStrategy> strategies() { return allStrategies; }
        @Override public StrategyService.ArchiveResult deleteArchivedPosition(String strategyId) {
            deletedArchivedIds.add(strategyId);
            return StrategyService.ArchiveResult.success(strategyId);
        }
        private List<ManagedStrategy> current = List.of();
        private final RecordingProgress progress = new RecordingProgress();
        @Override public List<ManagedStrategy> currentStrategies() { return current; }
        @Override public BulkProgressHandle beginBulkProgress(String title, int total) {
            progress.title = title;
            progress.total = total;
            return progress;
        }
        @Override public List<ManagedStrategy> scopedStrategies() { return scoped; }
        @Override public StrategyService strategyService() { return service; }
        @Override public StrategyService strategyServiceForMode(StrategyMode mode) { return service; }
        @Override public StrategyMode selectedViewMode() { return selectedViewMode; }
        private final java.util.List<String> archivedStrategyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final java.util.List<String> deletedHistoryStrategyIds = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        @Override public StrategyService.ArchiveResult archiveStrategy(String strategyId, String reason) {
            archivedStrategyIds.add(strategyId);
            return StrategyService.ArchiveResult.success(strategyId);
        }
        @Override public StrategyService.ArchiveResult deleteLocalTradeHistoryStrategy(String strategyId) {
            deletedHistoryStrategyIds.add(strategyId);
            return StrategyService.ArchiveResult.success(strategyId);
        }
        @Override public StrategyService.ArchiveResult deleteLocalPaperStrategy(String strategyId) {
            deletedPaperStrategyIds.add(strategyId);
            return StrategyService.ArchiveResult.success(strategyId);
        }
        @Override
        public StrategyService.StrategyCreationResult sellPosition(
                Strategy strategy,
                SellSubmissionType submissionType,
                StrategyService.SellExecutionSource executionSource
        ) {
            soldStrategyIds.add(strategy.id());
            soldTypes.add(submissionType);
            if (blockSell) {
                int current = activeSells.incrementAndGet();
                maxConcurrentSells.accumulateAndGet(current, Math::max);
                sellsEntered.countDown();
                try {
                    sellsEntered.await(1, TimeUnit.SECONDS);
                    Thread.sleep(50L);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } finally {
                    activeSells.decrementAndGet();
                }
            }
            return StrategyService.StrategyCreationResult.success(strategy.id(), "order", "alpaca", "client");
        }
        @Override
        public StrategyService.StrategyCreationResult placeSellTriggerOrder(
                Strategy strategy,
                StrategyService.SellExecutionSource executionSource
        ) {
            if (blockSell) {
                int current = activeSellTriggers.incrementAndGet();
                maxConcurrentSellTriggers.accumulateAndGet(current, Math::max);
                sellTriggersEntered.countDown();
                try {
                    sellTriggersEntered.await(1, TimeUnit.SECONDS);
                    Thread.sleep(50L);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } finally {
                    activeSellTriggers.decrementAndGet();
                }
            }
            return StrategyService.StrategyCreationResult.success(strategy.id(), "order", "alpaca", "client");
        }
        @Override
        public StrategyService.StrategyCreationResult placePendingBaseBuy(Strategy strategy) {
            placedPendingStrategyIds.add(strategy.id());
            return StrategyService.StrategyCreationResult.success(strategy.id(), "order", "alpaca", "client");
        }
        @Override
        public StrategyService.StrategyCreationResult readjustLosingPendingBaseBuy(ManagedStrategy entry) {
            readjustedPendingStrategyIds.add(entry.strategy.id());
            return StrategyService.StrategyCreationResult.success(entry.strategy.id(), "order", "alpaca", "client");
        }
        @Override public java.util.List<com.neuralarc.api.AlpacaOrderData> brokerOrderHistory(StrategyMode mode, String symbol, java.time.Instant after) {
            return brokerHistory;
        }
        @Override public void saveStrategyOrder(com.neuralarc.model.StrategyOrder order) { savedOrders.add(order); }
        @Override public Optional<List<BrokerFillReconciler.Proposal>> chooseBrokerFillFixes(List<BrokerFillReconciler.Proposal> proposals) {
            reconcileOffered = proposals;
            return reconcileChoice.isPresent() ? Optional.of(proposals) : Optional.empty();
        }
        @Override public Optional<java.util.Set<CancelBuyOrdersSelection.Kind>> chooseCancelBuyOrders(
                java.util.Map<CancelBuyOrdersSelection.Kind, Integer> counts) {
            return cancelBuyChoice;
        }
        @Override public Optional<java.util.Set<CleanUpGridsSelection.Kind>> chooseCleanUpGrids(
                java.util.Map<CleanUpGridsSelection.Kind, Integer> counts) {
            return cleanUpChoice;
        }
        @Override public Optional<ThresholdSellSelection> chooseThresholdSell(List<ManagedStrategy> scope) {
            return thresholdChoice;
        }
        @Override public BigDecimal realizedGainsYearToDate() {
            return harvestGains;
        }
        @Override public java.util.Map<String, com.neuralarc.analytics.HoldConviction.Assessment> assessHoldConviction(
                List<String> symbols) {
            assessedSymbols.add(List.copyOf(symbols));
            return convictions;
        }
        final List<String> harvestSalesRecorded = new java.util.concurrent.CopyOnWriteArrayList<>();
        @Override public void recordHarvestSale(com.neuralarc.model.Strategy strategy) {
            harvestSalesRecorded.add(strategy.symbol());
        }
        @Override public Optional<LossHarvestSelection> chooseLossHarvest(LossHarvestPlanner.Plan plan) {
            harvestPlansShown.add(plan);
            onHarvestChoice.run();
            return harvestChoice;
        }
        @Override public java.util.Optional<AverageLosingPositionsSelection> chooseAverageLosingPositions(List<ManagedStrategy> targets) {
            return java.util.Optional.empty();
        }
        @Override public Optional<BigDecimal> chooseSellProfitThresholdPercent(List<ManagedStrategy> targets) {
            return Optional.of(new BigDecimal("5.00"));
        }
        @Override public Optional<Strategy> updateStrategy(Strategy strategy) {
            updatedStrategyIds.add(strategy.id());
            return Optional.of(strategy);
        }
        @Override public StrategyService.StrategyCreationResult buyMoreAtMarket(Strategy strategy, int quantity) {
            marketBuyStrategyId = strategy.id();
            marketBuyQuantity = quantity;
            return StrategyService.StrategyCreationResult.success(strategy.id(), "order", "alpaca", "client");
        }
        @Override public StrategyService.StrategyCreationResult buyMoreAtLimit(
                Strategy strategy, int quantity, BigDecimal limitPrice, TimeInForce timeInForce) {
            limitBuyStrategyId = strategy.id();
            limitBuyQuantity = quantity;
            this.limitBuyPrice = limitPrice;
            this.limitBuyTimeInForce = timeInForce;
            return StrategyService.StrategyCreationResult.success(strategy.id(), "order", "alpaca", "client");
        }
        @Override
        public ManualPortfolioImportService.ImportResult importManualStocks(List<PortfolioStockImportDialog.ImportedStockDraft> drafts) {
            return new ManualPortfolioImportService.ImportResult(
                    drafts.stream().map(PortfolioStockImportDialog.ImportedStockDraft::symbol).toList(),
                    List.of()
            );
        }
        @Override public AlpacaMarketDataApi marketDataApiForMode(StrategyMode mode) { return null; }
        @Override public int defaultStrategyPollingSeconds() { return 60; }
        @Override public boolean defaultRepeatCycleAfterProfitExitEnabled() { return true; }
        @Override public boolean defaultResubmitOnExpiryEnabled() { return true; }
        @Override public boolean allowDuplicateSymbols() { return false; }
        @Override public String selectedWorkspaceForNewStrategy() { return null; }
        @Override public String selectedModeLabel() { return selectedViewMode == StrategyMode.LIVE ? "Live" : "Paper"; }
        @Override
        public StrategyService.ArchiveResult deletePendingBaseBuyStrategy(String strategyId) {
            deletedPendingBaseBuyIds.add(strategyId);
            return StrategyService.ArchiveResult.success(strategyId);
        }
        @Override
        public StrategyService.ArchiveResult deleteCleanableGridStrategy(String strategyId) {
            cleanedGridStrategyIds.add(strategyId);
            return StrategyService.ArchiveResult.success(strategyId);
        }
        @Override public JMenuItem createMenuItem(String text, String iconPath, Runnable action) { return new JMenuItem(text); }
        @Override public JMenuItem createMenuItem(String label, String description, String iconPath, Runnable action) {
            return new JMenuItem(label);
        }
        @Override public javax.swing.JMenu createSubMenu(String label, String iconPath) {
            return new javax.swing.JMenu(label);
        }
        private int confirmChoice = 0;
        private int confirmCalls;
        private boolean pollingPaused;
        private boolean pollingPausedThroughAllStocks;
        private List<ManagedStrategy> scoped = List.of();
        @Override public int confirm(Object message, String title, int optionType, int messageType) {
            confirmCalls++;
            return confirmChoice;
        }
        @Override public boolean pollingPausedForScope() { return pollingPaused; }
        @Override public boolean pollingPausedThroughAllStocks() { return pollingPausedThroughAllStocks; }
        @Override public void setPollingPausedForScope(boolean paused) { pollingPaused = paused; }
        @Override public String scopeDisplayName() { return "Swing"; }
        private final java.util.List<String> shownMessages =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private final java.util.List<String> toasts =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        @Override public void showMessage(Object message, String title, int messageType) {
            shownMessages.add(String.valueOf(message));
        }
        @Override public void showToast(String text, boolean warning) { toasts.add(text); }
        @Override public void syncStrategiesFromRepository() { }
        @Override public void refreshStrategyTableData() { }
        @Override public void updateSelectedStrategy() { }
        @Override public void refreshPanels() { }
        @Override public void updateStatusBar() { }
        @Override public void log(String message) { logs.add(message); }
        @Override public void actionStarted(String actionName) { }
        @Override public void actionCompleted(String actionName, String detail) { }
        @Override public void actionSkipped(String actionName, String reason) { }
        @Override public void actionCanceled(String actionName) { }
        @Override public void actionFailed(String actionName, String reason) { }
    }
}
