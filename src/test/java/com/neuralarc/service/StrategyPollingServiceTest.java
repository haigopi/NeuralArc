package com.neuralarc.service;

import com.neuralarc.api.AlpacaClient;
import com.neuralarc.api.AlpacaOrderData;
import com.neuralarc.api.AlpacaPositionData;
import com.neuralarc.api.AlpacaTradeUpdateEvent;
import com.neuralarc.model.*;
import com.neuralarc.util.Monetary;
import com.neuralarc.model.TimeInForce;
import com.neuralarc.model.StrategyOrderSide;
import com.neuralarc.model.StrategyOrderType;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import com.neuralarc.model.StrategyLifecycleState;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class StrategyPollingServiceTest {
    @Test
    void buyLimit1TriggersAfterBaseBuyFilled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("6.00");

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).isPresent());
    }

    @Test
    void aLossBuyThatTheAccountCannotAffordIsHeldBackThenPlacedOnceFundsAppear() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("5.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("5.00"), "{}"));
        // Buy limit 1 is 5 shares @ $6.00 = $30; the account has $10 free because other buys hold the cash.
        f.alpaca.buyingPower = Optional.of(new BigDecimal("10.00"));

        f.service.pollStrategy(strategy.id());

        assertEquals(0, f.alpaca.buySubmissions, "not sent to be rejected");
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).isEmpty());
        assertEquals(StrategyStatus.ACTIVE, f.strategies.findById(strategy.id()).orElseThrow().status());

        // Another position sold, freeing the cash: the missing buy is placed on the next poll.
        f.alpaca.buyingPower = Optional.of(new BigDecimal("1000.00"));
        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).isPresent());
        assertEquals(1, f.alpaca.buySubmissions);
    }

    @Test
    void aFundsRejectionDoesNotFailTheHeldPositionAndIsNotRetriedEveryPoll() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("5.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("5.00"), "{}"));
        // Buying power cannot be read, so the broker is left to decide - and refuses.
        f.alpaca.nextBuyRejection = "{\"buying_power\":\"0\",\"code\":40310000,\"message\":\"insufficient buying power\"}";

        f.service.pollStrategy(strategy.id());

        Strategy after = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, after.status(), "a position that is still held must keep being managed");
        assertTrue(after.currentState() != StrategyLifecycleState.FAILED);
        assertEquals(1, f.alpaca.buySubmissions);

        f.service.pollStrategy(strategy.id());
        f.service.pollStrategy(strategy.id());

        assertEquals(1, f.alpaca.buySubmissions, "within the cooldown the refused buy is not re-sent every poll");
    }

    private static void holdAt(Fixture f, String price) {
        f.alpaca.latestPrice = new BigDecimal(price);
        // Only AAPL is held; another strategy on a different symbol must see no position of its own.
        f.alpaca.position = Optional.empty();
        f.alpaca.positionsBySymbol.put("AAPL", new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal(price), "{}"));
    }

    /** Another strategy on the same account whose entry cannot be paid for, so it is waiting for money. */
    private static Strategy startWaitingForFunds(Fixture f) {
        Strategy other = f.activeStrategy("MSFT", false);
        f.strategies.save(other);
        f.alpaca.buyingPower = Optional.of(new BigDecimal("1.00"));
        f.service.pollStrategy(other.id());
        assertTrue(f.orders.findLatestByStrategyStage(other.id(), StrategyStage.BASE_BUY).isEmpty());
        return other;
    }

    private static long pendingLevelOne(Fixture f, String strategyId) {
        return f.orders.findByStrategyId(strategyId).stream()
                .filter(order -> order.stage() == StrategyStage.BUY_LIMIT_1 && order.isPending()).count();
    }

    private static List<com.neuralarc.model.StrategyExecutionEvent> events(Fixture f, String strategyId,
                                                                          com.neuralarc.model.StrategyEventType type) {
        return f.events.findByStrategyId(strategyId).stream().filter(event -> event.eventType() == type).toList();
    }

    @Test
    void aRestingLossBuyIsCancelledWhileTheStockTrendsUpAndAnotherBuyNeedsTheFunds() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));

        // Level 1 is 5 @ $6.00. While the stock is near cost it rests at the broker.
        holdAt(f, "7.50");
        f.service.pollStrategy(strategy.id());
        assertEquals(1, pendingLevelOne(f, strategy.id()));
        assertEquals(1, f.alpaca.buySubmissions);

        // Another strategy cannot afford its entry while this buy holds cash.
        Strategy waiting = startWaitingForFunds(f);

        // The stock runs up well past 2% over its $8.00 cost and someone needs the money: it is cancelled.
        holdAt(f, "9.00");
        f.service.pollStrategy(strategy.id());
        assertEquals(0, pendingLevelOne(f, strategy.id()));
        var stoodDown = events(f, strategy.id(), com.neuralarc.model.StrategyEventType.LOSS_LEVEL_STOOD_DOWN);
        assertEquals(1, stoodDown.size());
        assertTrue(stoodDown.getFirst().message().contains("trending up"), stoodDown.getFirst().message());
        assertTrue(stoodDown.getFirst().message().contains("$8.16"), "the threshold that triggered it is stated");
        assertTrue(stoodDown.getFirst().message().contains("$7.92"), "and the price at which it comes back");
        assertTrue(stoodDown.getFirst().message().contains("MSFT BASE_BUY"), "and who needed the funds: " + stoodDown.getFirst().message());
        assertEquals(StrategyStatus.ACTIVE, f.strategies.findById(strategy.id()).orElseThrow().status());

        // Still up: it stays stood down and is not re-placed on every poll.
        holdAt(f, "9.20");
        f.service.pollStrategy(strategy.id());
        f.service.pollStrategy(strategy.id());
        assertEquals(0, pendingLevelOne(f, strategy.id()));
        assertEquals(1, f.alpaca.buySubmissions);

        // Between the two thresholds nothing flaps.
        holdAt(f, "8.05");
        f.service.pollStrategy(strategy.id());
        assertEquals(0, pendingLevelOne(f, strategy.id()), "inside the gap it stays stood down");

        // Back down to the re-arm price, with funds available again: the buy is placed again and the reason recorded.
        f.alpaca.buyingPower = Optional.of(new BigDecimal("1000.00"));
        holdAt(f, "7.90");
        f.service.pollStrategy(strategy.id());
        assertEquals(1, pendingLevelOne(f, strategy.id()));
        assertEquals(2, f.alpaca.buySubmissions);
        assertTrue(waiting != null);
        var rearmed = events(f, strategy.id(), com.neuralarc.model.StrategyEventType.LOSS_LEVEL_REARMED);
        assertEquals(1, rearmed.size());
        assertTrue(rearmed.getFirst().message().contains("fell back"), rearmed.getFirst().message());
    }

    @Test
    void aRestingLossBuyIsLeftAloneWhenNobodyNeedsTheFunds() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        holdAt(f, "7.50");
        f.service.pollStrategy(strategy.id());
        assertEquals(1, pendingLevelOne(f, strategy.id()));

        // Well past the stand-down price, but no other buy is waiting for money: cancelling would only churn orders.
        holdAt(f, "9.50");
        f.service.pollStrategy(strategy.id());
        f.service.pollStrategy(strategy.id());

        assertEquals(1, pendingLevelOne(f, strategy.id()));
        assertTrue(events(f, strategy.id(), com.neuralarc.model.StrategyEventType.LOSS_LEVEL_STOOD_DOWN).isEmpty());
        assertEquals(1, f.alpaca.buySubmissions);
    }

    @Test
    void aBuyWhoseWaitHasEndedNoLongerCountsAsNeedingFunds() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        holdAt(f, "7.50");
        f.service.pollStrategy(strategy.id());
        Strategy waiting = startWaitingForFunds(f);

        // Money is free now: the waiting entry is placed, so nothing is waiting any more.
        f.alpaca.buyingPower = Optional.of(new BigDecimal("1000.00"));
        f.service.pollStrategy(waiting.id());
        assertTrue(f.orders.findLatestByStrategyStage(waiting.id(), StrategyStage.BASE_BUY).isPresent());

        holdAt(f, "9.50");
        f.service.pollStrategy(strategy.id());

        assertEquals(1, pendingLevelOne(f, strategy.id()), "nobody is waiting, so the resting buy stays");
    }

    private static StrategyEngine engineFor(Fixture f, RecordingTradeEmailNotificationService email) {
        return new StrategyEngine(f.strategies, f.orders, new StrategyStateMachine(f.events, new StrategyEventBus()),
                f.alpaca, f.settingsService, f.marketHoursService, email);
    }

    private static Strategy waitingEntry(Fixture f, String symbol, String basePrice) {
        Strategy strategy = f.activeStrategy(symbol, false);
        strategy.setBaseBuyLimitPrice(new BigDecimal(basePrice));
        f.strategies.save(strategy);
        return strategy;
    }

    @Test
    void whenSeveralBuysWaitTheOneClosestToFillingIsFundedFirst() {
        Fixture f = new Fixture();
        StrategyEngine engine = engineFor(f, new RecordingTradeEmailNotificationService(f.settingsService));
        f.alpaca.latestPrice = new BigDecimal("8.00");
        f.alpaca.position = Optional.empty();
        Strategy near = waitingEntry(f, "AAPL", "8.00");   // 10 @ $8.00 = $80, at the market
        Strategy far = waitingEntry(f, "MSFT", "6.00");    // 10 @ $6.00 = $60, 25% under the market
        f.alpaca.buyingPower = Optional.of(new BigDecimal("10.00"));
        engine.reconcile(near);
        engine.reconcile(far);
        assertEquals(0, f.alpaca.buySubmissions, "neither can be paid for yet");

        // $100 frees up: each fits alone, but not both. The far one polls first and must not take the money.
        f.alpaca.buyingPower = Optional.of(new BigDecimal("100.00"));
        engine.reconcile(far);
        assertEquals(0, f.alpaca.buySubmissions, "kept for the buy that is closer to filling");

        engine.reconcile(near);
        assertEquals(1, f.alpaca.buySubmissions);
        assertTrue(f.orders.findLatestByStrategyStage(near.id(), StrategyStage.BASE_BUY).isPresent());

        // Once the near one has taken its $80 only $20 is left, so the far one still waits...
        f.alpaca.buyingPower = Optional.of(new BigDecimal("20.00"));
        engine.reconcile(far);
        assertEquals(1, f.alpaca.buySubmissions);
        // ...until more money comes free.
        f.alpaca.buyingPower = Optional.of(new BigDecimal("500.00"));
        engine.reconcile(far);
        assertEquals(2, f.alpaca.buySubmissions);
        assertTrue(f.orders.findLatestByStrategyStage(far.id(), StrategyStage.BASE_BUY).isPresent());
    }

    @Test
    void aBuyTooBigForTheAccountDoesNotHoldUpSmallerOnesForever() {
        Fixture f = new Fixture();
        StrategyEngine engine = engineFor(f, new RecordingTradeEmailNotificationService(f.settingsService));
        f.alpaca.latestPrice = new BigDecimal("8.00");
        f.alpaca.position = Optional.empty();
        Strategy huge = waitingEntry(f, "AAPL", "8.00");
        huge.setBaseBuyQuantity(1000);                       // $8,000
        f.strategies.save(huge);
        Strategy small = waitingEntry(f, "MSFT", "6.00");    // $60, further from filling
        f.alpaca.buyingPower = Optional.of(new BigDecimal("10.00"));
        engine.reconcile(huge);
        engine.reconcile(small);

        f.alpaca.buyingPower = Optional.of(new BigDecimal("100.00"));
        engine.reconcile(small);

        assertTrue(f.orders.findLatestByStrategyStage(small.id(), StrategyStage.BASE_BUY).isPresent(),
                "the oversized buy could never be funded, so it reserves nothing");
    }

    @Test
    void aLongWaitForFundsSendsOneAlertAndRecordsIt() {
        Fixture f = new Fixture();
        RecordingTradeEmailNotificationService email = new RecordingTradeEmailNotificationService(f.settingsService);
        StrategyEngine engine = engineFor(f, email);
        java.time.Instant t0 = java.time.Instant.parse("2026-11-28T15:00:00Z");
        engine.setFundsClockForTests(java.time.Clock.fixed(t0, java.time.ZoneOffset.UTC));
        f.alpaca.latestPrice = new BigDecimal("8.00");
        f.alpaca.position = Optional.empty();
        f.alpaca.buyingPower = Optional.of(new BigDecimal("1.00"));
        Strategy strategy = waitingEntry(f, "AAPL", "8.00");

        // Polled every few minutes while it waits, as polling does.
        for (int minute = 0; minute <= 29; minute += 3) {
            engine.setFundsClockForTests(java.time.Clock.fixed(t0.plusSeconds(minute * 60L), java.time.ZoneOffset.UTC));
            engine.reconcile(strategy);
        }
        assertTrue(email.fundsWaitAlerts.isEmpty(), "29 minutes is under the 30 minute default");

        for (int minute = 30; minute <= 36; minute += 3) {
            engine.setFundsClockForTests(java.time.Clock.fixed(t0.plusSeconds(minute * 60L), java.time.ZoneOffset.UTC));
            engine.reconcile(strategy);
        }

        assertEquals(List.of("AAPL:30"), email.fundsWaitAlerts, "told once, not on every poll");
        assertTrue(events(f, strategy.id(), com.neuralarc.model.StrategyEventType.BUY_WAITING_FOR_FUNDS).stream()
                .anyMatch(event -> event.message().contains("waited 30 minutes")));
    }

    @Test
    void aWaitThatLapsedStartsAgainInsteadOfAlertingImmediately() {
        Fixture f = new Fixture();
        RecordingTradeEmailNotificationService email = new RecordingTradeEmailNotificationService(f.settingsService);
        StrategyEngine engine = engineFor(f, email);
        java.time.Instant t0 = java.time.Instant.parse("2026-11-28T15:00:00Z");
        engine.setFundsClockForTests(java.time.Clock.fixed(t0, java.time.ZoneOffset.UTC));
        f.alpaca.latestPrice = new BigDecimal("8.00");
        f.alpaca.position = Optional.empty();
        f.alpaca.buyingPower = Optional.of(new BigDecimal("1.00"));
        Strategy strategy = waitingEntry(f, "AAPL", "8.00");
        engine.reconcile(strategy);

        // Not polled for two hours (paused, or the app was closed), then waiting again.
        engine.setFundsClockForTests(java.time.Clock.fixed(t0.plusSeconds(2 * 3600), java.time.ZoneOffset.UTC));
        engine.reconcile(strategy);

        assertTrue(email.fundsWaitAlerts.isEmpty(), "the two idle hours are not time spent waiting");
    }

    @Test
    void standDownCanBeSwitchedOffInSettings() throws Exception {
        Fixture f = new Fixture();
        f.settingsService.saveFundsPolicySettings(new com.neuralarc.model.FundsPolicySettings(false, true, true, 2, 8, 4, 1, 30));
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        holdAt(f, "7.50");
        f.service.pollStrategy(strategy.id());
        startWaitingForFunds(f);

        holdAt(f, "9.50");
        f.service.pollStrategy(strategy.id());

        assertEquals(1, pendingLevelOne(f, strategy.id()), "the operator turned stand-down off");
        assertTrue(events(f, strategy.id(), com.neuralarc.model.StrategyEventType.LOSS_LEVEL_STOOD_DOWN).isEmpty());
    }

    @Test
    void theBandsAreWidenedForAVolatileStock() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        // A stock that swings about 9% a day: three times the typical range, so three times the bands.
        f.alpaca.dailyBarsForVolatility = java.util.stream.IntStream.range(0, 14)
                .mapToObj(i -> new com.neuralarc.model.MarketBar("AAPL", "2026-11-" + (10 + i), new BigDecimal("8.00"),
                        new BigDecimal("8.40"), new BigDecimal("7.68"), new BigDecimal("8.00"), new BigDecimal("1000")))
                .toList();
        holdAt(f, "7.50");
        f.service.pollStrategy(strategy.id());
        startWaitingForFunds(f);

        // 8.30 is past the base 8.16 stand-down price, but a volatile stock's is 8.48.
        holdAt(f, "8.30");
        f.service.pollStrategy(strategy.id());
        assertEquals(1, pendingLevelOne(f, strategy.id()), "inside this stock's wider band");

        holdAt(f, "8.60");
        f.service.pollStrategy(strategy.id());
        assertEquals(0, pendingLevelOne(f, strategy.id()));
        var stoodDown = events(f, strategy.id(), com.neuralarc.model.StrategyEventType.LOSS_LEVEL_STOOD_DOWN);
        assertEquals(1, stoodDown.size());
        assertTrue(stoodDown.getFirst().message().contains("$8.48"), stoodDown.getFirst().message());
        assertTrue(stoodDown.getFirst().message().contains("6%"), "the widened cost band is stated: " + stoodDown.getFirst().message());
    }

    private static StrategyOrder pendingBaseBuy(Strategy strategy, String brokerOrderId) {
        return new StrategyOrder(UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, brokerOrderId,
                "client-" + brokerOrderId, "AAPL", StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"),
                BigDecimal.ZERO, new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}");
    }

    @Test
    void aBuyThatTheBrokerStillHasLiveIsNotReplacedJustBecauseTheOpenListMissesIt() {
        // EDRY: a base buy queued over a weekend did not show in the open-orders list, so the engine
        // placed another, then another; all four filled at the open and 40 shares were bought, not 10.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        f.strategies.save(strategy);
        f.orders.save(pendingBaseBuy(strategy, "ord-queued"));
        f.alpaca.orderById.put("ord-queued", new AlpacaOrderData("ord-queued", "client-ord-queued", "AAPL", "buy",
                "limit", new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "accepted", "{}"));
        f.alpaca.hiddenFromOpenList.add("ord-queued");
        f.alpaca.latestPrice = new BigDecimal("8.00");
        f.alpaca.position = Optional.empty();

        for (int i = 0; i < 3; i++) {
            f.service.pollStrategy(strategy.id());
        }

        assertEquals(0, f.alpaca.buySubmissions, "no second order while the first is still live");
        assertEquals(1, f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY).count());
        assertTrue(f.orders.findByStrategyId(strategy.id()).get(0).isPending(), "the live order stays as it is");
    }

    @Test
    void aBuyTheBrokerNoLongerKnowsIsStillReplaced() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        f.strategies.save(strategy);
        f.orders.save(pendingBaseBuy(strategy, "ord-gone"));   // the broker has no such order
        f.alpaca.latestPrice = new BigDecimal("8.00");
        f.alpaca.position = Optional.empty();

        f.service.pollStrategy(strategy.id());

        assertEquals(1, f.alpaca.buySubmissions, "genuinely missing, so it is placed again");
    }

    @Test
    void severalThreadsBuyingForTheSameStrategyAtOnceSendOnlyOneOrder() throws Exception {
        // A poll, an edit and a scheduled reposition can all reach the buy path for one strategy together.
        Fixture f = new Fixture();
        StrategyEngine engine = engineFor(f, new RecordingTradeEmailNotificationService(f.settingsService));
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        holdAt(f, "7.50");
        int threads = 8;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                engine.replaceLossLevelBuy(strategy, StrategyStage.BUY_LIMIT_1);
                return null;
            }));
        }
        start.countDown();
        for (java.util.concurrent.Future<?> future : futures) {
            future.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(1, f.alpaca.buySubmissions, "one order, however many threads asked");
        assertEquals(1, pendingLevelOne(f, strategy.id()));
    }

    @Test
    void aLossBuyIsNotCancelledWhileThePriceIsStillNearTheLevel() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        holdAt(f, "7.50");
        f.service.pollStrategy(strategy.id());

        holdAt(f, "8.10");
        f.service.pollStrategy(strategy.id());

        assertEquals(1, pendingLevelOne(f, strategy.id()), "8.10 is below the 8.16 stand-down price");
        assertTrue(events(f, strategy.id(), com.neuralarc.model.StrategyEventType.LOSS_LEVEL_STOOD_DOWN).isEmpty());
    }

    @Test
    void aBaseBuyThatTheAccountCannotAffordWaitsAndIsPlacedWhenFundsAppear() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.strategies.save(strategy);
        f.alpaca.latestPrice = new BigDecimal("8.00");
        f.alpaca.position = Optional.empty();
        // The entry is 10 shares @ $8.00 = $80; only $20 is free.
        f.alpaca.buyingPower = Optional.of(new BigDecimal("20.00"));

        f.service.pollStrategy(strategy.id());

        assertEquals(0, f.alpaca.buySubmissions);
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isEmpty());
        assertEquals(StrategyStatus.ACTIVE, f.strategies.findById(strategy.id()).orElseThrow().status(), "waiting is not failing");
        assertEquals(1, events(f, strategy.id(), com.neuralarc.model.StrategyEventType.BUY_WAITING_FOR_FUNDS).size());
        assertTrue(com.neuralarc.model.FundsWaitStatus.isWaiting(f.strategies.findById(strategy.id()).orElseThrow()),
                "the grid is told it is waiting for funds");

        f.service.pollStrategy(strategy.id());
        assertEquals(1, events(f, strategy.id(), com.neuralarc.model.StrategyEventType.BUY_WAITING_FOR_FUNDS).size(),
                "said once, not every poll");

        f.alpaca.buyingPower = Optional.of(new BigDecimal("500.00"));
        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isPresent());
        assertTrue(!com.neuralarc.model.FundsWaitStatus.isWaiting(f.strategies.findById(strategy.id()).orElseThrow()),
                "once the buy is placed the label goes away");
        assertEquals(1, f.alpaca.buySubmissions);
    }

    @Test
    void lossLevelTwoIsNeverPlacedUpFrontByAnyPath() {
        Fixture f = new Fixture();
        StrategyEngine engine = new StrategyEngine(
                f.strategies, f.orders, new StrategyStateMachine(f.events, new StrategyEventBus()),
                f.alpaca, f.settingsService, f.marketHoursService,
                new RecordingTradeEmailNotificationService(f.settingsService));
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        holdAt(f, "7.50");

        // An edit re-placing level 2 while level 1 has not filled must do nothing.
        StrategyOrder placed = engine.replaceLossLevelBuy(strategy, StrategyStage.BUY_LIMIT_2);

        assertEquals(null, placed);
        assertEquals(0, f.alpaca.buySubmissions);
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_2).isEmpty());
    }

    @Test
    void buyLimit2BlockedUntilBuyLimit1FullyFilled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        StrategyOrder partialL1 = f.filledOrder(strategy.id(), StrategyStage.BUY_LIMIT_1, 5, new BigDecimal("6.00"));
        partialL1.setStatus(StrategyOrderStatus.PARTIALLY_FILLED);
        f.addOrder(partialL1);
        f.alpaca.latestPrice = new BigDecimal("5.00");

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_2).isEmpty());
    }

    @Test
    void buyLimit2TriggersAfterBuyLimit1Filled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BUY_LIMIT_1, 5, new BigDecimal("6.00")));
        f.alpaca.latestPrice = new BigDecimal("5.00");

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_2).isPresent());
    }

    @Test
    void onTradeUpdateWithDuplicateSymbolsAppliesOnlyToMatchedStrategyOrder() {
        Fixture f = new Fixture();
        Strategy first = f.activeStrategy(false);
        Strategy second = new Strategy(
                UUID.randomUUID().toString(), "s2", "AAPL", StrategyMode.PAPER, StrategyStatus.ACTIVE,
                StrategyLifecycleState.CREATED,
                new BigDecimal("8.00"), 10,
                new BigDecimal("6.00"), 5,
                new BigDecimal("5.00"), 5,
                true, StopLossType.FIXED_PRICE, new BigDecimal("7.00"), BigDecimal.ZERO,
                false, BigDecimal.ZERO,
                true, new BigDecimal("10.00"), new BigDecimal("100.00"), true,
                false, ProfitHoldType.PERCENT_TRAILING, new BigDecimal("10.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                false, 25, new BigDecimal("300.00"), 2, Instant.now(), Instant.now()
        );
        f.strategies.save(second);

        StrategyOrder firstOrder = new StrategyOrder(
                UUID.randomUUID().toString(), first.id(), StrategyStage.BASE_BUY,
                "ord-first", "client-first", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        StrategyOrder secondOrder = new StrategyOrder(
                UUID.randomUUID().toString(), second.id(), StrategyStage.BASE_BUY,
                "ord-second", "client-second", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        f.orders.save(firstOrder);
        f.orders.save(secondOrder);

        Optional<String> appliedStrategyId = f.service.onTradeUpdate(new AlpacaTradeUpdateEvent(
                "fill",
                new AlpacaOrderData("ord-first", "client-first", "AAPL", "buy", "limit",
                        new BigDecimal("8.00"), new BigDecimal("10"), new BigDecimal("8.00"), "filled", "{}")
        ));

        assertEquals(Optional.of(first.id()), appliedStrategyId);
        Strategy firstUpdated = f.strategies.findById(first.id()).orElseThrow();
        Strategy secondUpdated = f.strategies.findById(second.id()).orElseThrow();
        assertEquals(StrategyOrderStatus.FILLED, f.orders.findByAlpacaOrderId("ord-first").orElseThrow().status());
        assertEquals(StrategyOrderStatus.SUBMITTED, f.orders.findByAlpacaOrderId("ord-second").orElseThrow().status());
        assertEquals(StrategyLifecycleState.CREATED, secondUpdated.currentState());
        assertTrue(secondUpdated.latestOrderStatus() == null || secondUpdated.latestOrderStatus().isBlank());
    }

    @Test
    void expiredBrokerOrderMarksStrategyExpiredForUi() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        StrategyOrder order = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY,
                "ord-expired", "client-expired", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        f.orders.save(order);

        Optional<String> appliedStrategyId = f.service.onTradeUpdate(new AlpacaTradeUpdateEvent(
                "expired",
                new AlpacaOrderData("ord-expired", "client-expired", "AAPL", "buy", "limit",
                        new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "expired", "{}")
        ));

        assertEquals(Optional.of(strategy.id()), appliedStrategyId);
        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.FAILED, updated.status());
        assertEquals(StrategyLifecycleState.FAILED, updated.currentState());
        assertEquals("expired", updated.latestOrderStatus());
        assertEquals(StrategyOrderStatus.CANCELED, f.orders.findByAlpacaOrderId("ord-expired").orElseThrow().status());
    }

    @Test
    void aLossBuyLevelIsPlacedEvenWhenThePositionAlreadyFillsTheQuantityLimit() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setMaxTotalQuantity(10);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("5.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("5.90"), "{}"));
        strategy.setAutomatedStopLossEnabled(false);
        f.strategies.save(strategy);

        f.service.pollStrategy(strategy.id());

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).orElseThrow().isPending(),
                "the level buys the requested quantity regardless of maxTotalQuantity");
    }

    @Test
    void aBaseBuyIsPlacedEvenWhenTheHiddenCapsAreLowerThanItsQuantity() {
        // The caps are no longer enforced: the operator asked for this quantity at this price.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setMaxTotalQuantity(5);
        strategy.setMaxCapitalAllowed(new BigDecimal("1.00"));
        strategy.setCurrentState(StrategyLifecycleState.QUEUED_FOR_OPEN);
        f.strategies.save(strategy);
        f.alpaca.position = Optional.empty();

        f.service.pollStrategy(strategy.id());

        assertTrue(f.strategies.findById(strategy.id()).orElseThrow().status() != StrategyStatus.FAILED,
                "a low hidden cap must not fail the strategy");
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isPresent(),
                "the base buy is placed for the requested quantity");
    }

    @Test
    void reReadingAnUnchangedOrderWritesNoEventButARealChangeDoes() {
        // An unchanged "new" order used to write "Order BASE_BUY is SUBMITTED" on every status check.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.orders.save(new StrategyOrder(UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY,
                "ord-base", "client-base", "AAPL", StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO, new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED, Instant.now(), Instant.now(), null, "{}"));
        AlpacaOrderData stillNew = new AlpacaOrderData("ord-base", "client-base", "AAPL", "buy", "limit",
                new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}");
        f.service.onTradeUpdate(new AlpacaTradeUpdateEvent("new", stillNew));
        int afterFirst = f.events.findByStrategyId(strategy.id()).size();

        f.service.onTradeUpdate(new AlpacaTradeUpdateEvent("new", stillNew));
        f.service.onTradeUpdate(new AlpacaTradeUpdateEvent("new", stillNew));

        assertEquals(afterFirst, f.events.findByStrategyId(strategy.id()).size(), "nothing changed, nothing recorded");
        f.service.onTradeUpdate(new AlpacaTradeUpdateEvent("fill", new AlpacaOrderData("ord-base", "client-base", "AAPL",
                "buy", "limit", new BigDecimal("8.00"), new BigDecimal("8.00"), new BigDecimal("10"), "filled", "{}")));
        assertTrue(f.events.findByStrategyId(strategy.id()).size() > afterFirst, "a fill is recorded");
    }

    @Test
    void lossBuyLevelsDoNotTriggerWhenDisabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setLossBuyLevelsEnabled(false);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("5.00");

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).isEmpty());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_2).isEmpty());
    }

    @Test
    void stopLossTriggersAfterFillWhenPriceDropsBelowThreshold() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("6.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("6.90"), "{}"));

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.STOP_LOSS).isPresent());
    }

    @Test
    void anUnfilledEntryDoesNotMonitorOrSellAStopLossOnAnotherEntrysBrokerPosition() {
        // Two entries on one symbol: the broker position belongs to the other one. This entry's base buy
        // is still working, so its stop loss must neither activate nor sell, and a row wrongly moved to
        // STOP_LOSS_ACTIVE goes back to showing its working entry.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.STOP_LOSS_ACTIVE);
        f.strategies.save(strategy);
        f.addOrder(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY,
                "ord-working", "client-working", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));
        f.alpaca.orderById.put("ord-working", new AlpacaOrderData("ord-working", "client-working", "AAPL", "buy",
                "limit", new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));
        f.alpaca.latestPrice = new BigDecimal("6.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("6.90"), "{}"));

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.STOP_LOSS).isEmpty(),
                "no stop-loss sell on shares this entry never bought");
        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, f.strategies.findById(strategy.id()).orElseThrow().currentState());
    }

    @Test
    void anUnfilledEntryLeftInStopLossActiveIsPutBackEvenWhenTheSymbolHasNoBrokerPosition() {
        // The stale state outlives the other entry's position: shares are 0 everywhere, the base buy is
        // still working, and the row must stop claiming a stop loss is active.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.STOP_LOSS_ACTIVE);
        f.strategies.save(strategy);
        f.addOrder(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY,
                "ord-working", "client-working", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        ));
        f.alpaca.orderById.put("ord-working", new AlpacaOrderData("ord-working", "client-working", "AAPL", "buy",
                "limit", new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));
        f.alpaca.latestPrice = new BigDecimal("7.50");
        f.alpaca.position = Optional.empty();

        f.service.pollStrategy(strategy.id());

        assertEquals(StrategyLifecycleState.BASE_BUY_PLACED, f.strategies.findById(strategy.id()).orElseThrow().currentState());
    }

    @Test
    void anExitSellsOnlyThisEntrysSharesWhenAnotherEntryInTheSymbolHoldsTheRest() {
        // Two entries on AAPL (4 and 6 shares) share one broker position of 10. A stop loss on the first
        // must sell its 4, not the netted 10, or the second entry has nothing left to sell.
        Fixture f = new Fixture();
        Strategy first = f.activeStrategy(false);
        Strategy second = f.activeStrategy(false);
        f.addOrder(f.filledOrder(first.id(), StrategyStage.BASE_BUY, 4, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(second.id(), StrategyStage.BASE_BUY, 6, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("6.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("6.90"), "{}"));

        f.service.pollStrategy(first.id());

        StrategyOrder stop = f.orders.findLatestByStrategyStage(first.id(), StrategyStage.STOP_LOSS).orElseThrow();
        assertEquals(0, new BigDecimal("4").compareTo(stop.requestedQuantity()), "sold " + stop.requestedQuantity());
    }

    @Test
    void anEntryAloneInItsSymbolStillSellsEverythingTheBrokerHolds() {
        Fixture f = new Fixture();
        Strategy only = f.activeStrategy(false);
        f.addOrder(f.filledOrder(only.id(), StrategyStage.BASE_BUY, 4, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("6.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("6.90"), "{}"));

        f.service.pollStrategy(only.id());

        StrategyOrder stop = f.orders.findLatestByStrategyStage(only.id(), StrategyStage.STOP_LOSS).orElseThrow();
        assertEquals(0, BigDecimal.TEN.compareTo(stop.requestedQuantity()), "the 6 shares bought outside the app are sold too");
    }

    @Test
    void aStopLossAndTheMissingSellTriggerRepairNeverSellMoreThanIsHeld() {
        // Replays MRVL on Sept 1: one share, a sell-trigger strategy whose broker order had gone, and the
        // price through the stop. One poll placed a STOP_LOSS sell and then, from a stale order list,
        // "restored" a full-size TARGET_SELL. Both filled and the account went short a share.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setProfitControlMode(ProfitControlMode.SELL_TRIGGER);
        strategy.setTargetSellEnabled(true);
        strategy.setTargetSellPrice(new BigDecimal("12.00"));
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 1, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("6.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", BigDecimal.ONE, new BigDecimal("8.00"), new BigDecimal("6.90"), "{}"));

        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> sells = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.side() == StrategyOrderSide.SELL)
                .toList();
        assertEquals(1, sells.size(), "one share, one sell: " + sells);
        assertEquals(StrategyStage.STOP_LOSS, sells.get(0).stage());
    }

    @Test
    void aLossBuyLevelEditedAfterItFilledBuysAgainAtTheNewPrice() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setAutomatedStopLossEnabled(false);
        strategy.setCurrentState(StrategyLifecycleState.BUY_LIMIT_2_FILLED);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BUY_LIMIT_1, 5, new BigDecimal("6.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BUY_LIMIT_2, 5, new BigDecimal("5.00")));
        strategy.setBuyLimit1Price(new BigDecimal("7.50"));
        f.strategies.save(strategy);
        f.alpaca.latestPrice = new BigDecimal("7.40");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("20"), new BigDecimal("6.50"), new BigDecimal("7.40"), "{}"));

        f.service.pollStrategy(strategy.id());

        long working = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BUY_LIMIT_1 && order.isPending())
                .count();
        assertEquals(1, working, "the edited level is armed again");
    }

    @Test
    void theNextLossBuyLevelRestsAtItsPriceAndTheOneAfterWaitsForIt() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setAutomatedStopLossEnabled(false);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("7.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", BigDecimal.TEN, new BigDecimal("8.00"), new BigDecimal("7.90"), "{}"));

        f.service.pollStrategy(strategy.id());
        f.service.pollStrategy(strategy.id());

        StrategyOrder level1 = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).orElseThrow();
        assertEquals(0, new BigDecimal("6.00").compareTo(level1.limitPrice()));
        assertTrue(level1.isPending());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_2).isEmpty(),
                "level 2 waits for level 1 to fill");
        assertEquals(1, f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BUY_LIMIT_1).count(), "not re-placed every poll");
    }

    @Test
    void aLossBuyLevelIsPlacedEvenWhenItWouldExceedTheCapitalLimit() {
        // NBIS: the caps refused every poll, so a dip through the level never bought. The operator's
        // level is an instruction to buy that quantity at that price, whatever the caps say.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setAutomatedStopLossEnabled(false);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setMaxCapitalAllowed(new BigDecimal("80.00"));
        strategy.setLastError(Strategy.LOSS_BUY_BLOCKED_PREFIX + "Buy Limit 1 - Projected capital exceeds maxCapitalAllowed");
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("7.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", BigDecimal.TEN, new BigDecimal("8.00"), new BigDecimal("7.90"), "{}"));

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).orElseThrow().isPending());
        String error = f.strategies.findById(strategy.id()).orElseThrow().lastError();
        assertTrue(error == null || !error.startsWith(Strategy.LOSS_BUY_BLOCKED_PREFIX), "stale refusal cleared: " + error);
    }

    @Test
    void aSellTriggerRestsALimitSellAtTheTriggerPriceBeforeThePriceReachesIt() {
        // AIFU: the trigger was $10.45 and the price touched it between polls, so nothing sold.
        // The limit sell must already be working at the broker while the price is still below.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setProfitControlMode(ProfitControlMode.SELL_TRIGGER);
        strategy.setTargetSellEnabled(true);
        strategy.setTargetSellPrice(new BigDecimal("10.45"));
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 1, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("9.16");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", BigDecimal.ONE, new BigDecimal("8.00"), new BigDecimal("9.16"), "{}"));

        f.service.pollStrategy(strategy.id());

        StrategyOrder resting = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();
        assertEquals(0, new BigDecimal("10.45").compareTo(resting.limitPrice()), "limit " + resting.limitPrice());
        assertEquals(StrategyOrderSide.SELL, resting.side());
        assertTrue(resting.isPending());
    }

    @Test
    void aRestingSellTriggerIsNotPlacedTwiceOnLaterPolls() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setProfitControlMode(ProfitControlMode.SELL_TRIGGER);
        strategy.setTargetSellEnabled(true);
        strategy.setTargetSellPrice(new BigDecimal("10.45"));
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 1, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("9.16");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", BigDecimal.ONE, new BigDecimal("8.00"), new BigDecimal("9.16"), "{}"));

        f.service.pollStrategy(strategy.id());
        f.service.pollStrategy(strategy.id());

        long sells = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.side() == StrategyOrderSide.SELL && order.isPending())
                .count();
        assertEquals(1, sells, "one working sell, not one per poll");
    }

    @Test
    void aStopLossCancelsTheRestingTargetSellBeforeSelling() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 1, new BigDecimal("8.00")));
        f.addOrder(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL,
                "ord-resting", "client-resting", "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT,
                new BigDecimal("12.00"), BigDecimal.ZERO,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.PENDING,
                Instant.now().minusSeconds(90), Instant.now().minusSeconds(90), null, "{}"
        ));
        f.alpaca.orderById.put("ord-resting", new AlpacaOrderData("ord-resting", "client-resting", "AAPL", "sell",
                "limit", new BigDecimal("12.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));
        f.alpaca.latestPrice = new BigDecimal("6.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", BigDecimal.ONE, new BigDecimal("8.00"), new BigDecimal("6.90"), "{}"));

        f.service.pollStrategy(strategy.id());

        assertEquals(StrategyOrderStatus.CANCELED, f.orders.findByAlpacaOrderId("ord-resting").orElseThrow().status(),
                "the resting target sell is cancelled first");
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.STOP_LOSS).isPresent());
        long working = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.side() == StrategyOrderSide.SELL && order.isPending())
                .count();
        assertEquals(1, working, "only the stop-loss sell is left working");
    }

    @Test
    void aStopLossWaitsWhenTheRestingSellCannotBeConfirmedCancelled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 1, new BigDecimal("8.00")));
        f.addOrder(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL,
                "ord-stuck", "client-stuck", "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT,
                new BigDecimal("12.00"), BigDecimal.ZERO,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.PENDING,
                Instant.now().minusSeconds(90), Instant.now().minusSeconds(90), null, "{}"
        ));
        f.alpaca.orderById.put("ord-stuck", new AlpacaOrderData("ord-stuck", "client-stuck", "AAPL", "sell",
                "limit", new BigDecimal("12.00"), BigDecimal.ZERO, BigDecimal.ZERO, "new", "{}"));
        f.alpaca.leaveCancelPending.add("ord-stuck");
        f.alpaca.latestPrice = new BigDecimal("6.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", BigDecimal.ONE, new BigDecimal("8.00"), new BigDecimal("6.90"), "{}"));

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.STOP_LOSS).isEmpty(),
                "no second sell while the first may still fill");
    }

    @Test
    void stopLossDoesNotTriggerWhenDisabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setAutomatedStopLossEnabled(false);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("6.90");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("6.90"), "{}"));

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.STOP_LOSS).isEmpty());
    }

    @Test
    void targetSellPlacesLimitSellWhenProfitHoldDisabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).isPresent());
    }

    @Test
    void targetSellReplacesPendingOrderWhenPositionQuantityChanges() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));

        f.service.pollStrategy(strategy.id());

        StrategyOrder initialOrder = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();
        assertEquals(0, initialOrder.requestedQuantity().compareTo(new BigDecimal("10")));
        assertTrue(f.alpaca.orderById.containsKey(initialOrder.alpacaOrderId()));

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("15"), new BigDecimal("8.00"), new BigDecimal("10.20"), "{}"));
        f.alpaca.latestPrice = new BigDecimal("10.20");
        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> targetSells = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.TARGET_SELL)
                .toList();
        assertEquals(2, targetSells.size());
        StrategyOrder replacedOrder = targetSells.stream()
                .filter(order -> order.isPending())
                .findFirst()
                .orElseThrow();
        assertEquals(0, replacedOrder.requestedQuantity().compareTo(new BigDecimal("15")));
        StrategyOrder canceledInitial = f.orders.findByAlpacaOrderId(initialOrder.alpacaOrderId()).orElseThrow();
        assertEquals(StrategyOrderStatus.CANCELED, canceledInitial.status());
        assertFalse(f.alpaca.orderById.containsKey(initialOrder.alpacaOrderId()));
    }

    @Test
    void averageDownRepricesTheTargetSellFromTheNewAverageNotTheMarket() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));
        f.service.pollStrategy(strategy.id());
        StrategyOrder initial = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();
        assertEquals(0, new BigDecimal("10.00").compareTo(initial.limitPrice()));

        // Average down: 10 more bought at $6.00 after the target was placed; the broker now holds 20 @ $7.00.
        // The market ($7.50) is below both targets: a sell priced at the market would lose money.
        f.orders.save(filledBuy(strategy.id(), "10", "6.00", initial.submittedAt().plusSeconds(60)));
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("20"), new BigDecimal("7.00"), new BigDecimal("7.50"), "{}"));
        f.alpaca.latestPrice = new BigDecimal("7.50");
        f.service.pollStrategy(strategy.id());

        StrategyOrder replacement = pendingTargetSell(f, strategy);
        assertEquals(0, replacement.requestedQuantity().compareTo(new BigDecimal("20")), "covers the whole new position");
        assertEquals(0, new BigDecimal("8.75").compareTo(replacement.limitPrice()),
                "same 25% margin over the new $7.00 average (10.00 x 7/8), not the $7.50 market");
        assertEquals(0, new BigDecimal("8.75").compareTo(f.strategies.findById(strategy.id()).orElseThrow().targetSellPrice()),
                "the strategy's own target moves with it");
        assertEquals(StrategyOrderStatus.CANCELED, f.orders.findByAlpacaOrderId(initial.alpacaOrderId()).orElseThrow().status());
    }

    @Test
    void aRestoredTargetSellKeepsItsPriceInsteadOfSellingAtTheMarket() {
        // The reported losses: a target sell lost at the broker was re-placed at the opening price,
        // below the position's cost, and filled at once.
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));
        f.service.pollStrategy(strategy.id());
        StrategyOrder initial = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();

        f.alpaca.orderById.remove(initial.alpacaOrderId());
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("7.60"), "{}"));
        f.alpaca.latestPrice = new BigDecimal("7.60");
        f.service.pollStrategy(strategy.id());

        StrategyOrder restored = pendingTargetSell(f, strategy);
        assertEquals(0, new BigDecimal("10.00").compareTo(restored.limitPrice()), "not the $7.60 market");
        assertEquals(0, restored.requestedQuantity().compareTo(new BigDecimal("10")));
    }

    @Test
    void aReplacementKeepsTheEarlierOrdersTimeInForce() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        f.strategies.save(strategy);
        f.alpaca.latestPrice = new BigDecimal("9.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.00"), "{}"));
        // A GTC target already working, as the Place Sell Trigger action creates one.
        String clientOrderId = "AAPL_TARGET_SELL_gtc";
        f.alpaca.orderById.put("ord-gtc", new AlpacaOrderData("ord-gtc", clientOrderId, "AAPL", "sell", "limit",
                new BigDecimal("10.00"), Monetary.zero(), Monetary.zero(), "new", "{}"));
        Instant placedAt = Instant.now().minusSeconds(120);
        f.orders.save(new StrategyOrder(UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL, "ord-gtc",
                clientOrderId, "AAPL", StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal("10.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED, placedAt, placedAt,
                null, "{}", TimeInForce.GTC));

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("15"), new BigDecimal("8.00"), new BigDecimal("9.00"), "{}"));
        f.service.pollStrategy(strategy.id());

        StrategyOrder replacement = pendingTargetSell(f, strategy);
        assertEquals(0, replacement.requestedQuantity().compareTo(new BigDecimal("15")));
        assertEquals(TimeInForce.GTC, replacement.timeInForce(), "a GTC target must not lapse into a DAY order");
        assertEquals(TimeInForce.GTC, f.alpaca.lastLimitSellTimeInForce);
        assertEquals(0, new BigDecimal("10.00").compareTo(replacement.limitPrice()),
                "no average-down explains the change, so the limit is left alone");
    }

    @Test
    void aSellThatFillsDuringItsCancelIsRecordedNotReplaced() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));
        f.service.pollStrategy(strategy.id());
        StrategyOrder initial = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();

        f.alpaca.fillOnCancel.add(initial.alpacaOrderId());
        f.orders.save(filledBuy(strategy.id(), "10", "6.00", initial.submittedAt().plusSeconds(60)));
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("20"), new BigDecimal("7.00"), new BigDecimal("7.50"), "{}"));
        f.alpaca.latestPrice = new BigDecimal("7.50");
        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> targetSells = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.TARGET_SELL)
                .toList();
        assertEquals(1, targetSells.size(), "no second sell is stacked on the one that filled");
        assertEquals(StrategyOrderStatus.FILLED, targetSells.getFirst().status(), "the fill is recorded, not written off as a cancel");
    }

    @Test
    void anUnconfirmedCancelIsRetriedLaterRatherThanStacked() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));
        f.service.pollStrategy(strategy.id());
        StrategyOrder initial = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();

        f.alpaca.leaveCancelPending.add(initial.alpacaOrderId());
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("15"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));
        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> targetSells = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.TARGET_SELL)
                .toList();
        assertEquals(1, targetSells.size(), "the shares are still reserved by the old order, so nothing new is placed yet");
        assertTrue(targetSells.getFirst().isPending(), "the old order is not written off until the broker confirms");
    }

    private static StrategyOrder pendingTargetSell(Fixture f, Strategy strategy) {
        return f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.TARGET_SELL && order.isPending())
                .findFirst()
                .orElseThrow();
    }

    private static StrategyOrder filledBuy(String strategyId, String quantity, String price, Instant filledAt) {
        return new StrategyOrder(UUID.randomUUID().toString(), strategyId, StrategyStage.MANUAL_BUY, "ord-avg-" + UUID.randomUUID(),
                "AAPL_MANUAL_BUY_x", "AAPL", StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal(price), BigDecimal.ZERO,
                new BigDecimal(quantity), new BigDecimal(quantity), new BigDecimal(price), StrategyOrderStatus.FILLED,
                filledAt, filledAt, filledAt, "{}", TimeInForce.DAY);
    }

    @Test
    void targetSellRecreatesPendingOrderWhenBrokerOrderGoesMissing() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));

        f.service.pollStrategy(strategy.id());

        StrategyOrder initialOrder = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();
        f.alpaca.orderById.remove(initialOrder.alpacaOrderId());

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.40"), "{}"));
        f.alpaca.latestPrice = new BigDecimal("9.40");
        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> targetSells = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.TARGET_SELL)
                .toList();
        assertEquals(2, targetSells.size());
        StrategyOrder replacementOrder = targetSells.stream()
                .filter(order -> order.isPending())
                .findFirst()
                .orElseThrow();
        assertEquals(0, replacementOrder.requestedQuantity().compareTo(new BigDecimal("10")));
        StrategyOrder canceledInitial = f.orders.findByAlpacaOrderId(initialOrder.alpacaOrderId()).orElseThrow();
        assertEquals(StrategyOrderStatus.CANCELED, canceledInitial.status());
    }

    @Test
    void anExpiredExitOrderDoesNotFailARowThatStillHoldsShares() {
        Fixture f = new Fixture();
        StrategyEngine engine = new StrategyEngine(
                f.strategies, f.orders, new StrategyStateMachine(f.events, new StrategyEventBus()),
                f.alpaca, f.settingsService, f.marketHoursService,
                new RecordingTradeEmailNotificationService(f.settingsService));
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        f.strategies.save(strategy);
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "buy-1", "buy-client", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), new BigDecimal("8.00"),
                new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("8.00"), StrategyOrderStatus.FILLED,
                Instant.now(), Instant.now(), Instant.now(), "{}"));
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL, "sell-1", "sell-client", "AAPL",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, new BigDecimal("12.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"));

        engine.applyStreamingOrderUpdate(new AlpacaOrderData("sell-1", "sell-client", "AAPL", "sell", "limit",
                new BigDecimal("12.00"), BigDecimal.ZERO, BigDecimal.ZERO, "expired", "{}", Instant.now()));

        Strategy persisted = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, persisted.status(), "shares are still held, so it is not 'Position Closed'");
        assertTrue(persisted.currentState() != StrategyLifecycleState.FAILED);
    }

    @Test
    void anExpiredEntryOrderStillFailsARowThatHoldsNothing() {
        Fixture f = new Fixture();
        StrategyEngine engine = new StrategyEngine(
                f.strategies, f.orders, new StrategyStateMachine(f.events, new StrategyEventBus()),
                f.alpaca, f.settingsService, f.marketHoursService,
                new RecordingTradeEmailNotificationService(f.settingsService));
        Strategy strategy = f.activeStrategy(false);
        f.strategies.save(strategy);
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY, "buy-2", "buy-client-2", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"));

        engine.applyStreamingOrderUpdate(new AlpacaOrderData("buy-2", "buy-client-2", "AAPL", "buy", "limit",
                new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "expired", "{}", Instant.now()));

        assertEquals(StrategyStatus.FAILED, f.strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void targetSellImmediateFillSendsSellExecutedEmail() throws Exception {
        Fixture f = new Fixture();
        RecordingTradeEmailNotificationService emailService = new RecordingTradeEmailNotificationService(f.settingsService);
        StrategyStateMachine stateMachine = new StrategyStateMachine(f.events, new StrategyEventBus());
        StrategyEngine engine = new StrategyEngine(
                f.strategies,
                f.orders,
                stateMachine,
                f.alpaca,
                f.settingsService,
                f.marketHoursService,
                emailService
        );
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.nextLimitSellStatus = "filled";
        f.alpaca.nextLimitSellFilledQuantity = new BigDecimal("10");
        f.alpaca.nextLimitSellFilledAveragePrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));

        engine.reconcile(strategy);

        StrategyOrder sellOrder = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).orElseThrow();
        assertEquals(StrategyOrderStatus.FILLED, sellOrder.status());
        assertEquals(StrategyLifecycleState.COMPLETED, f.strategies.findById(strategy.id()).orElseThrow().currentState());
        assertEquals(List.of("AAPL:TARGET_SELL:FILLED"), emailService.sellExecuted);
    }

    @Test
    void targetSellPlacesBrokerTrailingStopWhenEnabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setAlpacaTrailingStopEnabled(true);
        strategy.setProfitHoldType(ProfitHoldType.FIXED_AMOUNT_TRAILING);
        strategy.setProfitHoldAmount(new BigDecimal("0.75"));
        f.strategies.save(strategy);
        f.alpaca.latestPrice = new BigDecimal("10.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));

        f.service.pollStrategy(strategy.id());

        StrategyOrder exit = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).orElseThrow();
        assertEquals(StrategyOrderType.TRAILING_STOP, exit.orderType());
        assertEquals("ALPACA_TRAILING_STOP", f.strategies.findById(strategy.id()).orElseThrow().lastTriggeredRuleType());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).isEmpty());
    }

    @Test
    void anUnchangedPollIsLoggedOnceNotOnEveryCycle() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(true);
        f.strategies.save(strategy);
        f.alpaca.latestPrice = new BigDecimal("9.00");
        f.alpaca.position = Optional.empty();
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(StrategyEngine.class.getName());
        List<String> infoLines = new ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord record) {
                if (record.getLevel().intValue() >= java.util.logging.Level.INFO.intValue()) {
                    infoLines.add(record.getMessage() == null ? "" : record.getMessage());
                }
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        long startedAfterSettling;
        long skippedAfterSettling;
        try {
            // The first polls may legitimately change state; once settled, repeats must stay silent.
            for (int i = 0; i < 2; i++) {
                f.alpaca.latestPrice = new BigDecimal("9.00").add(new BigDecimal(i));
                f.service.pollStrategy(strategy.id());
            }
            startedAfterSettling = infoLines.stream().filter(line -> line.contains("[POLL][STARTED]")).count();
            skippedAfterSettling = infoLines.stream().filter(line -> line.contains("[STOP_LOSS][SKIPPED]")).count();
            for (int i = 2; i < 6; i++) {
                f.alpaca.latestPrice = new BigDecimal("9.00").add(new BigDecimal(i));
                f.service.pollStrategy(strategy.id());
            }
        } finally {
            logger.removeHandler(handler);
        }

        long started = infoLines.stream().filter(line -> line.contains("[POLL][STARTED]")).count();
        long skippedStopLoss = infoLines.stream().filter(line -> line.contains("[STOP_LOSS][SKIPPED]")).count();
        assertEquals(startedAfterSettling, started, "a poll whose only change is the price is not new");
        assertEquals(skippedAfterSettling, skippedStopLoss, "the same skip repeats silently");
        assertTrue(infoLines.stream().noneMatch(line -> line.contains("Poll Evaluation") || line.contains("End Poll")),
                "no per-poll banners at INFO");
    }

    @Test
    void targetSellDisabledBlocksProfitExitEvaluation() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(true);
        strategy.setTargetSellEnabled(false);
        f.strategies.save(strategy);
        f.alpaca.latestPrice = new BigDecimal("11.00");
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("11.00"), "{}"));

        f.service.pollStrategy(strategy.id());

        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).isEmpty());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).isEmpty());
    }

    @Test
    void targetSellStateIsNotOverwrittenByStopLossMonitoringOnLaterPoll() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));

        f.service.pollStrategy(strategy.id());
        Strategy afterSellTrigger = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyLifecycleState.SELL_PLACED, afterSellTrigger.currentState());

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.10"), "{}"));
        f.service.pollStrategy(strategy.id());
        Strategy afterSecondPoll = f.strategies.findById(strategy.id()).orElseThrow();

        assertEquals(StrategyLifecycleState.SELL_PLACED, afterSecondPoll.currentState());
        assertEquals("SELL_RULE", afterSecondPoll.lastTriggeredRuleType());
    }

    @Test
    void profitHoldRestsATrailingExitAtTheBrokerAndRaisesItWithTheStock() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(true);

        // Below the $10.00 threshold: nothing is armed and nothing rests at the broker.
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.50"), "{}"));
        f.service.pollStrategy(strategy.id());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).isEmpty());

        // Threshold reached: the hold arms and rests a real limit sell 10% under the peak. That order
        // fills between polls, which is what a spike-and-fall used to escape entirely.
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.50"), "{}"));
        f.service.pollStrategy(strategy.id());
        assertEquals(new BigDecimal("9.45"),
                f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).orElseThrow().limitPrice());

        // A new high raises the resting exit.
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("11.00"), "{}"));
        f.service.pollStrategy(strategy.id());
        assertEquals(new BigDecimal("9.90"),
                f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).orElseThrow().limitPrice());

        // A fall does not: the trail follows the stock up, never down.
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.85"), "{}"));
        f.service.pollStrategy(strategy.id());
        assertEquals(new BigDecimal("9.90"),
                f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).orElseThrow().limitPrice());
    }

    @Test
    void aPeakSeenOnlyInTheSessionHighStillArmsTheHold() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(true);
        // The stock printed 12.00 between two polls; the app only ever sees 9.00 itself.
        SessionHighCache.shared().record("AAPL",
                java.time.LocalDate.now(java.time.ZoneId.of("America/New_York")), new BigDecimal("12.00"));

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.00"), "{}"));
        f.service.pollStrategy(strategy.id());

        assertEquals(new BigDecimal("12.00"),
                f.strategies.findById(strategy.id()).orElseThrow().highestObservedPriceAfterTarget(),
                "the day's high arms the hold even though no poll ever saw it");
        assertEquals(new BigDecimal("10.80"),
                f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).orElseThrow().limitPrice());
    }

    @Test
    void profitHoldModeUsesProfitActivationThresholdWhenSellTriggerDisabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(true);
        strategy.setTargetSellEnabled(false);
        strategy.setProfitControlMode(ProfitControlMode.PROFIT_HOLD);
        strategy.setAutomaticStopSellThresholdType(ThresholdType.PERCENTAGE);
        strategy.setAutomaticStopSellThreshold(new BigDecimal("25.00"));
        strategy.setProfitHoldType(ProfitHoldType.PERCENT_TRAILING);
        strategy.setProfitHoldPercent(new BigDecimal("10.00"));
        f.strategies.save(strategy);

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.90"), "{}"));
        f.service.pollStrategy(strategy.id());
        assertEquals(0, f.strategies.findById(strategy.id()).orElseThrow().highestObservedPriceAfterTarget().compareTo(BigDecimal.ZERO));
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).isEmpty());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.TARGET_SELL).isEmpty());

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.50"), "{}"));
        f.service.pollStrategy(strategy.id());
        assertEquals(new BigDecimal("10.50"), f.strategies.findById(strategy.id()).orElseThrow().highestObservedPriceAfterTarget());
        StrategyOrder rested = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).orElseThrow();
        assertEquals(new BigDecimal("9.45"), rested.limitPrice(), "10% under the 10.50 peak, and above the 8.00 cost");

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.40"), "{}"));
        f.service.pollStrategy(strategy.id());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).isPresent());
    }

    @Test
    void automaticStopSellUsesProfitActivationThresholdAndConfiguredTrailingValue() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setTargetSellEnabled(false);
        strategy.setProfitControlMode(ProfitControlMode.AUTOMATIC_STOP_SELL);
        strategy.setAutomaticStopSellThresholdType(ThresholdType.FIXED_AMOUNT);
        strategy.setAutomaticStopSellThreshold(new BigDecimal("2.00"));
        strategy.setAutomaticStopSellTrailingType(TrailingType.FIXED_AMOUNT);
        strategy.setAutomaticStopSellTrailingValue(new BigDecimal("0.75"));
        f.strategies.save(strategy);

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("9.99"), "{}"));
        f.service.pollStrategy(strategy.id());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).isEmpty());

        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));
        f.service.pollStrategy(strategy.id());

        StrategyOrder exit = f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.PROFIT_EXIT).orElseThrow();
        assertEquals(StrategyOrderType.TRAILING_STOP, exit.orderType());
        assertEquals(BigDecimal.ZERO, f.alpaca.lastTrailPercent);
        assertEquals(new BigDecimal("0.75"), f.alpaca.lastTrailPrice);
    }

    @Test
    void maxQuantityAndCapitalRiskControlsNoLongerBlockLossBuyLevels() {
        Fixture f = new Fixture();
        Strategy strategy = new Strategy(
                UUID.randomUUID().toString(), "risk", "AAPL", StrategyMode.PAPER, StrategyStatus.ACTIVE,
                StrategyLifecycleState.CREATED,
                new BigDecimal("8.00"), 10,
                new BigDecimal("6.00"), 5,
                new BigDecimal("5.00"), 5,
                true, StopLossType.FIXED_PRICE, new BigDecimal("7.00"), BigDecimal.ZERO,
                false, BigDecimal.ZERO,
                true, new BigDecimal("10.00"), new BigDecimal("100.00"), true,
                false, ProfitHoldType.PERCENT_TRAILING, new BigDecimal("10.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                false, 10, new BigDecimal("80.00"), 2, Instant.now(), Instant.now()
        );
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.alpaca.latestPrice = new BigDecimal("6.00");

        f.service.pollStrategy(strategy.id());

        // 10 held + 5 more is over the 80.00 capital and 10 quantity caps, but the level is the operator's
        // explicit instruction, so it is placed as configured and the strategy stays active.
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BUY_LIMIT_1).orElseThrow().isPending());
        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
    }

    @Test
    void pollingRecreatesBaseBuyWhenRemoteOrderIsMissing() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        StrategyOrder pendingBase = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY,
                "ord-missing", "client-missing", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        f.orders.save(pendingBase);
        f.alpaca.latestPrice = new BigDecimal("8.00");
        f.alpaca.position = Optional.empty();
        f.alpaca.orderById.clear();

        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> strategyOrders = f.orders.findByStrategyId(strategy.id());
        long submittedBaseOrders = strategyOrders.stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .filter(order -> order.status() == StrategyOrderStatus.SUBMITTED || order.status() == StrategyOrderStatus.PENDING)
                .count();
        assertTrue(submittedBaseOrders >= 1);
        assertTrue(strategyOrders.stream()
                .filter(order -> "ord-missing".equals(order.alpacaOrderId()))
                .allMatch(order -> order.status() == StrategyOrderStatus.CANCELED));
    }

    @Test
    void manualCancelDuringInFlightPollDoesNotRecreateBaseBuy() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        StrategyOrder pendingBase = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY,
                "ord-missing", "client-missing", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        f.orders.save(pendingBase);
        f.alpaca.position = Optional.empty();
        f.alpaca.orderById.clear();
        f.alpaca.blockNextOpenOrdersCall();

        Thread pollingThread = new Thread(() -> f.service.pollStrategy(strategy.id()), "test-poll-in-flight");
        pollingThread.start();
        assertTrue(f.alpaca.awaitOpenOrdersBlock(), "Poll must reach deterministic open-orders gate");

        Strategy paused = f.strategies.findById(strategy.id()).orElseThrow();
        paused.setStatus(StrategyStatus.PAUSED);
        paused.setCurrentState(StrategyLifecycleState.PAUSED);
        paused.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);
        f.strategies.save(paused);

        f.alpaca.releaseBlockedOpenOrders();
        pollingThread.join(3000L);

        Strategy after = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.PAUSED, after.status());
        assertEquals(PauseReason.MANUAL_LIMIT_BUY_CANCELED, after.pauseReason());

        List<StrategyOrder> ordersAfter = f.orders.findByStrategyId(strategy.id());
        long baseBuyOrders = ordersAfter.stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .count();
        assertEquals(1L, baseBuyOrders, "No additional base-buy order should be created after manual cancel during in-flight poll");
    }

    @Test
    void aPausedWorkspaceIsNotPolledAndOthersAre() throws Exception {
        Fixture f = new Fixture();
        PollingPauseRegistry registry = new PollingPauseRegistry();
        f.service.setPollingPauseRegistry(registry);
        Strategy paused = f.activeStrategy("AAPL", false);
        paused.setWorkspaceId("ws-paused");
        paused.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(paused);
        Strategy running = f.activeStrategy("MSFT", false);
        running.setWorkspaceId("ws-running");
        running.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(running);
        registry.pause(StrategyMode.PAPER, "ws-paused");

        int due = f.service.pollDueStrategies();

        assertEquals(1, due, "only the running workspace is dispatched");
        f.awaitLastPolledAfter(running.id(), Instant.now().minusSeconds(30), "the running workspace keeps polling");
        assertTrue(f.strategies.findById(paused.id()).orElseThrow().lastPolledAt()
                .isBefore(Instant.now().minusSeconds(30)), "the paused workspace was never polled");
        assertEquals(0, f.alpaca.openOrderCallsForSymbol("AAPL"));
    }

    @Test
    void pausingAllStocksStopsEveryRowAndResumingPollsThemAgain() throws Exception {
        Fixture f = new Fixture();
        PollingPauseRegistry registry = new PollingPauseRegistry();
        f.service.setPollingPauseRegistry(registry);
        Strategy strategy = f.activeStrategy("AAPL", false);
        strategy.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(strategy);
        registry.pause(StrategyMode.PAPER, null);

        assertEquals(0, f.service.pollDueStrategies());
        assertEquals(StrategyStatus.ACTIVE, f.strategies.findById(strategy.id()).orElseThrow().status(),
                "pausing polling does not touch the strategy");

        registry.resume(StrategyMode.PAPER, null);

        assertEquals(1, f.service.pollDueStrategies());
        f.awaitLastPolledAfter(strategy.id(), Instant.now().minusSeconds(30), "polling resumes");
    }

    @Test
    void pollDueStrategiesReturnsImmediatelyAndOtherStrategiesContinueWhileOnePollIsBlocked() throws Exception {
        Fixture f = new Fixture();
        Strategy blocked = f.activeStrategy("AAPL", false);
        Strategy fast = f.activeStrategy("MSFT", false);
        Instant blockedBaseline = Instant.now().minusSeconds(60);
        Instant fastBaseline = Instant.now().minusSeconds(60);
        blocked.setLastPolledAt(blockedBaseline);
        fast.setLastPolledAt(fastBaseline);
        f.strategies.save(blocked);
        f.strategies.save(fast);
        f.alpaca.blockOpenOrdersForSymbol(blocked.symbol());
        // The combined per-cycle snapshot batch would otherwise short-circuit the per-symbol
        // getOpenOrders(symbol) gate below; fail it once so this cycle falls back to per-strategy
        // resolution, which is what this test exercises (dispatch stays non-blocking per strategy).
        f.alpaca.failNextOpenOrdersBatch();

        long firstStartedAt = System.nanoTime();
        int firstDue = f.service.pollDueStrategies();
        long firstElapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - firstStartedAt);

        assertEquals(2, firstDue);
        assertTrue(firstElapsedMillis < 500, "pollDueStrategies should return without waiting for blocked strategy completion");
        assertTrue(f.alpaca.awaitOpenOrdersBlock(blocked.symbol()), "Blocked strategy should reach the deterministic open-orders gate");

        Instant fastFirstPoll = f.awaitLastPolledAfter(
                fast.id(),
                fastBaseline,
                "Unblocked strategy should complete its first poll while another strategy is blocked"
        );

        Strategy fastDueAgain = f.strategies.findById(fast.id()).orElseThrow();
        fastDueAgain.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(fastDueAgain);

        long secondStartedAt = System.nanoTime();
        int secondDue = f.service.pollDueStrategies();
        long secondElapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - secondStartedAt);

        assertEquals(1, secondDue);
        assertTrue(secondElapsedMillis < 500, "Subsequent poll cycles should stay independent of the blocked strategy");

        Instant fastSecondPoll = f.awaitLastPolledAfter(
                fast.id(),
                fastFirstPoll,
                "Ready strategy should be polled again even while another strategy remains blocked"
        );
        assertTrue(fastSecondPoll.isAfter(fastFirstPoll));
        assertEquals(1, f.alpaca.openOrderCallsForSymbol(blocked.symbol()),
                "Blocked strategy must not be dispatched a second time while already in flight");

        f.alpaca.releaseBlockedOpenOrders(blocked.symbol());
        f.awaitLastPolledAfter(
                blocked.id(),
                blockedBaseline,
                "Blocked strategy should finish once its broker call is released"
        );
    }

    @Test
    void pollDueStrategiesUsesOneCombinedBatchInsteadOfPerStrategyCalls() throws Exception {
        Fixture f = new Fixture();
        Strategy a = f.activeStrategy("AAPL", false);
        Strategy b = f.activeStrategy("MSFT", false);
        Instant baselineA = Instant.now().minusSeconds(60);
        Instant baselineB = Instant.now().minusSeconds(60);
        a.setLastPolledAt(baselineA);
        b.setLastPolledAt(baselineB);
        f.strategies.save(a);
        f.strategies.save(b);
        f.alpaca.positionsBySymbol.put("AAPL",
                new AlpacaPositionData("AAPL", new BigDecimal("1"), new BigDecimal("8.00"), new BigDecimal("8.00"), "{}"));

        int due = f.service.pollDueStrategies();

        assertEquals(2, due);
        f.awaitLastPolledAfter(a.id(), baselineA, "Strategy A should complete its poll");
        f.awaitLastPolledAfter(b.id(), baselineB, "Strategy B should complete its poll");
        assertEquals(1, f.alpaca.positionsBatchCalls, "Positions should be fetched once for the whole cycle, not once per strategy");
        assertEquals(1, f.alpaca.openOrdersBatchCalls, "Open orders should be fetched once for the whole cycle, not once per strategy");
        assertEquals(0, f.alpaca.positionCalls, "Per-strategy getPosition must not run when the combined batch already succeeded");
    }

    @Test
    void pullsForwardNearbyStrategyIntoTheSameBatchCycle() throws Exception {
        Fixture f = new Fixture();
        Strategy due = f.activeStrategy("AAPL", false);
        due.setPollingIntervalSeconds(15);
        due.setLastPolledAt(Instant.now().minusSeconds(20));
        f.strategies.save(due);

        Strategy nearby = f.activeStrategy("MSFT", false);
        nearby.setPollingIntervalSeconds(15);
        Instant nearbyBaseline = Instant.now().minusSeconds(12); // natural due time ~3s from now, within the 5s catch-up window
        nearby.setLastPolledAt(nearbyBaseline);
        f.strategies.save(nearby);

        int dueCount = f.service.pollDueStrategies();

        assertEquals(2, dueCount, "The nearby same-bucket strategy should be pulled forward into this cycle");
        f.awaitLastPolledAfter(nearby.id(), nearbyBaseline, "Pulled-forward strategy should complete its poll this cycle, not a later one");
    }

    @Test
    void fallsBackToPerStrategyCallsWhenTheCombinedBatchFetchFails() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy("AAPL", false);
        Instant baseline = Instant.now().minusSeconds(60);
        strategy.setLastPolledAt(baseline);
        f.strategies.save(strategy);
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("8.00"), "{}"));
        f.alpaca.failNextOpenOrdersBatch();

        f.service.pollDueStrategies();

        f.awaitLastPolledAfter(strategy.id(), baseline, "Strategy should still complete its poll via per-strategy fallback");
        assertTrue(f.alpaca.positionCalls > 0, "Per-strategy getPosition should be used as fallback when the combined batch fetch fails");
    }

    @Test
    void openOrderChangeDetectionSkipsGetOrderForStillOpenOrdersAndCallsOnceWhenFilled() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy("AAPL", false);
        Instant baseline = Instant.now().minusSeconds(60);
        strategy.setLastPolledAt(baseline);
        f.strategies.save(strategy);
        f.alpaca.position = Optional.empty();
        StrategyOrder pendingBase = new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.BASE_BUY,
                "ord-open-test", "client-open-test", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(), Instant.now(), null, "{}"
        );
        f.addOrder(pendingBase);

        f.service.pollDueStrategies();
        f.awaitLastPolledAfter(strategy.id(), baseline, "First poll should complete");

        assertEquals(0, f.alpaca.orderCalls,
                "An order still present in the shared open-orders snapshot should not trigger an individual getOrder call");

        Instant secondBaseline = f.strategies.findById(strategy.id()).orElseThrow().lastPolledAt();
        f.alpaca.orderById.put("ord-open-test", new AlpacaOrderData(
                "ord-open-test", "client-open-test", "AAPL", "buy", "limit",
                new BigDecimal("8.00"), new BigDecimal("8.00"), new BigDecimal("10"), "filled", "{}"
        ));
        Strategy again = f.strategies.findById(strategy.id()).orElseThrow();
        again.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(again);

        f.service.pollDueStrategies();
        f.awaitLastPolledAfter(strategy.id(), secondBaseline, "Second poll should complete");

        assertEquals(1, f.alpaca.orderCalls,
                "An order that dropped out of the shared open-orders snapshot should get exactly one individual getOrder call");
    }

    @Test
    void maxAttemptsDefaultsToUnlimitedAndKeepsPollingThroughRepeatedBatchFailures() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy("AAPL", false);
        Instant baseline = Instant.now().minusSeconds(60);
        strategy.setLastPolledAt(baseline);
        f.strategies.save(strategy);
        f.alpaca.failNextOpenOrdersBatch();

        f.service.pollDueStrategies();

        f.awaitLastPolledAfter(strategy.id(), baseline,
                "Strategy should still be polled after a batch failure since max attempts defaults to unlimited/disabled");
        assertTrue(f.service.isValidationWarningPaused(),
                "The tracker should still surface the failure for the UI even though polling itself was unaffected");
    }

    @Test
    void aGenuinelyInFlightStrategyIsNotDispatchedTwice() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy("AAPL", false);
        strategy.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(strategy);
        f.service.markStrategyInFlightForTest(strategy.id(), false);

        assertEquals(0, f.service.pollDueStrategies(),
                "A poll that is legitimately still running must not be dispatched a second time");
    }

    @Test
    void aWedgedPollDoesNotBlockTheStrategyFromEverBeingDispatchedAgain() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy("AAPL", false);
        Instant baseline = Instant.now().minusSeconds(60);
        strategy.setLastPolledAt(baseline);
        f.strategies.save(strategy);
        // A worker that never returned leaves the in-flight marker behind. Without reclaiming it
        // this strategy would silently stop being polled for the rest of the session.
        f.service.markStrategyInFlightForTest(strategy.id(), true);

        assertEquals(1, f.service.pollDueStrategies(),
                "A stale in-flight lock must be reclaimed so the strategy keeps being polled");
        f.awaitLastPolledAfter(strategy.id(), baseline, "Reclaimed strategy should complete a real poll");
    }

    @Test
    void pollStrategyNowClearsWarningPausedState() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy("AAPL", false);
        Instant baseline = Instant.now().minusSeconds(60);
        strategy.setLastPolledAt(baseline);
        f.strategies.save(strategy);
        f.alpaca.failNextOpenOrdersBatch();
        f.service.pollDueStrategies();
        f.awaitLastPolledAfter(strategy.id(), baseline, "Initial poll should complete via fallback");
        assertTrue(f.service.isValidationWarningPaused());

        f.service.pollStrategyNow(strategy.id());

        assertFalse(f.service.isValidationWarningPaused(), "Manual refresh should clear the warning-paused state immediately");
    }

    @Test
    void explicitBatchPollDispatchesStrategiesInParallel() throws Exception {
        Fixture f = new Fixture();
        Strategy blocked = f.activeStrategy("AAPL", false);
        Strategy fast = f.activeStrategy("MSFT", false);
        Instant blockedBaseline = Instant.now().minusSeconds(60);
        Instant fastBaseline = Instant.now().minusSeconds(60);
        blocked.setLastPolledAt(blockedBaseline);
        fast.setLastPolledAt(fastBaseline);
        f.strategies.save(blocked);
        f.strategies.save(fast);
        f.alpaca.blockOpenOrdersForSymbol(blocked.symbol());

        long startedAt = System.nanoTime();
        int submitted = f.service.pollStrategiesAsync(List.of(blocked.id(), fast.id()));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

        assertEquals(2, submitted);
        assertTrue(elapsedMillis < 500, "Batch poll dispatch should not wait for blocked strategy completion");
        assertTrue(f.alpaca.awaitOpenOrdersBlock(blocked.symbol()), "Blocked strategy should reach the deterministic open-orders gate");
        f.awaitLastPolledAfter(
                fast.id(),
                fastBaseline,
                "Unblocked strategy should complete while another explicit batch poll is blocked"
        );

        f.alpaca.releaseBlockedOpenOrders(blocked.symbol());
        f.awaitLastPolledAfter(
                blocked.id(),
                blockedBaseline,
                "Blocked strategy should finish once its broker call is released"
        );
    }

    @Test
    void pollCycleSkipsFailedHistoryStrategies() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        f.strategies.save(strategy);
        f.alpaca.position = Optional.empty();
        f.alpaca.orderById.clear();

        f.service.pollDueStrategies();

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.FAILED, updated.status());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isEmpty());
    }

    @Test
    void pollCycleResubmitsExpiredFailedStrategyWhenEnabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setResubmitOnExpiryEnabled(true);
        f.strategies.save(strategy);
        f.alpaca.position = Optional.empty();
        f.alpaca.orderById.clear();

        f.service.pollDueStrategies();

        assertDoesNotThrow(() -> f.awaitTrue(() -> {
            Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
            return updated.status() == StrategyStatus.ACTIVE
                    && "new".equals(updated.latestOrderStatus())
                    && f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isPresent();
        }, "Expired failed strategy should be resubmitted asynchronously"));

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertEquals("new", updated.latestOrderStatus());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isPresent());
    }

    @Test
    void marketOpenTransitionResubmitsExpiredAutoExtensionWithoutWaitingForPollingInterval() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setResubmitOnExpiryEnabled(true);
        strategy.setPollingIntervalSeconds(60);
        strategy.setLastPolledAt(Instant.now());
        f.strategies.save(strategy);
        f.alpaca.position = Optional.empty();
        f.alpaca.orderById.clear();
        f.marketHoursService.open = true;

        int due = f.service.pollDueStrategies();

        assertEquals(0, due);
        assertDoesNotThrow(() -> f.awaitTrue(() -> {
            Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
            return updated.status() == StrategyStatus.ACTIVE
                    && "new".equals(updated.latestOrderStatus())
                    && f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isPresent();
        }, "Expired auto-extension strategy should restart immediately when the market opens"));
    }

    @Test
    void pollCycleCompletesListenerWhenExpiredAutoResubmitCannotRun() throws Exception {
        Fixture f = new Fixture();
        f.service.pollDueStrategies();
        Strategy strategy = f.activeStrategy(false);
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("ord-expired");
        strategy.setLastTriggeredRuleType("LOSS_BUY_RULE");
        strategy.setResubmitOnExpiryEnabled(true);
        f.strategies.save(strategy);
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                StrategyStage.BUY_LIMIT_1,
                "ord-expired",
                "client-expired",
                "AAPL",
                StrategyOrderSide.BUY,
                StrategyOrderType.LIMIT,
                new BigDecimal("6.00"),
                BigDecimal.ZERO,
                new BigDecimal("5"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(),
                Instant.now(),
                null,
                "{}"
        ));
        f.alpaca.position = Optional.empty();
        f.alpaca.orderById.clear();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);
        f.service.setPollListener(new StrategyPollingService.PollListener() {
            @Override public void onPollStarted(String strategyId) {
                if (strategy.id().equals(strategyId)) {
                    started.countDown();
                }
            }

            @Override public void onPollCompleted(String strategyId) {
                if (strategy.id().equals(strategyId)) {
                    completed.countDown();
                }
            }
        });

        int due = f.service.pollDueStrategies();

        assertEquals(1, due);
        assertTrue(started.await(3, TimeUnit.SECONDS));
        assertTrue(completed.await(3, TimeUnit.SECONDS));
        assertEquals(StrategyStatus.FAILED, f.strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void pollCycleResubmitsExpiredFailedBuyLimit1WhenPositionExists() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLatestAlpacaOrderId("ord-expired");
        strategy.setLastTriggeredRuleType("LOSS_BUY_RULE");
        strategy.setResubmitOnExpiryEnabled(true);
        f.strategies.save(strategy);
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                StrategyStage.BUY_LIMIT_1,
                "ord-expired",
                "client-expired",
                "AAPL",
                StrategyOrderSide.BUY,
                StrategyOrderType.LIMIT,
                new BigDecimal("6.00"),
                BigDecimal.ZERO,
                new BigDecimal("5"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(),
                Instant.now(),
                null,
                "{}"
        ));
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("8.00"), new BigDecimal("8.50"), "{}"));
        f.alpaca.orderById.clear();

        f.service.pollDueStrategies();

        assertDoesNotThrow(() -> f.awaitTrue(() -> {
            Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
            return updated.status() == StrategyStatus.ACTIVE
                    && f.orders.findByStrategyId(strategy.id()).stream()
                    .anyMatch(order -> order.stage() == StrategyStage.BUY_LIMIT_1 && order.isPending());
        }, "Expired buy limit 1 should be resubmitted while the base position remains open"));

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertTrue(f.orders.findByStrategyId(strategy.id()).stream()
                .anyMatch(order -> order.stage() == StrategyStage.BUY_LIMIT_1 && order.isPending()));
        assertEquals(StrategyOrderStatus.CANCELED, f.orders.findByClientOrderId("client-expired").orElseThrow().status());
    }

    @Test
    void pollCycleDoesNotResubmitExpiredFailedStrategyWhenDisabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        f.strategies.save(strategy);
        f.alpaca.position = Optional.empty();
        f.alpaca.orderById.clear();

        f.service.pollDueStrategies();

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.FAILED, updated.status());
        assertTrue(f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isEmpty());
    }

    @Test
    void profitableExitRestartsCycleWhenRepeatAfterProfitEnabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setRestartAfterExitEnabled(true);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.TARGET_SELL, 10, new BigDecimal("10.00")));
        f.alpaca.position = Optional.empty();

        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> baseOrders = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .toList();
        assertTrue(baseOrders.stream().anyMatch(StrategyOrder::isPending));
        assertEquals(StrategyStatus.ACTIVE, f.strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void pendingSellPollsAtConfiguredIntervalEvenWhenStreamRecentlyHandledAnotherEvent() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategy.setLastPolledAt(Instant.now().minusSeconds(61));
        strategy.setLatestOrderStatus("pending_new");
        strategy.setLatestAlpacaOrderId("ord-sell");
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 1, new BigDecimal("220.00")));
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), strategy.id(), StrategyStage.TARGET_SELL,
                "ord-sell", "client-sell", "NVDA",
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT,
                new BigDecimal("221.10"), BigDecimal.ZERO,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.PENDING,
                Instant.now().minusSeconds(90), Instant.now().minusSeconds(90), null, "{}"
        ));
        f.alpaca.orderById.put("ord-sell", new AlpacaOrderData(
                "ord-sell", "client-sell", "NVDA", "sell", "limit",
                new BigDecimal("221.10"), BigDecimal.ONE, new BigDecimal("221.10"), "filled", "{}"
        ));
        f.alpaca.position = Optional.empty();
        Strategy other = f.activeStrategy("AAPL", false);
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(), other.id(), StrategyStage.BASE_BUY,
                "ord-other", "client-other", "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT,
                new BigDecimal("8.00"), BigDecimal.ZERO,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.PENDING,
                Instant.now().minusSeconds(90), Instant.now().minusSeconds(90), null, "{}"
        ));
        f.service.onTradeUpdate(new AlpacaTradeUpdateEvent(
                "fill",
                new AlpacaOrderData("ord-other", "client-other", "AAPL", "buy", "limit",
                        new BigDecimal("8.00"), BigDecimal.ONE, new BigDecimal("8.00"), "filled", "{}")
        ));

        f.service.pollDueStrategies();

        // The poll saves the filled order first and moves the strategy to COMPLETED a moment later on
        // its own thread, so wait for both rather than reading the strategy as soon as the order shows.
        f.awaitTrue(() -> f.orders.findByAlpacaOrderId("ord-sell")
                        .map(order -> order.status() == StrategyOrderStatus.FILLED)
                        .orElse(false)
                        && f.strategies.findById(strategy.id())
                        .map(current -> current.currentState() == StrategyLifecycleState.COMPLETED)
                        .orElse(false),
                "Pending sell should reconcile from broker at configured polling interval");
        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyLifecycleState.COMPLETED, updated.currentState());
        assertEquals("filled", updated.latestOrderStatus());
        assertEquals(StrategyOrderStatus.FILLED, f.orders.findByAlpacaOrderId("ord-sell").orElseThrow().status());
    }

    @Test
    void profitableExitDoesNotRecreateStaleLossBuyBeforeRestart() {
        Fixture f = new Fixture();
        Strategy strategy = new Strategy(
                UUID.randomUUID().toString(), "s", "TSLA", StrategyMode.PAPER, StrategyStatus.ACTIVE,
                StrategyLifecycleState.BUY_LIMIT_1_PLACED,
                new BigDecimal("373.00"), 10,
                new BigDecimal("370.00"), 5,
                new BigDecimal("365.00"), 5,
                true, StopLossType.FIXED_PRICE, new BigDecimal("360.00"), BigDecimal.ZERO,
                false, BigDecimal.ZERO,
                true, new BigDecimal("380.00"), new BigDecimal("100.00"), true,
                false, ProfitHoldType.PERCENT_TRAILING, new BigDecimal("10.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                true, 20, new BigDecimal("7405.00"), 2, Instant.now(), Instant.now()
        );
        strategy.setMaxCapitalAllowed(new BigDecimal("10000.00"));
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("373.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.TARGET_SELL, 10, new BigDecimal("392.17")));
        f.alpaca.position = Optional.empty();
        f.alpaca.latestPrice = new BigDecimal("392.17");

        f.service.pollStrategy(strategy.id());

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        List<StrategyOrder> strategyOrders = f.orders.findByStrategyId(strategy.id());
        long submittedBuyLimit1Orders = strategyOrders.stream()
                .filter(order -> order.stage() == StrategyStage.BUY_LIMIT_1)
                .filter(StrategyOrder::isPending)
                .count();
        long submittedBaseOrders = strategyOrders.stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .filter(StrategyOrder::isPending)
                .count();

        assertEquals(0, submittedBuyLimit1Orders);
        assertEquals(1, submittedBaseOrders);
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertNotEquals(StrategyLifecycleState.FAILED, updated.currentState());
    }

    @Test
    void stopLossExitDoesNotRestartCycleWhenRepeatAfterProfitEnabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setRestartAfterExitEnabled(true);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.STOP_LOSS, 10, new BigDecimal("7.00")));
        f.alpaca.position = Optional.empty();

        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> baseOrders = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .toList();
        assertEquals(1, baseOrders.size());
        assertEquals(StrategyStatus.COMPLETED, f.strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void closePositionExitDoesNotRestartCycleWhenRepeatAfterProfitEnabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setRestartAfterExitEnabled(true);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.CLOSE_POSITION, 10, new BigDecimal("9.80")));
        f.alpaca.position = Optional.empty();

        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> baseOrders = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .toList();
        assertEquals(1, baseOrders.size());
        assertEquals(StrategyStatus.COMPLETED, f.strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void manualExitDoesNotRestartCycleWhenRepeatAfterExitDisabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setRestartAfterExitEnabled(false);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.MANUAL_EXIT, 10, new BigDecimal("9.80")));
        f.alpaca.position = Optional.empty();

        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> baseOrders = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .toList();
        assertEquals(1, baseOrders.size());
        assertEquals(StrategyStatus.COMPLETED, f.strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void pollingIntervalSkipsWhenStrategyIsNotYetDue() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setPollingIntervalSeconds(30);
        strategy.setLastPolledAt(Instant.now());
        f.strategies.save(strategy);

        int due = f.service.pollDueStrategies();
        StrategyPollingService.PollCycleSnapshot snapshot = f.service.lastPollCycleSnapshot();

        assertEquals(0, due);
        assertEquals(1, snapshot.eligible());
        assertEquals(0, snapshot.due());
        assertEquals(1, snapshot.skippedNotDue());
    }

    @Test
    void expiredAutoExtensionRetriesBeforeLongPollingIntervalAfterClosedMarketDetection() {
        Fixture f = new Fixture();
        f.service.pollDueStrategies();
        Strategy strategy = f.activeStrategy(false);
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setResubmitOnExpiryEnabled(true);
        strategy.setPollingIntervalSeconds(3600);
        strategy.setLastPolledAt(Instant.now().minusSeconds(61));
        f.strategies.save(strategy);
        f.alpaca.position = Optional.empty();
        f.alpaca.orderById.clear();

        int due = f.service.pollDueStrategies();

        assertEquals(1, due);
        assertDoesNotThrow(() -> f.awaitTrue(() -> {
            Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
            return updated.status() == StrategyStatus.ACTIVE
                    && "new".equals(updated.latestOrderStatus())
                    && f.orders.findLatestByStrategyStage(strategy.id(), StrategyStage.BASE_BUY).isPresent();
        }, "Expired auto-extension strategy should retry without waiting for the long polling interval"));
    }

    @Test
    void streamHealthyBackoffDefersPollingUntilExtendedInterval() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setPollingIntervalSeconds(2);
        strategy.setLastPolledAt(Instant.now().minusSeconds(3));
        f.strategies.save(strategy);

        Field streamField = StrategyPollingService.class.getDeclaredField("lastStreamingEventAt");
        streamField.setAccessible(true);
        streamField.set(f.service, Instant.now());

        int due = f.service.pollDueStrategies();
        StrategyPollingService.PollCycleSnapshot snapshot = f.service.lastPollCycleSnapshot();

        assertEquals(0, due);
        assertEquals(1, snapshot.eligible());
        assertEquals(0, snapshot.due());
        assertEquals(1, snapshot.skippedNotDue());
    }

    @Test
    void manualExitRestartsCycleWhenRepeatAfterExitEnabled() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setRestartAfterExitEnabled(true);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.MANUAL_EXIT, 10, new BigDecimal("9.80")));
        f.alpaca.position = Optional.empty();

        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> baseOrders = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .toList();
        assertEquals(2, baseOrders.size());
        assertEquals(StrategyStatus.ACTIVE, f.strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void profitableSellDoesNotRestartWhenPositionStillOpen() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setRestartAfterExitEnabled(true);
        f.strategies.save(strategy);
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.BASE_BUY, 10, new BigDecimal("8.00")));
        f.addOrder(f.filledOrder(strategy.id(), StrategyStage.TARGET_SELL, 9, new BigDecimal("10.00")));
        f.alpaca.position = Optional.of(new AlpacaPositionData("AAPL", new BigDecimal("1"), new BigDecimal("8.00"), new BigDecimal("10.00"), "{}"));
        f.alpaca.latestPrice = new BigDecimal("10.00");

        f.service.pollStrategy(strategy.id());

        List<StrategyOrder> baseOrders = f.orders.findByStrategyId(strategy.id()).stream()
                .filter(order -> order.stage() == StrategyStage.BASE_BUY)
                .toList();
        assertEquals(1, baseOrders.size());
        assertEquals(StrategyStatus.ACTIVE, f.strategies.findById(strategy.id()).orElseThrow().status());
    }

    @Test
    void marketCloseSuppressionDoesNotPersistentlyAutoPauseActiveStrategies() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.marketHoursService.open = false;

        f.service.pollDueStrategies();

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertEquals(PauseReason.NONE, updated.pauseReason());
        assertEquals(0, f.alpaca.positionCalls);
        assertEquals(0, f.alpaca.priceCalls);
        assertEquals(0, f.alpaca.openOrderCalls);
    }

    @Test
    void autoResumeWhenMarketOpens() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        f.marketHoursService.open = true;
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategy.setPauseReason(PauseReason.AUTO_MARKET_CLOSED);
        f.strategies.save(strategy);

        f.service.pollDueStrategies();

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.ACTIVE, updated.status());
        assertEquals(PauseReason.NONE, updated.pauseReason());

        StrategyPollingService.MarketClosedAutoRepairSummary summary = f.service.drainMarketClosedAutoRepairedStrategyIds();
        assertEquals(List.of(strategy.id()), summary.strategyIds());
        assertTrue(f.service.drainMarketClosedAutoRepairedStrategyIds().isEmpty());
    }

    @Test
    void manualPauseIsNotOverwrittenByAutoResume() {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategy.setPauseReason(PauseReason.USER_PAUSED);
        f.strategies.save(strategy);

        f.service.pollDueStrategies();

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.PAUSED, updated.status());
        assertEquals(PauseReason.USER_PAUSED, updated.pauseReason());
    }

    @Test
    void pollingDoesNotCallAlpacaRepeatedlyWhenAutoPaused() {
        Fixture f = new Fixture();
        f.activeStrategy(false);
        f.marketHoursService.open = false;

        f.service.pollDueStrategies();
        f.service.pollDueStrategies();

        assertEquals(0, f.alpaca.positionCalls);
        assertEquals(0, f.alpaca.priceCalls);
        assertEquals(0, f.alpaca.openOrderCalls);
    }

    @Test
    void marketClosedPollingRefreshesDueWaitingOrderStatusWithoutTradingCalls() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategy.setLatestOrderStatus("new");
        strategy.setLatestAlpacaOrderId("ord-expired");
        strategy.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(strategy);
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                StrategyStage.BASE_BUY,
                "ord-expired",
                "client-expired",
                "AAPL",
                StrategyOrderSide.BUY,
                StrategyOrderType.LIMIT,
                new BigDecimal("8.00"),
                BigDecimal.ZERO,
                new BigDecimal("10"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(),
                Instant.now(),
                null,
                "{}"
        ));
        f.alpaca.orderById.put("ord-expired", new AlpacaOrderData(
                "ord-expired",
                "client-expired",
                "AAPL",
                "buy",
                "limit",
                new BigDecimal("8.00"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                "expired",
                "{}"
        ));
        f.marketHoursService.open = false;

        int due = f.service.pollDueStrategies();

        assertEquals(0, due);
        f.awaitTrue(() -> f.alpaca.orderCalls == 1, "Market-closed order status refresh should be dispatched");
        assertEquals(1, f.alpaca.orderCalls);
        assertEquals(0, f.alpaca.positionCalls);
        assertEquals(0, f.alpaca.priceCalls);
        assertEquals(0, f.alpaca.openOrderCalls);
        f.awaitTrue(() -> f.strategies.findById(strategy.id()).orElseThrow().status() == StrategyStatus.FAILED,
                "Market-closed order status refresh should reconcile expired status");
        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(StrategyStatus.FAILED, updated.status());
        assertEquals(StrategyLifecycleState.FAILED, updated.currentState());
        assertEquals("expired", updated.latestOrderStatus());
    }

    @Test
    void marketClosedExpiryRefreshImmediatelyRepositionsWhenResubmitEnabled() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategy.setLatestOrderStatus("new");
        strategy.setLatestAlpacaOrderId("ord-expired");
        strategy.setLastPolledAt(Instant.now().minusSeconds(60));
        strategy.setResubmitOnExpiryEnabled(true);
        f.strategies.save(strategy);
        f.orders.save(new StrategyOrder(
                UUID.randomUUID().toString(),
                strategy.id(),
                StrategyStage.BASE_BUY,
                "ord-expired",
                "client-expired",
                "AAPL",
                StrategyOrderSide.BUY,
                StrategyOrderType.LIMIT,
                new BigDecimal("8.00"),
                BigDecimal.ZERO,
                new BigDecimal("10"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED,
                Instant.now(),
                Instant.now(),
                null,
                "{}"
        ));
        f.alpaca.orderById.put("ord-expired", new AlpacaOrderData(
                "ord-expired",
                "client-expired",
                "AAPL",
                "buy",
                "limit",
                new BigDecimal("8.00"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                "expired",
                "{}"
        ));
        f.marketHoursService.open = false;

        int due = f.service.pollDueStrategies();

        assertEquals(0, due);
        f.awaitTrue(() -> {
            Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
            return updated.status() == StrategyStatus.ACTIVE
                    && updated.currentState() == StrategyLifecycleState.BASE_BUY_PLACED
                    && "new".equals(updated.latestOrderStatus());
        }, "Expired base buy should be repositioned immediately after market-closed status refresh");
        // The expired order is canceled in the same async flow; await it rather than asserting
        // synchronously, otherwise the check can race ahead of the cancellation.
        f.awaitTrue(() -> f.orders.findByClientOrderId("client-expired")
                        .map(order -> order.status() == StrategyOrderStatus.CANCELED)
                        .orElse(false),
                "Expired base buy order should be canceled after repositioning");
    }

    @Test
    void overnightEligibleSymbolCanPollWhenGlobalSessionIsClosed() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(strategy);
        f.settingsService.save(new AppSettingsService.AppSettings(
                "test@example.com",
                true,
                true,
                true,
                BrokerType.ALPACA,
                ApplicationMode.PAPER,
                false
        ));
        f.marketHoursService.open = false;
        f.alpaca.overnightEligibleBySymbol.put(strategy.symbol().toUpperCase(Locale.ROOT), true);

        int due = f.service.pollDueStrategies();

        assertEquals(1, due);
    }

    @Test
    void staleManualMarketClosedOverrideIsClearedWhenOvernightSessionIsOpen() throws Exception {
        Fixture f = new Fixture();
        Strategy strategy = f.activeStrategy(false);
        strategy.setPauseReason(PauseReason.MANUAL_MARKET_CLOSED_OVERRIDE);
        strategy.setLastPolledAt(Instant.now().minusSeconds(60));
        f.strategies.save(strategy);
        f.settingsService.save(new AppSettingsService.AppSettings(
                "test@example.com",
                true,
                true,
                true,
                BrokerType.ALPACA,
                ApplicationMode.PAPER,
                false
        ));
        f.marketHoursService.open = false;
        f.alpaca.overnightEligibleBySymbol.put(strategy.symbol().toUpperCase(Locale.ROOT), true);

        f.service.pollDueStrategies();

        Strategy updated = f.strategies.findById(strategy.id()).orElseThrow();
        assertEquals(PauseReason.NONE, updated.pauseReason());

        StrategyPollingService.MarketClosedAutoRepairSummary summary = f.service.drainMarketClosedAutoRepairedStrategyIds();
        assertEquals(List.of(strategy.id()), summary.strategyIds());
    }

    private static final class Fixture {
        final InMemoryStrategyRepository strategies = new InMemoryStrategyRepository();
        final InMemoryOrderRepository orders = new InMemoryOrderRepository();
        final InMemoryEventRepository events = new InMemoryEventRepository();
        final FakeAlpacaClient alpaca = new FakeAlpacaClient();
        final MutableMarketHoursService marketHoursService = new MutableMarketHoursService();
        final AppSettingsService settingsService;
        final StrategyPollingService service;

        Fixture() {
            try {
                Path settingsPath = Files.createTempDirectory("neuralarc-test").resolve("settings.properties");
                settingsService = new AppSettingsService(settingsPath);
                settingsService.save(new AppSettingsService.AppSettings(
                        "test@example.com",
                        true,
                        true,
                        false,
                        BrokerType.ALPACA,
                        ApplicationMode.PAPER,
                        false
                ));
                // The session-high cache is process-wide, so one test's peak must not arm another's hold.
                SessionHighCache.shared().clear();
                service = new StrategyPollingService(strategies, orders, events, alpaca, settingsService, marketHoursService);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }

        Strategy activeStrategy(boolean profitHold) {
            return activeStrategy("AAPL", profitHold);
        }

        Strategy activeStrategy(String symbol, boolean profitHold) {
            Strategy strategy = new Strategy(
                    UUID.randomUUID().toString(), "s", symbol, StrategyMode.PAPER, StrategyStatus.ACTIVE,
                    StrategyLifecycleState.CREATED,
                    new BigDecimal("8.00"), 10,
                    new BigDecimal("6.00"), 5,
                    new BigDecimal("5.00"), 5,
                    true, StopLossType.FIXED_PRICE, new BigDecimal("7.00"), BigDecimal.ZERO,
                    false, BigDecimal.ZERO,
                    true, new BigDecimal("10.00"), new BigDecimal("100.00"), true,
                    profitHold, ProfitHoldType.PERCENT_TRAILING, new BigDecimal("10.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                    false, 25, new BigDecimal("300.00"), 2, Instant.now(), Instant.now()
            );
            strategies.save(strategy);
            return strategy;
        }

        Instant awaitLastPolledAfter(String strategyId, Instant baseline, String message) throws Exception {
            long deadline = System.currentTimeMillis() + 10_000L;
            while (System.currentTimeMillis() < deadline) {
                Instant current = strategies.findById(strategyId).orElseThrow().lastPolledAt();
                if (current != null && current.isAfter(baseline)) {
                    return current;
                }
                Thread.sleep(10L);
            }
            fail(message);
            return baseline;
        }

        void awaitTrue(BooleanSupplier condition, String message) throws Exception {
            long deadline = System.currentTimeMillis() + 10_000L;
            while (System.currentTimeMillis() < deadline) {
                if (condition.getAsBoolean()) {
                    return;
                }
                Thread.sleep(10L);
            }
            fail(message);
        }

        StrategyOrder filledOrder(String strategyId, StrategyStage stage, int qty, BigDecimal price) {
            return new StrategyOrder(
                    UUID.randomUUID().toString(), strategyId, stage,
                    "ord-" + stage.name(), "client-" + stage.name(), "AAPL",
                    stage == StrategyStage.TARGET_SELL
                            || stage == StrategyStage.PROFIT_EXIT
                            || stage == StrategyStage.STOP_LOSS
                            || stage == StrategyStage.MANUAL_EXIT
                            || stage == StrategyStage.CLOSE_POSITION
                            ? StrategyOrderSide.SELL
                            : StrategyOrderSide.BUY,
                    StrategyOrderType.LIMIT,
                    price,
                    BigDecimal.ZERO,
                    new BigDecimal(String.valueOf(qty)),
                    new BigDecimal(String.valueOf(qty)),
                    price,
                    StrategyOrderStatus.FILLED,
                    Instant.now(),
                    Instant.now(),
                    Instant.now(),
                    "{}"
            );
        }

        void addOrder(StrategyOrder order) {
            orders.save(order);
            alpaca.orderById.put(order.alpacaOrderId(), new AlpacaOrderData(
                    order.alpacaOrderId(), order.clientOrderId(), order.symbol(), order.side().name().toLowerCase(),
                    "limit", order.limitPrice(), order.filledAveragePrice(), order.filledQuantity(), order.status().name().toLowerCase(), "{}"
            ));
        }
    }

    private static final class FakeAlpacaClient implements AlpacaClient {
        BigDecimal latestPrice = new BigDecimal("8.00");
        Optional<AlpacaPositionData> position = Optional.empty();
        final Map<String, AlpacaPositionData> positionsBySymbol = new ConcurrentHashMap<>();
        final Map<String, AlpacaOrderData> orderById = new HashMap<>();
        /** Orders the broker still has live but its open-orders list does not show (a queued weekend order, say). */
        final Set<String> hiddenFromOpenList = new HashSet<>();
        final Map<String, Boolean> overnightEligibleBySymbol = new HashMap<>();
        int positionsBatchCalls;
        int openOrdersBatchCalls;
        int orderCounter;
        int positionCalls;
        int priceCalls;
        int openOrderCalls;
        int orderCalls;
        BigDecimal lastTrailPercent = BigDecimal.ZERO;
        BigDecimal lastTrailPrice = BigDecimal.ZERO;
        String nextLimitSellStatus = "new";
        /** Orders whose cancel arrives too late: the broker reports them filled instead. */
        final Set<String> fillOnCancel = new HashSet<>();
        /** Orders whose cancel the broker accepts but has not settled (pending_cancel). */
        final Set<String> leaveCancelPending = new HashSet<>();
        TimeInForce lastLimitSellTimeInForce;
        BigDecimal nextLimitSellFilledQuantity = Monetary.zero();
        BigDecimal nextLimitSellFilledAveragePrice = Monetary.zero();
        private volatile CountDownLatch openOrdersEnteredLatch;
        private volatile CountDownLatch openOrdersReleaseLatch;
        private volatile boolean failNextOpenOrdersBatch;
        private final Map<String, CountDownLatch> openOrdersEnteredBySymbol = new ConcurrentHashMap<>();
        private final Map<String, CountDownLatch> openOrdersReleaseBySymbol = new ConcurrentHashMap<>();
        private final Map<String, Integer> openOrderCallsBySymbol = new ConcurrentHashMap<>();

        @Override
        public AlpacaOrderData submitLimitBuyOrder(String symbol, int quantity, BigDecimal limitPrice, String clientOrderId) {
            return submit(symbol, "buy", quantity, limitPrice, clientOrderId);
        }

        @Override
        public AlpacaOrderData submitLimitSellOrder(String symbol, int quantity, BigDecimal limitPrice, String clientOrderId) {
            return submitSell(symbol, quantity, limitPrice, clientOrderId);
        }

        @Override
        public AlpacaOrderData submitLimitSellOrder(String symbol, int quantity, BigDecimal limitPrice, String clientOrderId,
                                                    TimeInForce timeInForce) {
            lastLimitSellTimeInForce = timeInForce;
            return submitSell(symbol, quantity, limitPrice, clientOrderId);
        }

        @Override
        public AlpacaOrderData submitMarketSellOrder(String symbol, int quantity, String clientOrderId) {
            orderCounter++;
            String orderId = "ord-" + orderCounter;
            AlpacaOrderData data = new AlpacaOrderData(orderId, clientOrderId, symbol, "sell", "market", Monetary.zero(), Monetary.zero(), Monetary.zero(), "new", "{}");
            orderById.put(orderId, data);
            return data;
        }

        @Override
        public AlpacaOrderData submitTrailingStopSellOrder(String symbol, int quantity, BigDecimal trailPercent, BigDecimal trailPrice, String clientOrderId) {
            orderCounter++;
            String orderId = "ord-" + orderCounter;
            lastTrailPercent = trailPercent == null ? BigDecimal.ZERO : trailPercent;
            lastTrailPrice = trailPrice == null ? BigDecimal.ZERO : trailPrice;
            BigDecimal effectiveLimit = trailPrice != null && trailPrice.compareTo(BigDecimal.ZERO) > 0
                    ? trailPrice
                    : Monetary.zero();
            AlpacaOrderData data = new AlpacaOrderData(orderId, clientOrderId, symbol, "sell", "trailing_stop", effectiveLimit, Monetary.zero(), Monetary.zero(), "new", "{}");
            orderById.put(orderId, data);
            return data;
        }

        Optional<BigDecimal> buyingPower = Optional.empty();
        List<com.neuralarc.model.MarketBar> dailyBarsForVolatility = List.of();

        @Override
        public List<com.neuralarc.model.MarketBar> getDailyBars(String symbol, java.time.LocalDate startDate, java.time.LocalDate endDate) {
            return dailyBarsForVolatility;
        }

        String nextBuyRejection;
        int buySubmissions;

        @Override
        public Optional<BigDecimal> getBuyingPower() {
            return buyingPower;
        }

        private AlpacaOrderData submit(String symbol, String side, int quantity, BigDecimal limitPrice, String clientOrderId) {
            if ("buy".equals(side)) {
                buySubmissions++;
                if (nextBuyRejection != null) {
                    return new AlpacaOrderData("", clientOrderId, symbol, side, "limit", limitPrice,
                            Monetary.zero(), Monetary.zero(), "api_error", nextBuyRejection, null);
                }
            }
            orderCounter++;
            String orderId = "ord-" + orderCounter;
            AlpacaOrderData data = new AlpacaOrderData(orderId, clientOrderId, symbol, side, "limit", limitPrice, Monetary.zero(), Monetary.zero(), "new", "{}");
            orderById.put(orderId, data);
            return data;
        }

        private AlpacaOrderData submitSell(String symbol, int quantity, BigDecimal limitPrice, String clientOrderId) {
            orderCounter++;
            String orderId = "ord-" + orderCounter;
            AlpacaOrderData data = new AlpacaOrderData(
                    orderId,
                    clientOrderId,
                    symbol,
                    "sell",
                    "limit",
                    limitPrice,
                    nextLimitSellFilledAveragePrice,
                    nextLimitSellFilledQuantity,
                    nextLimitSellStatus,
                    "{}"
            );
            orderById.put(orderId, data);
            nextLimitSellStatus = "new";
            nextLimitSellFilledQuantity = Monetary.zero();
            nextLimitSellFilledAveragePrice = Monetary.zero();
            return data;
        }

        @Override
        public Optional<AlpacaOrderData> getOrder(String orderId) {
            orderCalls++;
            return Optional.ofNullable(orderById.get(orderId));
        }

        @Override
        public List<AlpacaOrderData> getOpenOrders(String symbol) {
            openOrderCalls++;
            String normalizedSymbol = normalize(symbol);
            openOrderCallsBySymbol.merge(normalizedSymbol, 1, Integer::sum);
            awaitOpenOrdersGateIfConfigured();
            awaitOpenOrdersGateIfConfigured(normalizedSymbol);
            return orderById.values().stream()
                    .filter(o -> o.symbol().equalsIgnoreCase(symbol))
                    .filter(this::isOpenOrder)
                    .filter(o -> !hiddenFromOpenList.contains(o.orderId()))
                    .toList();
        }

        @Override
        public List<AlpacaOrderData> getOpenOrders() {
            if (failNextOpenOrdersBatch) {
                failNextOpenOrdersBatch = false;
                throw new RuntimeException("simulated combined snapshot batch failure");
            }
            openOrderCalls++;
            openOrdersBatchCalls++;
            awaitOpenOrdersGateIfConfigured();
            return orderById.values().stream().filter(this::isOpenOrder)
                    .filter(o -> !hiddenFromOpenList.contains(o.orderId())).toList();
        }

        /** Forces the next shared batch snapshot fetch to fail, so per-strategy resolution falls back
         *  to the individual getPosition/getOpenOrders(symbol) calls exercised by the blocking gates above. */
        void failNextOpenOrdersBatch() {
            failNextOpenOrdersBatch = true;
        }

        @Override
        public boolean cancelOrder(String orderId) {
            AlpacaOrderData existing = orderById.get(orderId);
            if (existing != null && fillOnCancel.contains(orderId)) {
                orderById.put(orderId, withStatus(existing, "filled", new BigDecimal("10"), existing.limitPrice()));
                return false;
            }
            if (existing != null && leaveCancelPending.contains(orderId)) {
                orderById.put(orderId, withStatus(existing, "pending_cancel", Monetary.zero(), Monetary.zero()));
                return true;
            }
            return orderById.remove(orderId) != null;
        }

        private AlpacaOrderData withStatus(AlpacaOrderData order, String status, BigDecimal filledQuantity, BigDecimal filledPrice) {
            return new AlpacaOrderData(order.orderId(), order.clientOrderId(), order.symbol(), order.side(), order.type(),
                    order.limitPrice(), filledPrice, filledQuantity, status, "{}");
        }

        @Override
        public Optional<AlpacaPositionData> getPosition(String symbol) {
            positionCalls++;
            AlpacaPositionData bySymbol = positionsBySymbol.get(normalize(symbol));
            return bySymbol != null ? Optional.of(bySymbol) : position;
        }

        @Override
        public List<AlpacaPositionData> getPositions() {
            positionsBatchCalls++;
            if (!positionsBySymbol.isEmpty()) {
                return new ArrayList<>(positionsBySymbol.values());
            }
            return position.map(List::of).orElseGet(List::of);
        }

        @Override
        public BigDecimal getLatestPrice(String symbol) {
            priceCalls++;
            return latestPrice;
        }

        @Override
        public boolean supportsOvernightSession(String symbol) {
            if (symbol == null) {
                return false;
            }
            return overnightEligibleBySymbol.getOrDefault(symbol.trim().toUpperCase(Locale.ROOT), false);
        }

        private boolean isOpenOrder(AlpacaOrderData order) {
            StrategyOrderStatus status = StrategyService.mapOrderStatus(order.status());
            return status == StrategyOrderStatus.SUBMITTED
                    || status == StrategyOrderStatus.PENDING
                    || status == StrategyOrderStatus.PARTIALLY_FILLED;
        }

        void blockNextOpenOrdersCall() {
            openOrdersEnteredLatch = new CountDownLatch(1);
            openOrdersReleaseLatch = new CountDownLatch(1);
        }

        void blockOpenOrdersForSymbol(String symbol) {
            String normalizedSymbol = normalize(symbol);
            openOrdersEnteredBySymbol.put(normalizedSymbol, new CountDownLatch(1));
            openOrdersReleaseBySymbol.put(normalizedSymbol, new CountDownLatch(1));
        }

        boolean awaitOpenOrdersBlock() throws InterruptedException {
            CountDownLatch entered = openOrdersEnteredLatch;
            return entered != null && entered.await(2, TimeUnit.SECONDS);
        }

        boolean awaitOpenOrdersBlock(String symbol) throws InterruptedException {
            CountDownLatch entered = openOrdersEnteredBySymbol.get(normalize(symbol));
            return entered != null && entered.await(2, TimeUnit.SECONDS);
        }

        void releaseBlockedOpenOrders() {
            CountDownLatch release = openOrdersReleaseLatch;
            if (release != null) {
                release.countDown();
            }
        }

        void releaseBlockedOpenOrders(String symbol) {
            CountDownLatch release = openOrdersReleaseBySymbol.get(normalize(symbol));
            if (release != null) {
                release.countDown();
            }
        }

        int openOrderCallsForSymbol(String symbol) {
            return openOrderCallsBySymbol.getOrDefault(normalize(symbol), 0);
        }

        private void awaitOpenOrdersGateIfConfigured() {
            CountDownLatch entered = openOrdersEnteredLatch;
            CountDownLatch release = openOrdersReleaseLatch;
            if (entered == null || release == null) {
                return;
            }
            entered.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                openOrdersEnteredLatch = null;
                openOrdersReleaseLatch = null;
            }
        }

        private void awaitOpenOrdersGateIfConfigured(String normalizedSymbol) {
            CountDownLatch entered = openOrdersEnteredBySymbol.get(normalizedSymbol);
            CountDownLatch release = openOrdersReleaseBySymbol.get(normalizedSymbol);
            if (entered == null || release == null) {
                return;
            }
            entered.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                openOrdersEnteredBySymbol.remove(normalizedSymbol);
                openOrdersReleaseBySymbol.remove(normalizedSymbol);
            }
        }

        private String normalize(String symbol) {
            return symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        }
    }

    private static final class MutableMarketHoursService extends MarketHoursService {
        private boolean open = true;

        @Override
        public boolean isTradingSessionOpen(boolean extendedHoursEnabled) {
            return open;
        }

        @Override
        public boolean isTradingSessionOpen(Instant instant, boolean extendedHoursEnabled) {
            return open;
        }

        @Override
        public boolean isTradingSessionOpen(Instant instant, boolean extendedHoursEnabled, boolean overnightHoursEnabled) {
            return open || (extendedHoursEnabled && overnightHoursEnabled);
        }

        @Override
        public Instant nextMarketOpen(boolean extendedHoursEnabled) {
            return ZonedDateTime.of(2026, 4, 30, 9, 30, 0, 0, ZoneId.of("America/New_York")).toInstant();
        }

        @Override
        public Instant nextMarketOpen(Instant instant, boolean extendedHoursEnabled) {
            return nextMarketOpen(extendedHoursEnabled);
        }
    }

    private static final class InMemoryStrategyRepository implements StrategyRepository {
        private final Map<String, Strategy> store = new HashMap<>();
        @Override public synchronized void save(Strategy strategy) { store.put(strategy.id(), strategy); }
        @Override public synchronized Optional<Strategy> findById(String id) { return Optional.ofNullable(store.get(id)); }
        @Override public synchronized List<Strategy> findAll() { return new ArrayList<>(store.values()); }
        @Override public synchronized List<Strategy> findActive() { return findAll().stream().filter(s -> s.status() == StrategyStatus.ACTIVE).toList(); }
        @Override public synchronized void deleteById(String id) { store.remove(id); }
    }

    private static final class InMemoryOrderRepository implements StrategyOrderRepository {
        private final List<StrategyOrder> orders = new ArrayList<>();
        @Override public synchronized void save(StrategyOrder order) {
            orders.removeIf(o -> o.id().equals(order.id()));
            orders.add(order);
        }
        @Override public synchronized List<StrategyOrder> findByStrategyId(String strategyId) { return orders.stream().filter(o -> o.strategyId().equals(strategyId)).toList(); }
        @Override public synchronized Optional<StrategyOrder> findLatestByStrategyStage(String strategyId, StrategyStage stage) {
            return findByStrategyId(strategyId).stream().filter(o -> o.stage() == stage)
                    .max(Comparator.comparing(StrategyOrder::submittedAt));
        }
        @Override public synchronized Optional<StrategyOrder> findByAlpacaOrderId(String alpacaOrderId) {
            return orders.stream()
                    .filter(order -> alpacaOrderId != null && alpacaOrderId.equals(order.alpacaOrderId()))
                    .max(Comparator.comparing(StrategyOrder::submittedAt));
        }
        @Override public synchronized Optional<StrategyOrder> findByClientOrderId(String clientOrderId) {
            return orders.stream()
                    .filter(order -> clientOrderId != null && clientOrderId.equals(order.clientOrderId()))
                    .max(Comparator.comparing(StrategyOrder::submittedAt));
        }
        @Override public synchronized void deleteByStrategyId(String strategyId) { orders.removeIf(order -> order.strategyId().equals(strategyId)); }
    }

    private static final class InMemoryEventRepository implements StrategyExecutionEventRepository {
        private final List<StrategyExecutionEvent> events = new ArrayList<>();
        @Override public synchronized void save(StrategyExecutionEvent event) { events.add(event); }
        @Override public synchronized List<StrategyExecutionEvent> findByStrategyId(String strategyId) { return events.stream().filter(e -> e.strategyId().equals(strategyId)).toList(); }
        @Override public synchronized void deleteByStrategyId(String strategyId) { events.removeIf(event -> event.strategyId().equals(strategyId)); }
    }

    private static final class RecordingTradeEmailNotificationService extends TradeEmailNotificationService {
        private final List<String> sellExecuted = new ArrayList<>();
        private final List<String> fundsWaitAlerts = new ArrayList<>();

        @Override
        public void notifyBuyWaitingForFunds(Strategy strategy, String description, long waitedMinutes) {
            fundsWaitAlerts.add(strategy.symbol() + ":" + waitedMinutes);
        }

        private RecordingTradeEmailNotificationService(AppSettingsService settingsService) {
            super(settingsService, (recipientEmail, subject, textBody, htmlBody) -> {}, Runnable::run, "ops@example.com");
        }

        @Override
        public void notifySellExecuted(Strategy strategy, StrategyOrder order) {
            sellExecuted.add(strategy.symbol() + ":" + order.stage() + ":" + order.status());
        }
    }
}
