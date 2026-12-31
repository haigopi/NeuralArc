package com.neuralarc.service;

import com.neuralarc.api.AlpacaClient;
import com.neuralarc.api.AlpacaOrderData;
import com.neuralarc.api.AlpacaPositionData;
import com.neuralarc.model.*;
import com.neuralarc.util.Monetary;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class StrategyServiceTest {
    @Test
    void mapOrderStatusTreatsBrokerFailedAsInfrastructureFailure() {
        assertEquals(StrategyOrderStatus.FAILED, StrategyService.mapOrderStatus("failed"));
    }

    @Test
    void mapOrderStatusTreatsTransportFailureAsFailed() {
        assertEquals(StrategyOrderStatus.FAILED, StrategyService.mapOrderStatus("failed_transport"));
    }

    @Test
    void mapOrderStatusTreatsApiErrorAsFailed() {
        assertEquals(StrategyOrderStatus.FAILED, StrategyService.mapOrderStatus("api_error"));
    }

    @Test
    void mapOrderStatusTreatsStreamFillAsFilled() {
        assertEquals(StrategyOrderStatus.FILLED, StrategyService.mapOrderStatus("fill"));
    }

    @Test
    void mapOrderStatusTreatsStreamPartialFillAsPartiallyFilled() {
        assertEquals(StrategyOrderStatus.PARTIALLY_FILLED, StrategyService.mapOrderStatus("partial_fill"));
    }

    @Test
    void strategyValidationFailsForEmptySymbol() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        StrategyService service = service(strategies, orders, events, new FakeAlpacaClient());

        Strategy invalid = baseStrategy("", 10, new BigDecimal("8.00"));
        StrategyService.StrategyCreationResult result = service.createAndActivate(invalid);

        assertFalse(result.success());
        assertEquals(StrategyStatus.FAILED, strategies.findById(invalid.id()).orElseThrow().status());
    }

    @Test
    void initialOrderIsPlacedAfterSave() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        StrategyService.StrategyCreationResult result = service.createAndActivate(strategy);

        assertTrue(result.success(), result.error());
        Strategy stored = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, stored.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, stored.currentState());
        StrategyOrder initial = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).orElseThrow();
        assertEquals(StrategyOrderType.LIMIT, initial.orderType());
        assertTrue(initial.clientOrderId().startsWith("NA_PAPER_ALL_AAPL_BASE_BUY_"), initial.clientOrderId());
    }

    @Test
    void clientOrderIdEmbedsResolvedWorkspaceCode() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);
        service.setWorkspaceCodeResolver(workspaceId -> "w-1".equals(workspaceId) ? "ORB" : "ALL");

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setWorkspaceId("w-1");
        service.createAndActivate(strategy);

        StrategyOrder initial = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).orElseThrow();
        assertTrue(initial.clientOrderId().startsWith("NA_PAPER_ORB_AAPL_BASE_BUY_"), initial.clientOrderId());
    }

    @Test
    void initialOrderPersistsConfiguredTimeInForce() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setTimeInForce(TimeInForce.GTC);

        StrategyService.StrategyCreationResult result = service.createAndActivate(strategy);

        assertTrue(result.success());
        StrategyOrder initial = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).orElseThrow();
        assertEquals(TimeInForce.GTC, initial.timeInForce());
    }

    @Test
    void initialOrderUsesStrategyDialogConfigurationValues() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);
        StrategyConfig config = new StrategyConfig(
                "msft",
                new BigDecimal("412.34"),
                7,
                true,
                new BigDecimal("390.00"),
                true,
                new BigDecimal("450.00"),
                BigDecimal.ZERO,
                0,
                BigDecimal.ZERO,
                0,
                false,
                false,
                BigDecimal.ZERO,
                60,
                true,
                false,
                false,
                ProfitHoldType.PERCENT_TRAILING,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                false,
                ProfitControlMode.NONE,
                ThresholdType.PERCENTAGE,
                BigDecimal.ZERO,
                TrailingType.PERCENTAGE,
                BigDecimal.ZERO
        );
        Strategy strategy = Strategy.fromConfig("dialog-config-strategy", "MSFT Strategy", config, StrategyMode.PAPER);

        StrategyService.StrategyCreationResult result = service.createAndActivate(strategy);

        assertTrue(result.success());
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData submitted = alpaca.submittedOrders.getFirst();
        assertEquals("MSFT", submitted.symbol());
        assertEquals("buy", submitted.side());
        assertEquals("limit", submitted.type());
        assertEquals(new BigDecimal("412.34"), submitted.limitPrice());
        assertTrue(submitted.rawJson().contains("\"qty\":\"7\""));
    }

    @Test
    void initialBaseBuyCanBePlacedWhenMarketIsClosed() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca, new AlwaysClosedMarketHoursService());

        Strategy strategy = baseStrategy("ASML", 10, new BigDecimal("1366.10"));
        strategy.setMaxCapitalAllowed(new BigDecimal("20000.00"));
        strategy.setMaxTotalQuantity(100);
        StrategyService.StrategyCreationResult result = service.createAndActivate(strategy);

        assertTrue(result.success());
        assertEquals(1, alpaca.submittedOrders.size());
        assertTrue(orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isPresent());
    }

    @Test
    void liveModeBlockedWhenFlagDisabled() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        StrategyService service = service(strategies, orders, events, new FakeAlpacaClient());

        Strategy live = baseStrategy("AAPL", 1, new BigDecimal("10.00"));
        live.setMode(StrategyMode.LIVE);

        StrategyService.StrategyCreationResult result = service.createAndActivate(live);
        assertFalse(result.success());
        assertTrue(result.error().contains("LIVE mode is disabled"));
    }

    @Test
    void closePositionPlacesManualExitOrder() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("7"), new BigDecimal("8.00"), new BigDecimal("9.50"), "{}"));
        alpaca.latestPrice = new BigDecimal("9.50");
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategies.save(strategy);
        strategy.setStatus(StrategyStatus.ACTIVE);

        StrategyService.StrategyCreationResult result = service.closePosition(strategy.id());

        assertTrue(result.success());
        assertTrue(orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_EXIT).isPresent());
    }

    @Test
    void closePositionReportsASellTheBrokerRefused() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("7"), new BigDecimal("8.00"), new BigDecimal("9.50"), "{}"));
        alpaca.rejectLimitSellsAsInactive = true;
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.closePosition(strategy.id());

        assertTrue(!result.success() && result.error().contains("not active"), result.error());
        assertTrue(strategies.findById(strategy.id()).orElseThrow().currentState() != StrategyLifecycleState.SELL_PLACED);
    }

    @Test
    void closePositionWithMarketTypeSubmitsMarketSellOrder() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("7"), new BigDecimal("8.00"), new BigDecimal("9.50"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.closePosition(strategy.id(), SellSubmissionType.MARKET);

        assertTrue(result.success());
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData submitted = alpaca.submittedOrders.getFirst();
        assertEquals("sell", submitted.side());
        assertEquals("market", submitted.type());
        StrategyOrder local = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_EXIT).orElseThrow();
        assertEquals(StrategyOrderType.MARKET, local.orderType());
        assertEquals(0, local.limitPrice().compareTo(BigDecimal.ZERO));
    }

    @Test
    void placeSellTriggerOrderSubmitsGtcLimitSellAtTargetPrice() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("7"), new BigDecimal("8.00"), new BigDecimal("9.50"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setTargetSellEnabled(true);
        strategy.setTargetSellPrice(new BigDecimal("11.25"));
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.placeSellTriggerOrder(strategy.id());

        assertTrue(result.success());
        StrategyOrder local = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();
        assertEquals(StrategyOrderType.LIMIT, local.orderType());
        assertEquals(new BigDecimal("11.25"), local.limitPrice());
        assertEquals(TimeInForce.GTC, local.timeInForce());
        assertEquals(TimeInForce.GTC, alpaca.lastSubmittedLimitSellTimeInForce);
    }

    @Test
    void buyMoreAtMarketSubmitsAndPersistsManualBuyOrderForInputQuantity() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.buyMoreAtMarket(strategy.id(), 4);

        assertTrue(result.success());
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData submitted = alpaca.submittedOrders.getFirst();
        assertEquals("buy", submitted.side());
        assertEquals("market", submitted.type());
        assertTrue(submitted.clientOrderId().startsWith("NA_PAPER_ALL_AAPL_MANUAL_BUY_"), submitted.clientOrderId());
        StrategyOrder local = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_BUY).orElseThrow();
        assertEquals(StrategyOrderSide.BUY, local.side());
        assertEquals(StrategyOrderType.MARKET, local.orderType());
        assertTrue(submitted.rawJson().contains("\"qty\":\"4\""));
        assertEquals(0, new BigDecimal("4").compareTo(local.requestedQuantity()));
        Strategy stored = strategies.findById(strategy.id()).orElseThrow();
        assertEquals("MANUAL_BUY", stored.lastTriggeredRuleType());
        assertEquals(submitted.orderId(), stored.latestAlpacaOrderId());
    }

    @Test
    void buyMoreAtLimitSubmitsAndPersistsManualLimitBuyOrder() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.buyMoreAtLimit(strategy.id(), 7, new BigDecimal("8.25"));

        assertTrue(result.success());
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData submitted = alpaca.submittedOrders.getFirst();
        assertEquals("buy", submitted.side());
        assertEquals("limit", submitted.type());
        assertEquals(0, new BigDecimal("8.25").compareTo(submitted.limitPrice()));
        StrategyOrder local = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_BUY).orElseThrow();
        assertEquals(StrategyOrderSide.BUY, local.side());
        assertEquals(StrategyOrderType.LIMIT, local.orderType());
        assertEquals(0, new BigDecimal("8.25").compareTo(local.limitPrice()));
        assertEquals(0, new BigDecimal("7").compareTo(local.requestedQuantity()));
        Strategy stored = strategies.findById(strategy.id()).orElseThrow();
        assertEquals("MANUAL_BUY", stored.lastTriggeredRuleType());
        assertEquals(submitted.orderId(), stored.latestAlpacaOrderId());
    }

    private static StrategyOrder pendingOrder(Strategy strategy, StrategyStage stage, String brokerOrderId) {
        return new StrategyOrder(UUID.randomUUID().toString(), strategy.id(), stage, brokerOrderId, "client-" + brokerOrderId,
                strategy.symbol(), StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now().minusSeconds(3600), Instant.now().minusSeconds(3600), null, "{}");
    }

    @Test
    void deletingAStrategyCancelsALiveOrderThatTheOpenOrdersListDoesNotShow() {
        // Cancelling only what the list shows left a queued order working at the broker, with nothing owning it.
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);
        orders.save(pendingOrder(strategy, StrategyStage.BASE_BUY, "ord-queued"));

        service.delete(strategy.id());

        assertTrue(alpaca.canceledOrderIds.contains("ord-queued"), "cancelled by its own id");
    }

    @Test
    void anEntryTheBrokerStillHasLiveIsNotRepostedWhenItsRecordLooksExpired() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData(
                "AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("8.50"), "{}"));
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("ord-live");
        strategy.setLastTriggeredRuleType("MANUAL_BUY");
        strategy.setResubmitOnExpiryEnabled(true);
        strategies.save(strategy);
        StrategyOrder pending = pendingOrder(strategy, StrategyStage.MANUAL_BUY, "ord-live");
        orders.save(pending);
        alpaca.liveOrdersById.put("ord-live", new AlpacaOrderData("ord-live", "client-ord-live", "AAPL", "buy", "limit",
                new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{}"));

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertFalse(result.success());
        assertTrue(result.error().contains("still working at the broker"), result.error());
        assertEquals(0, alpaca.submittedOrders.size(), "no second order alongside the live one");
        assertTrue(orders.findByStrategyId(strategy.id()).get(0).isPending(), "the live order's record is untouched");
    }

    @Test
    void theSameManualBuyClickedTwiceIsSentOnce() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);

        StrategyService.StrategyCreationResult first = service.buyMoreAtLimit(strategy.id(), 7, new BigDecimal("8.25"));
        StrategyService.StrategyCreationResult second = service.buyMoreAtLimit(strategy.id(), 7, new BigDecimal("8.25"));

        assertTrue(first.success());
        assertFalse(second.success());
        assertTrue(second.error().contains("not sending it twice"), second.error());
        assertEquals(1, alpaca.submittedOrders.size());
    }

    @Test
    void aDifferentManualBuyIsNotMistakenForADoubleClick() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);

        assertTrue(service.buyMoreAtLimit(strategy.id(), 7, new BigDecimal("8.25")).success());
        assertTrue(service.buyMoreAtLimit(strategy.id(), 5, new BigDecimal("8.25")).success(), "another size");
        assertTrue(service.buyMoreAtLimit(strategy.id(), 7, new BigDecimal("8.10")).success(), "another price");
        assertEquals(3, alpaca.submittedOrders.size());
    }

    @Test
    void buyMoreAtLimitCanEnableAutoRepositionAfterExpiry() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setResubmitOnExpiryEnabled(false);
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.buyMoreAtLimit(
                strategy.id(), 7, new BigDecimal("8.25"), true);

        assertTrue(result.success());
        assertTrue(strategies.findById(strategy.id()).orElseThrow().resubmitOnExpiryEnabled());
    }

    @Test
    void buyMoreAtLimitSendsTheRequestedTimeInForceToTheBroker() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.buyMoreAtLimit(
                strategy.id(), 7, new BigDecimal("8.25"), false, TimeInForce.GTC);

        assertTrue(result.success());
        assertEquals(TimeInForce.GTC, alpaca.lastSubmittedLimitBuyTimeInForce);
        assertEquals(TimeInForce.GTC, orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.MANUAL_BUY)
                .findFirst()
                .orElseThrow()
                .timeInForce());
    }

    @Test
    void buyMoreAtLimitDefaultsToDayWhenNoTimeInForceIsRequested() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);

        service.buyMoreAtLimit(strategy.id(), 7, new BigDecimal("8.25"));

        assertEquals(TimeInForce.DAY, alpaca.lastSubmittedLimitBuyTimeInForce);
    }

    @Test
    void repositionExpiredStrategyResubmitsManualLimitBuyWhenSelectedForAutoReposition() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData(
                "AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("8.50"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-manual");
        strategy.setLastTriggeredRuleType("MANUAL_BUY");
        strategy.setResubmitOnExpiryEnabled(true);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.MANUAL_BUY,
                "expired-manual", "client-manual", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.25"), BigDecimal.ZERO,
                new BigDecimal("7"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.CANCELED,
                Instant.now().minusSeconds(120), Instant.now().minusSeconds(60), null, "{}"
        ));

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertTrue(result.success(), result.error());
        StrategyOrder resubmitted = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_BUY).orElseThrow();
        assertEquals(0, new BigDecimal("8.25").compareTo(resubmitted.limitPrice()));
        assertEquals(0, new BigDecimal("7").compareTo(resubmitted.requestedQuantity()));
        assertEquals("ord-1", resubmitted.alpacaOrderId());
        Strategy updated = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_FILLED, updated.currentState());
    }

    @Test
    void repositionExpiredStrategyCanSubmitMarketBuy() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-base");
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(
                strategy.id(),
                RepositionSubmissionType.MARKET_BUY
        );

        assertTrue(result.success(), result.error());
        StrategyOrder submitted = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_BUY).orElseThrow();
        assertEquals(StrategyOrderType.MARKET, submitted.orderType());
        assertEquals(0, new BigDecimal("10").compareTo(submitted.requestedQuantity()));
        Strategy updated = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertEquals("MANUAL_BUY", updated.lastTriggeredRuleType());
    }

    @Test
    void buyMoreAtLimitPersistsRejectedManualBuyAsFailedResult() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.rejectBuyOrdersWithSessionMessage = true;
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.buyMoreAtLimit(strategy.id(), 7, new BigDecimal("8.25"));

        assertFalse(result.success());
        assertTrue(result.error().contains("Manual limit buy failed"));
        StrategyOrder local = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_BUY).orElseThrow();
        assertEquals(StrategyOrderStatus.REJECTED, local.status());
        assertEquals(StrategyOrderSide.BUY, local.side());
        assertEquals(StrategyOrderType.LIMIT, local.orderType());
        Strategy stored = strategies.findById(strategy.id()).orElseThrow();
        assertEquals("MANUAL_BUY", stored.lastTriggeredRuleType());
        assertEquals("rejected", stored.latestOrderStatus());
        assertTrue(stored.lastError().contains("Manual limit buy failed"));
    }

    @Test
    void buyMoreAtLimitReactivatesCompletedStrategyAfterSubmission() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.COMPLETED);
        strategy.setCurrentState(StrategyLifecycleState.COMPLETED);
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result =
                service.buyMoreAtLimit(strategy.id(), 7, new BigDecimal("8.25"));

        assertTrue(result.success(), result.error());
        Strategy stored = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, stored.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_FILLED, stored.currentState());
        assertEquals("MANUAL_BUY", stored.lastTriggeredRuleType());
        StrategyOrder order = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_BUY).orElseThrow();
        assertEquals(StrategyOrderType.LIMIT, order.orderType());
        assertEquals(0, new BigDecimal("8.25").compareTo(order.limitPrice()));
    }

    @Test
    void closePositionPersistsSellExecutionSourceForTradeHistoryClassification() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("7"), new BigDecimal("8.00"), new BigDecimal("9.50"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.closePosition(
                strategy.id(),
                SellSubmissionType.MARKET,
                StrategyService.SellExecutionSource.PORTFOLIO_CAPTURE
        );

        assertTrue(result.success());
        StrategyOrder local = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.MANUAL_EXIT).orElseThrow();
        assertTrue(local.rawResponseJson().contains("\"" + StrategyService.EXIT_SOURCE_JSON_KEY + "\":\"PORTFOLIO_CAPTURE\""));
        assertTrue(local.rawResponseJson().contains("\"" + StrategyService.EXIT_SUBMISSION_TYPE_JSON_KEY + "\":\"MARKET\""));
    }

    @Test
    void closePositionFailsWhenStrategyDoesNotExist() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        StrategyService service = service(strategies, orders, events, new FakeAlpacaClient());

        StrategyService.StrategyCreationResult result = service.closePosition("missing-strategy-id");

        assertFalse(result.success());
        assertTrue(result.error().contains("Strategy not found"));
    }

    @Test
    void closePositionFallsBackToLatestPriceWhenPositionMarketPriceMissing() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("3"), new BigDecimal("8.00"), BigDecimal.ZERO, "{}"));
        alpaca.latestPrice = new BigDecimal("9.25");
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.closePosition(strategy.id());

        assertTrue(result.success());
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData submitted = alpaca.submittedOrders.getFirst();
        assertEquals(new BigDecimal("9.25"), submitted.limitPrice());
    }

    @Test
    void closePositionCancelsPendingOrdersBeforeSubmittingManualExit() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("3"), new BigDecimal("8.00"), new BigDecimal("9.25"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategies.save(strategy);
        StrategyOrder pendingSell = new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                StrategyStage.TARGET_SELL,
                "pending-sell",
                "pending-client",
                "AAPL",
                StrategyOrderSide.SELL,
                StrategyOrderType.LIMIT,
                new BigDecimal("10.00"),
                BigDecimal.ZERO,
                new BigDecimal("3"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(),
                Instant.now(),
                null,
                "{}"
        );
        orders.save(pendingSell);
        alpaca.openOrders.add(new AlpacaOrderData(
                "pending-sell",
                "pending-client",
                "AAPL",
                "sell",
                "limit",
                new BigDecimal("10.00"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                "new",
                "{}"
        ));

        StrategyService.StrategyCreationResult result = service.closePosition(strategy.id());

        assertTrue(result.success());
        assertEquals(List.of("pending-sell"), alpaca.canceledOrderIds);
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByAlpacaOrderId("pending-sell").orElseThrow().status());
        assertEquals(1, alpaca.submittedOrders.size());
        assertEquals("limit", alpaca.submittedOrders.getFirst().type());
        assertEquals(new BigDecimal("9.25"), alpaca.submittedOrders.getFirst().limitPrice());
    }

    @Test
    void pauseCancelsAcceptedOpenOrdersInAlpaca() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);
        StrategyOrder order = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-1", "client-1", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        orders.save(order);
        alpaca.openOrders.add(new AlpacaOrderData("ord-1", "client-1", "AAPL", "buy", "limit", new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"10\"}"));

        service.pause(strategy.id());

        assertTrue(alpaca.canceledOrderIds.contains("ord-1"));
        Strategy paused = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.PAUSED, paused.status());
        assertEquals(PauseReason.MANUAL_LIMIT_BUY_CANCELED, paused.pauseReason());
    }

    @Test
    void resumeResubmitsBaseBuyWhenPausedOrderWasCanceled() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);
        StrategyOrder originalOrder = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-1", "client-1", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        orders.save(originalOrder);
        alpaca.openOrders.add(new AlpacaOrderData("ord-1", "client-1", "AAPL", "buy", "limit", new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"10\"}"));

        service.pause(strategy.id());
        service.resume(strategy.id());

        assertTrue(alpaca.canceledOrderIds.contains("ord-1"));
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData resubmitted = alpaca.submittedOrders.getLast();
        assertEquals("AAPL", resubmitted.symbol());
        assertEquals("buy", resubmitted.side());
        assertEquals(StrategyStatus.ACTIVE, strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void resumeRestoresLifecycleStateBeforePause() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca, new AlwaysClosedMarketHoursService());

        Strategy strategy = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategy.setResumeStateBeforePause(StrategyLifecycleState.BUY_LIMIT_1_PLACED);
        strategy.setPauseReason(PauseReason.USER_PAUSED);
        strategies.save(strategy);

        service.resume(strategy.id());

        Strategy resumed = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, resumed.status());
        assertEquals(StrategyLifecycleState.BUY_LIMIT_1_PLACED, resumed.currentState());
        assertEquals(PauseReason.MANUAL_MARKET_CLOSED_OVERRIDE, resumed.pauseReason());
    }

    @Test
    void manualResumeDuringMarketCloseIsNotOverwrittenByAutoPause() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca, new AlwaysClosedMarketHoursService());

        Strategy strategy = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategy.setResumeStateBeforePause(StrategyLifecycleState.BUY_LIMIT_1_PLACED);
        strategy.setPauseReason(PauseReason.AUTO_MARKET_CLOSED);
        strategies.save(strategy);

        service.resume(strategy.id());
        service.autoPauseForMarketClose(strategy.id(), "Strategy auto-paused because market is closed");

        Strategy resumed = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, resumed.status());
        assertEquals(StrategyLifecycleState.BUY_LIMIT_1_PLACED, resumed.currentState());
        assertEquals(PauseReason.MANUAL_MARKET_CLOSED_OVERRIDE, resumed.pauseReason());
        assertTrue(alpaca.submittedOrders.isEmpty());
    }

    @Test
    void autoResumeFromMarketCloseSkipsManuallyCanceledStrategies() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca, new AlwaysOpenMarketHoursService());

        Strategy strategy = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategy.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);
        strategies.save(strategy);

        service.autoResumeFromMarketClose(strategy.id(), "Strategy auto-resumed because market is open");

        Strategy after = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.PAUSED, after.status());
        assertEquals(PauseReason.MANUAL_LIMIT_BUY_CANCELED, after.pauseReason());
        assertTrue(alpaca.submittedOrders.isEmpty());
    }

    @Test
    void staleRestartFailureIsRecoveredAfterProfitableExit() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.empty();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("TSLA", 10, new BigDecimal("373.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLastError("Projected quantity exceeds maxTotalQuantity");
        strategy.setRestartAfterExitEnabled(true);
        strategies.save(strategy);

        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "base", "client-base", "TSLA",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("373.00"), BigDecimal.ZERO,
                new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("372.85"), StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"
        ));
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL, "sell", "client-sell", "TSLA",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal("392.17"), BigDecimal.ZERO,
                new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("392.36"), StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"
        ));
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BUY_LIMIT_1, "stale-buy", "client-stale", "TSLA",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("370.00"), BigDecimal.ZERO,
                new BigDecimal("5"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));
        alpaca.openOrders.add(new AlpacaOrderData("stale-buy", "client-stale", "TSLA", "buy", "limit",
                new BigDecimal("370.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{\"qty\":\"5\"}"));

        Strategy recovered = service.recoverStaleRestartFailure(strategy.id()).orElseThrow();

        assertEquals(StrategyStatus.ACTIVE, recovered.status());
        assertEquals(StrategyLifecycleState.CREATED, recovered.currentState());
        assertTrue(recovered.lastError() == null || recovered.lastError().isBlank());
        assertTrue(alpaca.canceledOrderIds.contains("stale-buy"));
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByAlpacaOrderId("stale-buy").orElseThrow().status());
    }

    @Test
    void updateActiveStrategyCancelsOpenOrdersAndRecreatesWithUpdatedConfig() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategies.save(strategy);

        StrategyOrder pending = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-1", "client-1", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        orders.save(pending);
        alpaca.openOrders.add(new AlpacaOrderData("ord-1", "client-1", "AAPL", "buy", "limit", new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"10\"}"));

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(strategy.currentState());

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        assertTrue(alpaca.canceledOrderIds.contains("ord-1"));
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData recreated = alpaca.submittedOrders.getFirst();
        assertEquals(new BigDecimal("7.50"), recreated.limitPrice());
        assertTrue(recreated.rawJson().contains("\"10\""));

        StrategyOrder canceledLocal = orders.findByClientOrderId("client-1").orElseThrow();
        assertEquals(StrategyOrderStatus.CANCELED, canceledLocal.status());
    }

    @Test
    void updateHeldPositionReplacesTheWorkingLossLevelBuyWithTheEditedValues() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("7.50"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BUY_LIMIT_1_PLACED);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-base", "client-base", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), new BigDecimal("8.00"),
                new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ZERO, StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"));
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BUY_LIMIT_1, "ord-l1", "client-l1", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("6.00"), BigDecimal.ZERO,
                new BigDecimal("5"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"));
        alpaca.openOrders.add(new AlpacaOrderData("ord-l1", "client-l1", "AAPL", "buy", "limit",
                new BigDecimal("6.00"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"5\"}"));

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("8.00"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.BUY_LIMIT_1_PLACED);
        updated.setBuyLimit1Price(new BigDecimal("6.50"));
        updated.setBuyLimit1Quantity(4);

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        assertTrue(alpaca.canceledOrderIds.contains("ord-l1"));
        assertEquals(1, alpaca.submittedOrders.size(), "the loss-level buy must be put back, not left to a later trigger");
        assertEquals(new BigDecimal("6.50"), alpaca.submittedOrders.getFirst().limitPrice());
        assertTrue(alpaca.submittedOrders.getFirst().rawJson().contains("\"qty\":\"4\""));
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByClientOrderId("client-l1").orElseThrow().status());
        assertEquals(StrategyOrderStatus.SUBMITTED,
                orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).orElseThrow().status());
    }

    @Test
    void savingALossLevelBeyondTheCapsStillPlacesItImmediately() {
        // NBIS: the edit saved, but the caps silently refused the new level, so nothing reached the broker.
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.00"), "{}"));
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-base", "client-base", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), new BigDecimal("8.00"),
                new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ZERO, StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"));

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("8.00"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        updated.setLossBuyLevelsEnabled(true);
        updated.setMaxTotalQuantity(10);
        updated.setMaxCapitalAllowed(new BigDecimal("80.00"));
        updated.setBuyLimit1Price(new BigDecimal("6.50"));
        updated.setBuyLimit1Quantity(50);

        assertTrue(service.updateStrategy(updated).isPresent(), "loss levels never make a saved configuration invalid");
        assertEquals(1, alpaca.submittedOrders.size());
        assertTrue(alpaca.submittedOrders.getFirst().rawJson().contains("\"qty\":\"50\""));
    }

    private StrategyOrder workingSell(Strategy strategy, StrategyStage stage, String price, String suffix) {
        return new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), stage, "ord-" + suffix, "client-" + suffix, "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal(price), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}");
    }

    private StrategyService heldPositionWithSell(
            InMemoryStrategyRepository strategies, InMemoryOrderRepository orders, FakeAlpacaClient alpaca,
            Strategy strategy, StrategyStage stage, String price) {
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("8.50"), "{}"));
        alpaca.latestPrice = new BigDecimal("8.50");
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-base", "client-base", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), new BigDecimal("8.00"),
                new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ZERO, StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"));
        orders.save(workingSell(strategy, stage, price, "sell"));
        alpaca.openOrders.add(new AlpacaOrderData("ord-sell", "client-sell", "AAPL", "sell", "limit",
                new BigDecimal(price), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"10\"}"));
        return service(strategies, orders, new InMemoryEventRepository(), alpaca);
    }

    @Test
    void updateHeldPositionReplacesTheWorkingTargetSellAtTheEditedTarget() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        StrategyService service = heldPositionWithSell(strategies, orders, alpaca, strategy, StrategyStage.TARGET_SELL, "10.00");

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("8.00"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        updated.setTargetSellEnabled(true);
        updated.setTargetSellPrice(new BigDecimal("11.00"));

        assertTrue(service.updateStrategy(updated).isPresent());

        assertTrue(alpaca.canceledOrderIds.contains("ord-sell"));
        List<AlpacaOrderData> sells = alpaca.submittedOrders.stream().filter(order -> "sell".equals(order.side())).toList();
        assertEquals(1, sells.size(), "the cancelled sell must come back, once");
        assertEquals(new BigDecimal("11.00"), sells.getFirst().limitPrice());
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByClientOrderId("client-sell").orElseThrow().status());
    }

    @Test
    void updateCancelsOnlyThisPositionsOrdersNotOtherWorkspacesInTheSameSymbol() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        StrategyService service = heldPositionWithSell(strategies, orders, alpaca, strategy, StrategyStage.TARGET_SELL, "10.00");
        // Another workspace's working sell on the same symbol: no record under this strategy.
        alpaca.openOrders.add(new AlpacaOrderData("ord-other", "client-other-workspace", "AAPL", "sell", "limit",
                new BigDecimal("12.00"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"5\"}"));

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("8.00"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        updated.setTargetSellEnabled(true);
        updated.setTargetSellPrice(new BigDecimal("11.00"));

        assertTrue(service.updateStrategy(updated).isPresent());

        assertTrue(alpaca.canceledOrderIds.contains("ord-sell"));
        assertFalse(alpaca.canceledOrderIds.contains("ord-other"), "another workspace's order must be left alone");
    }

    @Test
    void pauseCancelsOnlyThisPositionsOrdersNotOtherWorkspacesInTheSameSymbol() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        StrategyService service = heldPositionWithSell(strategies, orders, alpaca, strategy, StrategyStage.TARGET_SELL, "10.00");
        alpaca.openOrders.add(new AlpacaOrderData("ord-other", "client-other-workspace", "AAPL", "sell", "limit",
                new BigDecimal("12.00"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"5\"}"));

        service.pause(strategy.id());

        assertTrue(alpaca.canceledOrderIds.contains("ord-sell"));
        assertFalse(alpaca.canceledOrderIds.contains("ord-other"), "another workspace's order must be left alone");
    }

    @Test
    void deleteOfABrokerOnlyPositionStillCancelsItsOrdersBySymbol() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy imported = baseStrategy("NIO", 5, new BigDecimal("6.21"));
        imported.setStatus(StrategyStatus.ACTIVE);
        strategies.save(imported);
        alpaca.openOrders.add(new AlpacaOrderData("ord-remote", "client-remote", "NIO", "buy", "limit",
                new BigDecimal("6.21"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"5\"}"));

        service.delete(imported.id());

        assertTrue(alpaca.canceledOrderIds.contains("ord-remote"),
                "no records and no other position on the symbol: the symbol's orders are this one's");
    }

    @Test
    void updateHeldPositionPutsAManualSellBackAtItsOwnPrice() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        StrategyService service = heldPositionWithSell(strategies, orders, alpaca, strategy, StrategyStage.MANUAL_EXIT, "9.25");

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("8.00"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        updated.setTargetSellPrice(new BigDecimal("11.00"));

        assertTrue(service.updateStrategy(updated).isPresent());

        List<AlpacaOrderData> sells = alpaca.submittedOrders.stream().filter(order -> "sell".equals(order.side())).toList();
        assertEquals(1, sells.size());
        assertEquals(new BigDecimal("9.25"), sells.getFirst().limitPrice(), "an operator's own sell price is not rewritten by a target edit");
    }

    @Test
    void updateHeldPositionRestsTheNextLossLevelBuyAtItsPrice() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("7.90"), "{}"));
        alpaca.latestPrice = new BigDecimal("7.90");
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-base", "client-base", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), new BigDecimal("8.00"),
                new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ZERO, StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"));

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("8.00"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        updated.setBuyLimit1Price(new BigDecimal("6.50"));

        service.updateStrategy(updated);

        List<AlpacaOrderData> buys = alpaca.submittedOrders.stream().filter(order -> "buy".equals(order.side())).toList();
        assertEquals(1, buys.size(), "the next level rests at the broker before the price reaches it");
        assertEquals(0, new BigDecimal("6.50").compareTo(buys.get(0).limitPrice()));
    }

    @Test
    void updateActiveStrategyDuringMarketCloseKeepsManualMarketClosedOverride() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca, new AlwaysClosedMarketHoursService());

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategy.setPauseReason(PauseReason.NONE);
        strategies.save(strategy);

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, persisted.currentState());
        assertEquals(PauseReason.NONE, persisted.pauseReason());
        assertEquals(1, alpaca.submittedOrders.size());
    }

    @Test
    void updateActiveStrategyQueuesForOpenWhenBrokerRejectsClosedSession() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.rejectBuyOrdersWithSessionMessage = true;
        StrategyService service = service(strategies, orders, events, alpaca, new AlwaysClosedMarketHoursService());

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategies.save(strategy);

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.QUEUED_FOR_OPEN, persisted.currentState());
        assertTrue(persisted.lastError() == null || persisted.lastError().isBlank());
    }

    @Test
    void updateExpiredClosedStrategyStartsNewBaseBuyCycle() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-order");
        strategy.setLossBuyLevelsEnabled(false);
        strategy.setMaxCapitalAllowed(new BigDecimal("100.00"));
        strategies.save(strategy);
        StrategyOrder staleLocalPending = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "expired-order", "expired-client", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        orders.save(staleLocalPending);

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.FAILED);
        updated.setCurrentState(StrategyLifecycleState.FAILED);
        updated.setLatestOrderStatus("expired");
        updated.setLatestAlpacaOrderId("expired-order");
        updated.setLossBuyLevelsEnabled(false);
        updated.setMaxCapitalAllowed(new BigDecimal("100.00"));

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, persisted.currentState());
        assertEquals("new", persisted.latestOrderStatus());
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData submitted = alpaca.submittedOrders.getFirst();
        assertEquals("buy", submitted.side());
        assertEquals(new BigDecimal("7.50"), submitted.limitPrice());
        assertTrue(strategies.findActive().stream().anyMatch(active -> active.id().equals(strategy.id())));
        StrategyOrder localOrder = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).orElseThrow();
        assertEquals(StrategyOrderStatus.SUBMITTED, localOrder.status());
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByClientOrderId("expired-client").orElseThrow().status());
    }

    @Test
    void updatePositionClosedCanceledStrategyStartsNewBaseBuyCycle() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("canceled");
        strategies.save(strategy);

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.FAILED);
        updated.setCurrentState(StrategyLifecycleState.FAILED);
        updated.setLatestOrderStatus("canceled");

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, persisted.currentState());
        assertEquals("new", persisted.latestOrderStatus());
        assertEquals(1, alpaca.submittedOrders.size());
    }

    @Test
    void repositionExpiredStrategyStartsNewBaseBuyCycle() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-order");
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertTrue(result.success());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, persisted.currentState());
        assertEquals("new", persisted.latestOrderStatus());
        assertEquals(1, alpaca.submittedOrders.size());
    }

    @Test
    void repositionExpiredStrategyAppliesSelectedTimeInForce() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-order");
        strategy.setTimeInForce(TimeInForce.DAY);
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(
                strategy.id(),
                RepositionSubmissionType.LIMIT_BUY,
                TimeInForce.GTC
        );

        assertTrue(result.success(), result.error());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(TimeInForce.GTC, persisted.timeInForce());
        assertEquals(TimeInForce.GTC, alpaca.lastSubmittedLimitBuyTimeInForce);
    }

    @Test
    void repositionExpiredStrategyResubmitsActivePendingBaseBuy() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-order");
        strategy.setResubmitOnExpiryEnabled(true);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "expired-order", "expired-client", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertTrue(result.success(), result.error());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, persisted.currentState());
        assertEquals("new", persisted.latestOrderStatus());
        assertEquals(1, alpaca.submittedOrders.size());
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByClientOrderId("expired-client").orElseThrow().status());
    }

    @Test
    void repositionExpiredManualBaseBuyKeepsTheTypedPriceWhenItIsNotAboveTheMarket() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.latestPrice = new BigDecimal("10.63");
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("RGNX", 10, new BigDecimal("10.63"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-order");
        strategy.setResubmitOnExpiryEnabled(true);
        strategy.setBaseBuyRepostReductionPercent(new BigDecimal("2.00"));
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "expired-order", "expired-client", "RGNX",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("10.63"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertTrue(result.success(), result.error());
        StrategyOrder submitted = orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).orElseThrow();
        assertEquals(new BigDecimal("10.63"), submitted.limitPrice());
        assertTrue(submitted.limitPrice().compareTo(alpaca.latestPrice) <= 0);
    }

    @Test
    void repositionExpiredStrategyResubmitsActivePendingManualBuy() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData(
                "AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("8.50"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-manual");
        strategy.setLastTriggeredRuleType("MANUAL_BUY");
        strategy.setResubmitOnExpiryEnabled(true);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.MANUAL_BUY,
                "expired-manual", "expired-manual-client", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.25"), BigDecimal.ZERO,
                new BigDecimal("7"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertTrue(result.success(), result.error());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_FILLED, persisted.currentState());
        assertEquals("new", persisted.latestOrderStatus());
        assertEquals(1, alpaca.submittedOrders.size());
        assertEquals(new BigDecimal("8.25"), alpaca.submittedOrders.getFirst().limitPrice());
        assertEquals(StrategyOrderStatus.CANCELED,
                orders.findByClientOrderId("expired-manual-client").orElseThrow().status());
    }

    @Test
    void repositionExpiredStrategyResubmitsBuyLimit1WhenBasePositionExists() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("7.00"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("expired-order");
        strategy.setLastTriggeredRuleType("LOSS_BUY_RULE");
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BUY_LIMIT_1, "expired-order", "expired-client", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("6.00"), BigDecimal.ZERO,
                new BigDecimal("5"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertTrue(result.success());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BUY_LIMIT_1_PLACED, persisted.currentState());
        assertEquals("new", persisted.latestOrderStatus());
        assertEquals(1, alpaca.submittedOrders.size());
        AlpacaOrderData submitted = alpaca.submittedOrders.getFirst();
        assertEquals("buy", submitted.side());
        assertEquals(new BigDecimal("6.00"), submitted.limitPrice());
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByClientOrderId("expired-client").orElseThrow().status());
    }

    @Test
    void repositionExpiredStrategyResolvesLatestBuyLimitWhenTrackedOrderIdWasCleared() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("7.00"), "{}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("");
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "filled-base", "filled-base-client", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("8.00"), StrategyOrderStatus.FILLED,
                Instant.now().minusSeconds(120), Instant.now().minusSeconds(120), Instant.now().minusSeconds(60), "{}"
        ));
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BUY_LIMIT_1, "expired-limit-1", "expired-limit-1-client", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("6.00"), BigDecimal.ZERO,
                new BigDecimal("5"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertTrue(result.success());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyLifecycleState.BUY_LIMIT_1_PLACED, persisted.currentState());
        AlpacaOrderData submitted = alpaca.submittedOrders.getFirst();
        assertEquals(new BigDecimal("6.00"), submitted.limitPrice());
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByClientOrderId("expired-limit-1-client").orElseThrow().status());
    }

    @Test
    void repositionExpiredStrategyFailsWhenStrategyIsNotExpired() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("rejected");
        strategies.save(strategy);

        StrategyService.StrategyCreationResult result = service.repositionExpiredStrategy(strategy.id());

        assertFalse(result.success());
        assertTrue(result.error().contains("not in an expired state"));
        assertTrue(alpaca.submittedOrders.isEmpty());
    }

    @Test
    void updateFailedPositionClosedStrategyStartsNewBaseBuyCycleEvenWithoutBrokerStatus() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("");
        strategies.save(strategy);

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.FAILED);
        updated.setCurrentState(StrategyLifecycleState.FAILED);
        updated.setLatestOrderStatus("");

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, persisted.currentState());
        assertEquals("new", persisted.latestOrderStatus());
        assertEquals(1, alpaca.submittedOrders.size());
        assertEquals(new BigDecimal("7.50"), alpaca.submittedOrders.getFirst().limitPrice());
    }

    @Test
    void updateFailedRejectedPositionClosedStrategyStartsNewBaseBuyCycle() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("rejected");
        strategies.save(strategy);

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.FAILED);
        updated.setCurrentState(StrategyLifecycleState.FAILED);
        updated.setLatestOrderStatus("rejected");

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, persisted.currentState());
        assertEquals(1, alpaca.submittedOrders.size());
    }

    @Test
    void updateManuallyCanceledStrategyStartsNewBaseBuyCycle() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategy.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);
        strategies.save(strategy);
        StrategyOrder staleLocalPending = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "canceled-order", "canceled-client", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        orders.save(staleLocalPending);

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.PAUSED);
        updated.setCurrentState(StrategyLifecycleState.PAUSED);
        updated.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        Strategy persisted = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, persisted.currentState());
        assertEquals(PauseReason.NONE, persisted.pauseReason());
        assertEquals("new", persisted.latestOrderStatus());
        assertEquals(1, alpaca.submittedOrders.size());
        assertEquals(new BigDecimal("7.50"), alpaca.submittedOrders.getFirst().limitPrice());
        assertTrue(strategies.findActive().stream().anyMatch(active -> active.id().equals(strategy.id())));
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByClientOrderId("canceled-client").orElseThrow().status());
    }

    @Test
    void updatePausedStrategyDoesNotCancelOrRecreateOrders() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategies.save(strategy);

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("7.50"));
        updated.setStatus(StrategyStatus.PAUSED);
        updated.setCurrentState(strategy.currentState());

        Optional<Strategy> result = service.updateStrategy(updated);

        assertTrue(result.isPresent());
        assertTrue(alpaca.canceledOrderIds.isEmpty());
        assertTrue(alpaca.submittedOrders.isEmpty());
    }

    @Test
    void syncRemoteStrategiesImportsMissingAlpacaSymbols() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.allPositions = List.of(new AlpacaPositionData("NIO", new BigDecimal("5"), new BigDecimal("6.20"), new BigDecimal("6.30"), "{}"));
        alpaca.openOrders.add(new AlpacaOrderData("ord-remote", "client-remote", "NIO", "buy", "limit", new BigDecimal("6.21"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"5\"}"));
        StrategyService service = service(strategies, orders, events, alpaca);

        List<Strategy> synced = service.syncRemoteStrategies();

        assertEquals(1, synced.size());
        Strategy syncedStrategy = synced.getFirst();
        assertEquals("NIO", syncedStrategy.symbol());
        assertEquals(StrategyStatus.ACTIVE, syncedStrategy.status());
        assertTrue(orders.findByStrategyId(syncedStrategy.id()).stream().anyMatch(order -> "ord-remote".equals(order.alpacaOrderId())));
    }

    @Test
    void syncRemoteStrategiesSkipsAPositionSmallerThanOneShare() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.allPositions = List.of(new AlpacaPositionData("VRAX", new BigDecimal("0.4"), new BigDecimal("2.00"), new BigDecimal("2.29"), "{}"));
        StrategyService service = service(strategies, new InMemoryOrderRepository(), new InMemoryEventRepository(), alpaca);

        assertTrue(service.syncRemoteStrategies().isEmpty());
        assertTrue(strategies.findAll().isEmpty());
    }

    @Test
    void cancelPendingLimitBuysCancelsOnlyPendingLimitBuyOrdersAndPausesStrategy() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategies.save(strategy);
        StrategyOrder buyOrder = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-buy", "client-buy", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("180.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        StrategyOrder sellOrder = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL, "ord-sell", "client-sell", "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal("190.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        orders.save(buyOrder);
        orders.save(sellOrder);
        alpaca.openOrders.add(new AlpacaOrderData("ord-buy", "client-buy", "AAPL", "buy", "limit", new BigDecimal("180.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));
        alpaca.openOrders.add(new AlpacaOrderData("ord-sell", "client-sell", "AAPL", "sell", "limit", new BigDecimal("190.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));

        StrategyService.LimitBuyCancelResult result = service.cancelPendingLimitBuys(strategy.id());

        assertTrue(result.success());
        assertEquals(1, result.canceledCount());
        assertEquals(List.of("ord-buy"), alpaca.canceledOrderIds);
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByAlpacaOrderId("ord-buy").orElseThrow().status());
        assertEquals(StrategyOrderStatus.SUBMITTED, orders.findByAlpacaOrderId("ord-sell").orElseThrow().status());
        Strategy paused = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.PAUSED, paused.status());
        assertEquals(StrategyLifecycleState.PAUSED, paused.currentState());
        assertEquals(PauseReason.MANUAL_LIMIT_BUY_CANCELED, paused.pauseReason());
    }

    @Test
    void cancellingLossLevelBuysLeavesTheEntryAndManualBuysWorking() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BUY_LIMIT_1_PLACED);
        strategies.save(strategy);
        orders.save(order(strategy.id(), StrategyStage.BASE_BUY, "ord-base", "10", "10", StrategyOrderStatus.FILLED));
        orders.save(order(strategy.id(), StrategyStage.BUY_LIMIT_1, "ord-loss", "5", "0", StrategyOrderStatus.SUBMITTED));
        orders.save(order(strategy.id(), StrategyStage.MANUAL_BUY, "ord-manual", "2", "0", StrategyOrderStatus.SUBMITTED));

        StrategyService.LimitBuyCancelResult result =
                service.cancelPendingLimitBuys(strategy.id(), StrategyService.LOSS_LEVEL_BUY_STAGES);

        assertTrue(result.success());
        assertEquals(List.of("ord-loss"), alpaca.canceledOrderIds, "only the loss-level buy is cancelled at the broker");
        assertEquals(StrategyOrderStatus.SUBMITTED, orders.findByAlpacaOrderId("ord-manual").orElseThrow().status());
        assertEquals(StrategyStatus.ACTIVE, strategies.findById(strategy.id()).orElseThrow().status(),
                "the held shares stay managed");
    }

    @Test
    void cancellingAnUnfilledEntryBuyPausesTheStrategyForPlaceLimitBuyAgain() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy strategy = baseStrategy("MSFT", 1, new BigDecimal("400.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategies.save(strategy);
        orders.save(order(strategy.id(), StrategyStage.BASE_BUY, "ord-entry", "1", "0", StrategyOrderStatus.SUBMITTED));

        StrategyService.LimitBuyCancelResult result =
                service.cancelPendingLimitBuys(strategy.id(), StrategyService.ENTRY_BUY_STAGES);

        assertTrue(result.success());
        assertEquals(List.of("ord-entry"), alpaca.canceledOrderIds);
        Strategy paused = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.PAUSED, paused.status());
        assertEquals(PauseReason.MANUAL_LIMIT_BUY_CANCELED, paused.pauseReason());
    }

    @Test
    void cancellingAStopLossTakesTheOrderAndTheMonitoringButLeavesTheOtherExits() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), alpaca);
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.STOP_LOSS_ACTIVE);
        strategy.setAutomatedStopLossEnabled(true);
        strategies.save(strategy);
        orders.save(sellOrder(strategy.id(), StrategyStage.STOP_LOSS, "ord-stop"));
        orders.save(sellOrder(strategy.id(), StrategyStage.TARGET_SELL, "ord-target"));

        StrategyService.LimitSellCancelResult result = service.cancelStopLoss(strategy.id());

        assertTrue(result.success());
        assertEquals(1, result.canceledCount());
        assertEquals(List.of("ord-stop"), alpaca.canceledOrderIds, "the target sell keeps working");
        Strategy saved = strategies.findById(strategy.id()).orElseThrow();
        assertFalse(saved.automatedStopLossEnabled(), "monitoring must not re-arm on the next poll");
        assertEquals(StrategyLifecycleState.BASE_BUY_FILLED, saved.currentState());
        assertEquals(StrategyStatus.ACTIVE, saved.status(), "the position stays managed, just unprotected");
    }

    @Test
    void cancellingAStopLossThatWasNeverArmedReportsNothingToDo() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        StrategyService service = service(strategies, orders, new InMemoryEventRepository(), new FakeAlpacaClient());
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setAutomatedStopLossEnabled(false);
        strategies.save(strategy);

        StrategyService.LimitSellCancelResult result = service.cancelStopLoss(strategy.id());

        assertFalse(result.success());
        assertEquals(StrategyService.NO_STOP_LOSS_TO_CANCEL, result.error());
    }

    @Test
    void cancellingAnArmedStopLossWithNoWorkingOrderStillSwitchesMonitoringOff() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        StrategyService service = service(strategies, new InMemoryOrderRepository(), new InMemoryEventRepository(),
                new FakeAlpacaClient());
        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setAutomatedStopLossEnabled(true);
        strategies.save(strategy);

        StrategyService.LimitSellCancelResult result = service.cancelStopLoss(strategy.id());

        assertTrue(result.success());
        assertEquals(0, result.canceledCount());
        assertFalse(strategies.findById(strategy.id()).orElseThrow().automatedStopLossEnabled());
    }

    private static StrategyOrder sellOrder(String strategyId, StrategyStage stage, String orderId) {
        return new StrategyOrder(UUID.randomUUID().toString(), strategyId, stage, orderId, "client-" + orderId, "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal("170.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}");
    }

    private static StrategyOrder order(String strategyId, StrategyStage stage, String orderId, String requested,
                                       String filled, StrategyOrderStatus status) {
        return new StrategyOrder(UUID.randomUUID().toString(), strategyId, stage, orderId, "client-" + orderId, "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("170.00"), BigDecimal.ZERO,
                new BigDecimal(requested), new BigDecimal(filled), BigDecimal.ZERO, status,
                Instant.now(), Instant.now(), null, "{}");
    }

    @Test
    void cancelPendingLimitBuyKeepsExistingPositionActive() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.STOP_LOSS_ACTIVE);
        strategies.save(strategy);
        StrategyOrder filledBaseBuy = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-filled", "client-filled", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("180.00"), BigDecimal.ZERO,
                new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("180.00"), StrategyOrderStatus.FILLED,
                Instant.now().minusSeconds(300), Instant.now().minusSeconds(240), Instant.now().minusSeconds(240), "{}"
        );
        StrategyOrder pendingManualBuy = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.MANUAL_BUY, "ord-manual", "client-manual", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("175.00"), BigDecimal.ZERO,
                new BigDecimal("2"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        orders.save(filledBaseBuy);
        orders.save(pendingManualBuy);
        alpaca.openOrders.add(new AlpacaOrderData("ord-manual", "client-manual", "AAPL", "buy", "limit",
                new BigDecimal("175.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));

        StrategyService.LimitBuyCancelResult result = service.cancelPendingLimitBuys(strategy.id());

        assertTrue(result.success());
        assertEquals(1, result.canceledCount());
        assertEquals(List.of("ord-manual"), alpaca.canceledOrderIds);
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByAlpacaOrderId("ord-manual").orElseThrow().status());
        Strategy updated = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertEquals(StrategyLifecycleState.STOP_LOSS_ACTIVE, updated.currentState());
        assertEquals(PauseReason.NONE, updated.pauseReason());
        assertEquals("canceled", updated.latestOrderStatus());
    }

    @Test
    void cancelPendingLimitBuysReportsFailureWhenNoLimitBuyIsPending() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-filled", "client-filled", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("180.00"), BigDecimal.ZERO,
                new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("180.00"), StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"
        ));

        StrategyService.LimitBuyCancelResult result = service.cancelPendingLimitBuys(strategy.id());

        assertFalse(result.success());
        assertTrue(result.error().contains("No pending limit buy orders"));
        assertTrue(alpaca.canceledOrderIds.isEmpty());
        assertEquals(StrategyStatus.ACTIVE, strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void cancelPendingLimitSellsCancelsOnlyPendingLimitSellOrdersAndRestoresWaitingState() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategies.save(strategy);
        StrategyOrder buyOrder = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-buy", "client-buy", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("175.00"), BigDecimal.ZERO,
                new BigDecimal("5"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        StrategyOrder sellOrder = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL, "ord-sell", "client-sell", "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal("190.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        orders.save(buyOrder);
        orders.save(sellOrder);
        alpaca.openOrders.add(new AlpacaOrderData("ord-buy", "client-buy", "AAPL", "buy", "limit", new BigDecimal("175.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));
        alpaca.openOrders.add(new AlpacaOrderData("ord-sell", "client-sell", "AAPL", "sell", "limit", new BigDecimal("190.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));

        StrategyService.LimitSellCancelResult result = service.cancelPendingLimitSells(strategy.id());

        assertTrue(result.success());
        assertEquals(1, result.canceledCount());
        assertEquals(List.of("ord-sell"), alpaca.canceledOrderIds);
        assertEquals(StrategyOrderStatus.SUBMITTED, orders.findByAlpacaOrderId("ord-buy").orElseThrow().status());
        assertEquals(StrategyOrderStatus.CANCELED, orders.findByAlpacaOrderId("ord-sell").orElseThrow().status());
        Strategy updated = strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_FILLED, updated.currentState());
        assertEquals("canceled", updated.latestOrderStatus());
    }

    @Test
    void cancelPendingLimitSellsReportsFailureWhenNoLimitSellIsPending() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL, "ord-filled", "client-filled", "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal("190.00"), BigDecimal.ZERO,
                new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("190.00"), StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"
        ));

        StrategyService.LimitSellCancelResult result = service.cancelPendingLimitSells(strategy.id());

        assertFalse(result.success());
        assertTrue(result.error().contains("No pending limit sell orders"));
        assertTrue(alpaca.canceledOrderIds.isEmpty());
        assertEquals(StrategyLifecycleState.SELL_PLACED, strategies.findById(strategy.id()).orElseThrow().currentState());
    }

    @Test
    void promotePaperStrategyToLiveClonesAndArchivesPaperStrategy() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        paper.setStatus(StrategyStatus.ACTIVE);
        paper.setCurrentState(StrategyLifecycleState.VALIDATED);
        paper.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        strategies.save(paper);

        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(paper.id());

        assertTrue(result.success());
        Strategy archivedPaper = strategies.findById(paper.id()).orElseThrow();
        assertEquals(StrategyStatus.ARCHIVED, archivedPaper.status());
        assertEquals(StrategyLifecycleState.STOPPED, archivedPaper.currentState());

        Strategy live = strategies.findById(result.liveStrategyId()).orElseThrow();
        assertEquals(StrategyMode.LIVE, live.mode());
        assertEquals(StrategyStatus.ACTIVE, live.status());
        assertEquals("TSLA", live.symbol());
        assertEquals(paper.baseBuyLimitPrice(), live.baseBuyLimitPrice());
        assertEquals(1, alpaca.submittedOrders.size());
    }

    @Test
    void promotePaperStrategyToLiveAppliesEditedBaseBuyAndTargetSellPrices() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        paper.setStatus(StrategyStatus.ACTIVE);
        paper.setCurrentState(StrategyLifecycleState.VALIDATED);
        paper.setTargetSellEnabled(true);
        paper.setTargetSellPrice(new BigDecimal("365.00"));
        paper.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        strategies.save(paper);

        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(
                paper.id(),
                new StrategyService.LivePromotionEdits(new BigDecimal("351.25"), 12,
                        null, null, null, null, new BigDecimal("366.75"))
        );

        assertTrue(result.success());
        Strategy live = strategies.findById(result.liveStrategyId()).orElseThrow();
        assertEquals(new BigDecimal("351.25"), live.baseBuyLimitPrice());
        assertEquals(12, live.baseBuyQuantity());
        assertEquals(new BigDecimal("366.75"), live.targetSellPrice());
    }

    @Test
    void promotePaperStrategyToLiveAppliesEditedLossBuyLevelPricesAndQuantities() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        paper.setStatus(StrategyStatus.ACTIVE);
        paper.setCurrentState(StrategyLifecycleState.VALIDATED);
        paper.setLossBuyLevelsEnabled(true);
        paper.setBuyLimit1Price(new BigDecimal("320.00"));
        paper.setBuyLimit1Quantity(5);
        paper.setBuyLimit2Price(new BigDecimal("290.00"));
        paper.setBuyLimit2Quantity(5);
        paper.setTargetSellEnabled(true);
        paper.setTargetSellPrice(new BigDecimal("365.00"));
        paper.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        strategies.save(paper);

        StrategyService.LivePromotionEdits edits = new StrategyService.LivePromotionEdits(
                new BigDecimal("348.00"), 8,
                new BigDecimal("315.00"), 6,
                new BigDecimal("282.00"), 4,
                new BigDecimal("366.00")
        );
        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(paper.id(), edits);

        assertTrue(result.success());
        Strategy live = strategies.findById(result.liveStrategyId()).orElseThrow();
        assertEquals(new BigDecimal("348.00"), live.baseBuyLimitPrice());
        assertEquals(8, live.baseBuyQuantity());
        assertEquals(new BigDecimal("315.00"), live.buyLimit1Price());
        assertEquals(6, live.buyLimit1Quantity());
        assertEquals(new BigDecimal("282.00"), live.buyLimit2Price());
        assertEquals(4, live.buyLimit2Quantity());
        assertEquals(new BigDecimal("366.00"), live.targetSellPrice());
        // maxTotalQuantity = 8 + 6 + 4 = 18
        assertEquals(18, live.maxTotalQuantity());
    }

    @Test
    void promotePaperStrategyToLiveHonorsLossBuyLevelsToggleFromPromotionEdits() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        paper.setStatus(StrategyStatus.ACTIVE);
        paper.setCurrentState(StrategyLifecycleState.VALIDATED);
        paper.setLossBuyLevelsEnabled(true);
        paper.setBuyLimit1Price(new BigDecimal("320.00"));
        paper.setBuyLimit1Quantity(5);
        paper.setBuyLimit2Price(new BigDecimal("290.00"));
        paper.setBuyLimit2Quantity(5);
        paper.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        strategies.save(paper);

        // The operator unchecks "Include loss buy levels" in the promotion dialog.
        StrategyService.LivePromotionEdits edits = new StrategyService.LivePromotionEdits(
                new BigDecimal("351.25"), 12,
                null, null, null, null,
                new BigDecimal("366.75"),
                false
        );
        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(paper.id(), edits);

        assertTrue(result.success());
        Strategy live = strategies.findById(result.liveStrategyId()).orElseThrow();
        assertFalse(live.lossBuyLevelsEnabled());
        // Capacity ignores the disabled loss levels: maxTotalQuantity == base qty only.
        assertEquals(12, live.maxTotalQuantity());
    }

    @Test
    void promotePaperStrategyToLiveAllowsZeroTargetSellWhenDisabled() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        paper.setTargetSellEnabled(false);
        paper.setTargetSellPrice(BigDecimal.ZERO);
        paper.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        strategies.save(paper);

        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(
                paper.id(),
                new StrategyService.LivePromotionEdits(new BigDecimal("349.50"), BigDecimal.ZERO)
        );

        assertTrue(result.success());
        Strategy live = strategies.findById(result.liveStrategyId()).orElseThrow();
        assertEquals(BigDecimal.ZERO.setScale(2), live.targetSellPrice());
    }

    @Test
    void promotePaperStrategyToLiveAllowsExpiredFailedPaperStrategy() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        paper.setStatus(StrategyStatus.FAILED);
        paper.setCurrentState(StrategyLifecycleState.FAILED);
        paper.setLatestOrderStatus("expired");
        paper.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        strategies.save(paper);

        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(paper.id());

        assertTrue(result.success());
        assertEquals(StrategyStatus.ARCHIVED, strategies.findById(paper.id()).orElseThrow().status());

        Strategy live = strategies.findById(result.liveStrategyId()).orElseThrow();
        assertEquals(StrategyMode.LIVE, live.mode());
        assertEquals(StrategyStatus.ACTIVE, live.status());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, live.currentState());
        assertEquals("TSLA", live.symbol());
        assertEquals(paper.baseBuyLimitPrice(), live.baseBuyLimitPrice());
        assertEquals(1, alpaca.submittedOrders.size());
    }

    @Test
    void promotePaperStrategyToLiveBlocksDuplicateLiveSymbol() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("TSLA", 10, new BigDecimal("350.00"));
        strategies.save(paper);
        Strategy live = strategyWithId(UUID.randomUUID().toString(), "TSLA", 10, new BigDecimal("352.00"));
        live.setMode(StrategyMode.LIVE);
        live.setStatus(StrategyStatus.ACTIVE);
        strategies.save(live);

        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(paper.id());

        assertFalse(result.success());
        assertTrue(result.error().contains("already exists"));
        assertEquals(0, alpaca.submittedOrders.size());
        assertEquals(StrategyStatus.CREATED, strategies.findById(paper.id()).orElseThrow().status());
    }

    @Test
    void promotePaperStrategyToLiveAllowsPendingPaperOrders() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("AAPL", 10, new BigDecimal("180.00"));
        paper.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        strategies.save(paper);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), paper.id(), StrategyStage.BASE_BUY, "ord-paper", "client-paper", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("180.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));

        StrategyService.LivePromotionPreview preview = service.previewLivePromotion(paper.id());
        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(paper.id());

        assertTrue(preview.eligible());
        assertEquals(1, preview.pendingPaperOrders());
        assertTrue(result.success());
        assertEquals(StrategyStatus.ARCHIVED, strategies.findById(paper.id()).orElseThrow().status());
        Strategy live = strategies.findById(result.liveStrategyId()).orElseThrow();
        assertEquals(StrategyMode.LIVE, live.mode());
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, live.currentState());
        assertEquals(1, alpaca.submittedOrders.size());
    }

    @Test
    void promotePaperStrategyToLiveBlocksExistingLivePosition() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("MSFT", new BigDecimal("5"), new BigDecimal("420.00"), new BigDecimal("425.00"), "{}"));
        StrategyService service = service(
                strategies, orders, events, alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );

        Strategy paper = baseStrategy("MSFT", 10, new BigDecimal("410.00"));
        paper.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        strategies.save(paper);

        StrategyService.LivePromotionPreview preview = service.previewLivePromotion(paper.id());
        StrategyService.LivePromotionResult result = service.promotePaperStrategyToLive(paper.id());

        assertFalse(preview.eligible());
        assertEquals(0, preview.livePositionQuantity().compareTo(new BigDecimal("5")));
        assertFalse(result.success());
        assertTrue(result.error().contains("open position"));
    }


    @Test
    void closePositionRejectsStrategyFromDifferentBrokerMode() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService liveService = service(
                strategies,
                orders,
                events,
                alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );
        Strategy paperStrategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategies.save(paperStrategy);

        StrategyService.StrategyCreationResult result = liveService.closePosition(paperStrategy.id(), SellSubmissionType.MARKET);

        assertFalse(result.success());
        assertTrue(result.error().contains("PAPER"));
        assertTrue(result.error().contains("LIVE broker service"));
        assertTrue(alpaca.submittedOrders.isEmpty());
        assertTrue(alpaca.canceledOrderIds.isEmpty());
    }

    @Test
    void cancelPendingLimitBuysRejectsStrategyFromDifferentBrokerMode() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService liveService = service(
                strategies,
                orders,
                events,
                alpaca,
                new AlwaysOpenMarketHoursService(),
                true,
                StrategyMode.LIVE,
                ApplicationMode.LIVE
        );
        Strategy paperStrategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategies.save(paperStrategy);

        StrategyService.LimitBuyCancelResult result = liveService.cancelPendingLimitBuys(paperStrategy.id());

        assertFalse(result.success());
        assertTrue(result.error().contains("PAPER"));
        assertTrue(result.error().contains("LIVE broker service"));
        assertTrue(alpaca.canceledOrderIds.isEmpty());
    }

    private StrategyService service(
            InMemoryStrategyRepository strategies,
            InMemoryOrderRepository orders,
            InMemoryEventRepository events,
            FakeAlpacaClient alpaca
    ) {
        return service(strategies, orders, events, alpaca, new AlwaysOpenMarketHoursService());
    }

    private StrategyService service(
            InMemoryStrategyRepository strategies,
            InMemoryOrderRepository orders,
            InMemoryEventRepository events,
            FakeAlpacaClient alpaca,
            MarketHoursService marketHoursService
    ) {
        return service(strategies, orders, events, alpaca, marketHoursService, false, StrategyMode.PAPER, ApplicationMode.PAPER);
    }

    private StrategyService service(
            InMemoryStrategyRepository strategies,
            InMemoryOrderRepository orders,
            InMemoryEventRepository events,
            FakeAlpacaClient alpaca,
            MarketHoursService marketHoursService,
            boolean liveTradingEnabled,
            StrategyMode defaultStrategyMode,
            ApplicationMode applicationMode
    ) {
        try {
            AppSettingsService settingsService = new AppSettingsService(java.nio.file.Files.createTempDirectory("neuralarc-service-test").resolve("settings.properties"));
            settingsService.save(new AppSettingsService.AppSettings(
                    "test@example.com",
                    true,
                    true,
                    false,
                    BrokerType.ALPACA,
                    applicationMode,
                    false
            ));
            return new StrategyService(
                    strategies,
                    orders,
                    events,
                    alpaca,
                    new StrategyValidator(),
                    liveTradingEnabled,
                    defaultStrategyMode,
                    settingsService,
                    marketHoursService
            );
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void savingEditedLossBuyLevelsOnAFullyAveragedPositionShowsTheLevelsAsActiveAgain() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("GOOG", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BUY_LIMIT_2_FILLED);
        strategy.setLossBuyLevelsEnabled(true);
        strategies.save(strategy);
        for (Object[] fill : new Object[][]{
                {StrategyStage.BASE_BUY, "8.00", 10},
                {StrategyStage.BUY_LIMIT_1, "6.00", 5},
                {StrategyStage.BUY_LIMIT_2, "5.00", 5}}) {
            orders.save(new StrategyOrder(UUID.randomUUID().toString(), strategy.id(), (StrategyStage) fill[0],
                    "o-" + fill[0], "c-" + fill[0], "GOOG", StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                    new BigDecimal((String) fill[1]), BigDecimal.ZERO, BigDecimal.valueOf((int) fill[2]),
                    BigDecimal.valueOf((int) fill[2]), new BigDecimal((String) fill[1]),
                    StrategyOrderStatus.FILLED, Instant.now(), Instant.now(), null, "{}"));
        }

        Strategy updated = strategyWithId(strategy.id(), "GOOG", 10, new BigDecimal("8.00"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.BUY_LIMIT_2_FILLED);
        updated.setLossBuyLevelsEnabled(true);
        updated.setBuyLimit1Price(new BigDecimal("7.50"));
        updated.setBuyLimit2Price(new BigDecimal("6.50"));

        assertTrue(service.updateStrategy(updated).isPresent());

        // The edit takes effect at once: level 1 goes out at its edited price instead of waiting for a poll.
        assertEquals(StrategyLifecycleState.BUY_LIMIT_1_PLACED, strategies.findById(strategy.id()).orElseThrow().currentState());
        assertEquals(1, alpaca.submittedOrders.size());
        assertEquals(new BigDecimal("7.50"), alpaca.submittedOrders.getFirst().limitPrice());
    }

    @Test
    void switchingToManualOnlyDoesNotPutTheCancelledSellBackAndClearsTheSellState() {
        InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        InMemoryOrderRepository orders = new InMemoryOrderRepository();
        InMemoryEventRepository events = new InMemoryEventRepository();
        FakeAlpacaClient alpaca = new FakeAlpacaClient();
        alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("7.50"), "{}"));
        alpaca.latestPrice = new BigDecimal("7.50");
        StrategyService service = service(strategies, orders, events, alpaca);

        Strategy strategy = baseStrategy("AAPL", 10, new BigDecimal("8.00"));
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategy.setProfitControlMode(ProfitControlMode.SELL_TRIGGER);
        strategy.setTargetSellEnabled(true);
        strategy.setTargetSellPrice(new BigDecimal("231.03"));
        strategies.save(strategy);
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "ord-base", "client-base", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), new BigDecimal("8.00"),
                new BigDecimal("10"), new BigDecimal("10"), BigDecimal.ZERO, StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"));
        orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL, "ord-sell", "client-sell", "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal("231.03"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"));
        alpaca.openOrders.add(new AlpacaOrderData("ord-sell", "client-sell", "AAPL", "sell", "limit",
                new BigDecimal("231.03"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{\"qty\":\"10\"}"));

        Strategy updated = strategyWithId(strategy.id(), "AAPL", 10, new BigDecimal("8.00"));
        updated.setStatus(StrategyStatus.ACTIVE);
        updated.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        updated.setProfitControlMode(ProfitControlMode.NONE);
        updated.setTargetSellEnabled(false);

        assertTrue(service.updateStrategy(updated).isPresent());

        assertTrue(alpaca.canceledOrderIds.contains("ord-sell"));
        assertTrue(alpaca.submittedOrders.stream().noneMatch(order -> "sell".equals(order.side())),
                "Manual only: the old sell must not come back");
        assertNotEquals(StrategyLifecycleState.SELL_PLACED, strategies.findById(strategy.id()).orElseThrow().currentState());
    }

    private Strategy baseStrategy(String symbol, int qty, BigDecimal price) {
        return strategyWithId(UUID.randomUUID().toString(), symbol, qty, price);
    }

    private Strategy strategyWithId(String id, String symbol, int qty, BigDecimal price) {
        return new Strategy(
                id,
                "test",
                symbol,
                StrategyMode.PAPER,
                StrategyStatus.CREATED,
                StrategyLifecycleState.CREATED,
                price,
                qty,
                new BigDecimal("6.00"),
                5,
                new BigDecimal("5.00"),
                5,
                true,
                StopLossType.FIXED_PRICE,
                new BigDecimal("7.00"),
                BigDecimal.ZERO,
                false,
                BigDecimal.ZERO,
                true,
                new BigDecimal("10.00"),
                new BigDecimal("100.00"),
                true,
                false,
                ProfitHoldType.PERCENT_TRAILING,
                new BigDecimal("10.00"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                false,
                20,
                new BigDecimal("200.00"),
                2,
                Instant.now(),
                Instant.now()
        );
    }

    private static final class FakeAlpacaClient implements AlpacaClient {
        private int counter;
        private BigDecimal latestPrice = Monetary.zero();
        private Optional<AlpacaPositionData> position = Optional.empty();
        private final List<AlpacaOrderData> openOrders = new ArrayList<>();
        private final List<String> canceledOrderIds = new ArrayList<>();
        /** Orders the broker still has live that its open-orders list does not show (queued for the next session). */
        private final Map<String, AlpacaOrderData> liveOrdersById = new LinkedHashMap<>();
        private List<AlpacaPositionData> allPositions = List.of();
        private final List<AlpacaOrderData> submittedOrders = new ArrayList<>();
        private boolean rejectBuyOrdersWithSessionMessage;
        private boolean rejectLimitSellsAsInactive;
        private TimeInForce lastSubmittedLimitBuyTimeInForce = TimeInForce.DAY;
        private TimeInForce lastSubmittedLimitSellTimeInForce = TimeInForce.DAY;

        @Override
        public AlpacaOrderData submitLimitBuyOrder(String symbol, int quantity, BigDecimal limitPrice, String clientOrderId) {
            return submitLimitBuyOrder(symbol, quantity, limitPrice, clientOrderId, TimeInForce.DAY);
        }

        @Override
        public AlpacaOrderData submitLimitBuyOrder(
                String symbol,
                int quantity,
                BigDecimal limitPrice,
                String clientOrderId,
                TimeInForce timeInForce
        ) {
            lastSubmittedLimitBuyTimeInForce = timeInForce == null ? TimeInForce.DAY : timeInForce;
            if (rejectBuyOrdersWithSessionMessage) {
                return new AlpacaOrderData(
                        "",
                        clientOrderId,
                        symbol,
                        "buy",
                        "limit",
                        limitPrice,
                        Monetary.zero(),
                        Monetary.zero(),
                        "rejected",
                        "{\"message\":\"order rejected: market is closed for this order type\"}"
                );
            }
            counter++;
            AlpacaOrderData order = new AlpacaOrderData("ord-" + counter, clientOrderId, symbol, "buy", "limit", limitPrice, Monetary.zero(), Monetary.zero(), "new", "{\"qty\":\"" + quantity + "\"}");
            submittedOrders.add(order);
            openOrders.add(order);
            return order;
        }

        @Override
        public AlpacaOrderData submitMarketBuyOrder(String symbol, int quantity, String clientOrderId) {
            counter++;
            AlpacaOrderData order = new AlpacaOrderData("ord-" + counter, clientOrderId, symbol, "buy", "market", Monetary.zero(), Monetary.zero(), Monetary.zero(), "new", "{\"qty\":\"" + quantity + "\"}");
            submittedOrders.add(order);
            openOrders.add(order);
            return order;
        }

        @Override
        public AlpacaOrderData submitLimitSellOrder(String symbol, int quantity, BigDecimal limitPrice, String clientOrderId) {
            if (rejectLimitSellsAsInactive) {
                return new AlpacaOrderData("", clientOrderId, symbol, "sell", "limit", limitPrice, Monetary.zero(),
                        Monetary.zero(), "api_error", "{\"code\":40010001,\"message\":\"asset AAPL is not active\"}");
            }
            lastSubmittedLimitSellTimeInForce = TimeInForce.DAY;
            counter++;
            AlpacaOrderData order = new AlpacaOrderData("ord-" + counter, clientOrderId, symbol, "sell", "limit", limitPrice, Monetary.zero(), Monetary.zero(), "new", "{\"qty\":\"" + quantity + "\"}");
            submittedOrders.add(order);
            openOrders.add(order);
            return order;
        }

        @Override
        public AlpacaOrderData submitLimitSellOrder(
                String symbol,
                int quantity,
                BigDecimal limitPrice,
                String clientOrderId,
                TimeInForce timeInForce
        ) {
            lastSubmittedLimitSellTimeInForce = timeInForce == null ? TimeInForce.DAY : timeInForce;
            counter++;
            AlpacaOrderData order = new AlpacaOrderData("ord-" + counter, clientOrderId, symbol, "sell", "limit", limitPrice, Monetary.zero(), Monetary.zero(), "new", "{\"qty\":\"" + quantity + "\"}");
            submittedOrders.add(order);
            openOrders.add(order);
            return order;
        }

        @Override
        public AlpacaOrderData submitMarketSellOrder(String symbol, int quantity, String clientOrderId) {
            counter++;
            AlpacaOrderData order = new AlpacaOrderData("ord-" + counter, clientOrderId, symbol, "sell", "market", Monetary.zero(), Monetary.zero(), Monetary.zero(), "new", "{\"qty\":\"" + quantity + "\"}");
            submittedOrders.add(order);
            openOrders.add(order);
            return order;
        }

        @Override
        public AlpacaOrderData submitTrailingStopSellOrder(String symbol, int quantity, BigDecimal trailPercent, BigDecimal trailPrice, String clientOrderId) {
            counter++;
            BigDecimal effectiveLimit = trailPrice != null && trailPrice.compareTo(BigDecimal.ZERO) > 0 ? trailPrice : Monetary.zero();
            AlpacaOrderData order = new AlpacaOrderData("ord-" + counter, clientOrderId, symbol, "sell", "trailing_stop", effectiveLimit, Monetary.zero(), Monetary.zero(), "new", "{\"qty\":\"" + quantity + "\"}");
            submittedOrders.add(order);
            openOrders.add(order);
            return order;
        }

        @Override
        public Optional<AlpacaOrderData> getOrder(String orderId) { return Optional.ofNullable(liveOrdersById.get(orderId)); }

        @Override
        public List<AlpacaOrderData> getOpenOrders(String symbol) {
            if (symbol == null || symbol.isBlank()) {
                return List.copyOf(openOrders);
            }
            return openOrders.stream().filter(order -> order.symbol().equalsIgnoreCase(symbol)).toList();
        }

        @Override
        public List<AlpacaOrderData> getOpenOrders() {
            return List.copyOf(openOrders);
        }

        @Override
        public boolean cancelOrder(String orderId) {
            canceledOrderIds.add(orderId);
            openOrders.removeIf(order -> order.orderId().equals(orderId));
            return true;
        }

        @Override
        public Optional<AlpacaPositionData> getPosition(String symbol) { return position; }

        @Override
        public List<AlpacaPositionData> getPositions() { return allPositions; }

        @Override
        public BigDecimal getLatestPrice(String symbol) { return latestPrice; }
    }

    private static final class AlwaysOpenMarketHoursService extends MarketHoursService {
        @Override
        public boolean isTradingSessionOpen(boolean extendedHoursEnabled) {
            return true;
        }

        @Override
        public boolean isTradingSessionOpen(Instant instant, boolean extendedHoursEnabled) {
            return true;
        }
    }

    private static final class AlwaysClosedMarketHoursService extends MarketHoursService {
        @Override
        public boolean isTradingSessionOpen(boolean extendedHoursEnabled) {
            return false;
        }

        @Override
        public boolean isTradingSessionOpen(Instant instant, boolean extendedHoursEnabled) {
            return false;
        }
    }

    private static final class InMemoryStrategyRepository implements StrategyRepository {
        private final Map<String, Strategy> store = new HashMap<>();
        @Override public void save(Strategy strategy) { store.put(strategy.id(), strategy); }
        @Override public Optional<Strategy> findById(String id) { return Optional.ofNullable(store.get(id)); }
        @Override public List<Strategy> findAll() { return new ArrayList<>(store.values()); }
        @Override public List<Strategy> findActive() { return findAll().stream().filter(s -> s.status() == StrategyStatus.ACTIVE).toList(); }
        @Override public void deleteById(String id) { store.remove(id); }
    }

    private static final class InMemoryOrderRepository implements StrategyOrderRepository {
        private final List<StrategyOrder> orders = new ArrayList<>();
        @Override public void save(StrategyOrder order) {
            orders.removeIf(o -> o.id().equals(order.id()));
            orders.add(order);
        }
        @Override public List<StrategyOrder> findByStrategyId(String strategyId) { return orders.stream().filter(o -> o.strategyId().equals(strategyId)).toList(); }
        @Override public Optional<StrategyOrder> findLatestByStrategyStage(String strategyId, StrategyStage stage) {
            return findByStrategyId(strategyId).stream().filter(o -> o.stage() == stage)
                    .max(Comparator.comparing(StrategyOrder::submittedAt));
        }
        @Override public Optional<StrategyOrder> findByAlpacaOrderId(String alpacaOrderId) {
            return orders.stream()
                    .filter(order -> alpacaOrderId != null && alpacaOrderId.equals(order.alpacaOrderId()))
                    .max(Comparator.comparing(StrategyOrder::submittedAt));
        }
        @Override public Optional<StrategyOrder> findByClientOrderId(String clientOrderId) {
            return orders.stream()
                    .filter(order -> clientOrderId != null && clientOrderId.equals(order.clientOrderId()))
                    .max(Comparator.comparing(StrategyOrder::submittedAt));
        }
        @Override public void deleteByStrategyId(String strategyId) { orders.removeIf(order -> order.strategyId().equals(strategyId)); }
    }

    private static final class InMemoryEventRepository implements StrategyExecutionEventRepository {
        private final List<StrategyExecutionEvent> events = new ArrayList<>();
        @Override public void save(StrategyExecutionEvent event) { events.add(event); }
        @Override public List<StrategyExecutionEvent> findByStrategyId(String strategyId) { return events.stream().filter(e -> e.strategyId().equals(strategyId)).toList(); }
        @Override public void deleteByStrategyId(String strategyId) { events.removeIf(event -> event.strategyId().equals(strategyId)); }
    }
}
