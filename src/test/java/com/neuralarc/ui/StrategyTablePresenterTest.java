package com.neuralarc.ui;

import com.neuralarc.model.PauseReason;
import com.neuralarc.model.Position;
import com.neuralarc.model.ProfitControlMode;
import com.neuralarc.model.ProfitHoldType;
import com.neuralarc.model.StopLossType;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.StrategyStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StrategyTablePresenterTest {
    @Test
    void gridAgeCountsTheDaysSinceTheRowWasAdded() {
        java.time.LocalDate today = java.time.LocalDate.of(2026, 9, 16);
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();

        assertEquals("today", StrategyTablePresenter.gridAge(today.atTime(9, 30).atZone(zone).toInstant(), today));
        assertEquals("1d", StrategyTablePresenter.gridAge(today.minusDays(1).atTime(9, 30).atZone(zone).toInstant(), today));
        assertEquals("12d", StrategyTablePresenter.gridAge(today.minusDays(12).atStartOfDay(zone).toInstant(), today));
        assertEquals("today", StrategyTablePresenter.gridAge(today.plusDays(1).atStartOfDay(zone).toInstant(), today),
                "a clock change never reads as a negative age");
        assertEquals("", StrategyTablePresenter.gridAge(null, today));
    }

    private final StrategyTablePresenter presenter = new StrategyTablePresenter();

    @Test
    void manuallyCanceledPauseShowsManualRestartStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setCurrentState(StrategyLifecycleState.PAUSED);
        strategy.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals("Cancelled by user. Waiting for manual restart.", label);
    }

    @Test
    void activeFilledBaseBuyShowsConfiguredLossBuyRule() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals("Loss buy limit 1 active @ $95.00 - monitoring loss buy", label);
    }

    @Test
    void activeFilledBaseBuyWithoutLossPreventionShowsSellTriggerRule() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLossBuyLevelsEnabled(false);
        strategy.setAutomatedStopLossEnabled(false);

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals("Sell trigger active @ $120.00 - monitoring for sell trigger", label);
    }

    @Test
    void activeFilledBaseBuyWithAutomaticStopSellShowsAutomaticStopSellRule() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLossBuyLevelsEnabled(false);
        strategy.setAutomatedStopLossEnabled(false);
        strategy.setProfitControlMode(ProfitControlMode.AUTOMATIC_STOP_SELL);
        strategy.setAutomaticStopSellThreshold(new BigDecimal("10.00"));

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals("Automatic stop sell active after $10.00 profit - monitoring profit threshold", label);
    }

    @Test
    void aRowHoldingNothingDoesNotShowAnAverageEntryItNoLongerHas() {
        // The HVIIU case: shares 0, yet Avg Entry showed the old base-buy fill, so a sold-out row
        // read as a position held at that price.
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        StrategyTablePresenter.DayPrices prices = new StrategyTablePresenter.DayPrices(
                new BigDecimal("12.40"), new BigDecimal("12.00"), new BigDecimal("11.80"), new BigDecimal("12.60"));

        Object avgEntry = presenter.valueAt(strategy, new Position("HVIIU"), null, null, 3, "", prices);

        assertEquals("-", avgEntry);
        assertEquals(0, presenter.valueAt(strategy, new Position("HVIIU"), null, null, 2, "", prices));
    }

    @Test
    void aWorkingEntryStillShowsThePriceItFilledAt() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PARTIALLY_FILLED);
        StrategyTablePresenter.DayPrices prices = new StrategyTablePresenter.DayPrices(
                new BigDecimal("12.40"), new BigDecimal("12.00"), new BigDecimal("11.80"), new BigDecimal("12.60"));

        assertEquals("12.40", presenter.valueAt(strategy, new Position("HVIIU"), null, null, 3, "", prices),
                "an entry on its way in is exactly when the executed price is worth standing in");
    }

    @Test
    void aFailedRowStillHoldingSharesDoesNotClaimThePositionIsClosed() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        Position held = new Position("NVDA");
        held.applyBuy(10, new java.math.BigDecimal("200.00"));

        assertEquals("Position Held (Recovering)", presenter.displayStatusLabel(strategy, held, false, false, false));
        assertEquals("Position Closed", presenter.displayStatusLabel(strategy, new Position("NVDA"), false, false, false),
                "with nothing held the closed label is still right");
    }

    @Test
    void anEntryWaitingForFundsSaysSo() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.VALIDATED);
        strategy.setLatestOrderStatus(com.neuralarc.model.FundsWaitStatus.LATEST_ORDER_STATUS);

        String label = presenter.displayStatusLabel(strategy, new Position("AAPL"), false, false, false);

        assertEquals("Waiting for funds - the buy is placed automatically once buying power allows", label);
    }

    @Test
    void aHeldPositionKeepsItsStatusAndAddsTheWaitingBuy() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        Position held = new Position("AAPL");
        held.applyBuy(10, new java.math.BigDecimal("8.00"));
        String before = presenter.displayStatusLabel(strategy, held, false, false, false);
        strategy.setLatestOrderStatus(com.neuralarc.model.FundsWaitStatus.LATEST_ORDER_STATUS);

        String after = presenter.displayStatusLabel(strategy, held, false, false, false);

        assertEquals(before + " | Buy waiting for funds", after, "exit monitoring is still described");
    }

    @Test
    void theFundsWaitLabelOnlyAppliesToAnActiveStrategy() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.PAUSED);
        strategy.setLatestOrderStatus(com.neuralarc.model.FundsWaitStatus.LATEST_ORDER_STATUS);

        String label = presenter.displayStatusLabel(strategy, new Position("AAPL"), false, false, false);

        assertTrue(!label.contains("Waiting for funds"), label);
    }

    @Test
    void aRowRecordedAsFilledWhileTheBrokerShowsNoSharesDoesNotClaimToBeMonitoringAPosition() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLossBuyLevelsEnabled(false);
        strategy.setAutomatedStopLossEnabled(false);
        strategy.setTargetSellEnabled(false);
        strategy.setProfitControlMode(com.neuralarc.model.ProfitControlMode.NONE);

        String label = presenter.displayStatusLabel(strategy, new Position("MOVE"), false, false, false);

        assertEquals("No shares held at the broker (recorded as Base Buy Filled)", label);
    }

    @Test
    void theSameRowWithoutAPositionToCheckKeepsItsUsualLabel() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLossBuyLevelsEnabled(false);
        strategy.setAutomatedStopLossEnabled(false);
        strategy.setTargetSellEnabled(false);
        strategy.setProfitControlMode(com.neuralarc.model.ProfitControlMode.NONE);

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertTrue(label.contains("Monitoring next configured rule"), label);
    }

    @Test
    void anExitRuleWatchingNothingSaysSo() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLossBuyLevelsEnabled(false);
        strategy.setAutomatedStopLossEnabled(false);

        String empty = presenter.displayStatusLabel(strategy, new Position("HVIIU"), false, false, false);

        assertEquals("Sell trigger active @ $120.00 (no shares held) - monitoring for sell trigger", empty,
                "a sell trigger with nothing to sell must not read like a live position");
    }

    @Test
    void anExitRuleWatchingSharesIsLeftAlone() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLossBuyLevelsEnabled(false);
        strategy.setAutomatedStopLossEnabled(false);
        Position held = new Position("HVIIU");
        held.applyBuy(10, new BigDecimal("11.90"));

        String label = presenter.displayStatusLabel(strategy, held, false, false, false);

        assertTrue(label.startsWith("Sell trigger active"));
        assertFalse(label.contains("no shares held"));
    }

    @Test
    void anEntryOnItsWayInIsNotCalledEmpty() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BUY_LIMIT_1_PLACED);
        strategy.setLossBuyLevelsEnabled(false);
        strategy.setAutomatedStopLossEnabled(false);

        String label = presenter.displayStatusLabel(strategy, new Position("HVIIU"), false, false, false);

        assertFalse(label.contains("no shares held"), "a working entry is on its way into a position");
    }

    @Test
    void manualLimitBuyPendingStatusIsVisibleInGridStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLastTriggeredRuleType("MANUAL_BUY");
        strategy.setLastEvent("Manual limit buy order submitted");
        strategy.setLatestOrderStatus("pending_new");

        String label = presenter.displayStatusLabel(strategy, false, true, false);

        assertEquals("Manual Limit Buy Pending Fill (Pending New)", label);
    }

    @Test
    void manualLimitBuyPendingStatusShowsPriceAndQuantityWhenAvailable() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLastTriggeredRuleType("MANUAL_BUY");
        strategy.setLastEvent("Manual limit buy order submitted");
        strategy.setLatestOrderStatus("pending_new");

        String label = presenter.displayStatusLabel(
                strategy,
                new Position("AAPL"),
                false,
                true,
                false,
                false,
                BigDecimal.ZERO,
                new StrategyTablePresenter.PendingOrderSummary(new BigDecimal("98.75"), new BigDecimal("3"))
        );

        assertEquals("Manual Limit Buy Pending Fill - @ $98.75/3 (Pending New)", label);
    }

    @Test
    void anUnfilledHarvestSellReadsAsPendingLossHarvestFill() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategy.setLatestOrderStatus("new");
        Position position = new Position("CURI");
        position.applyBuy(2, new BigDecimal("40.00"));

        String label = presenter.displayStatusLabel(strategy, position, false, false, false, false, BigDecimal.ZERO,
                BigDecimal.ZERO, null, new StrategyTablePresenter.PendingOrderSummary(
                        new BigDecimal("2.55"), new BigDecimal("2"), false, false, true));

        assertTrue(label.contains("Pending Loss Harvest Fill - @ $2.55/2"), label);
    }

    @Test
    void heldPositionIsShownAlongsidePendingLimitBuy() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLastEvent("Manual limit buy order submitted");
        strategy.setLatestOrderStatus("accepted");
        // Note: lastTriggeredRuleType intentionally NOT MANUAL_BUY — the pending order summary alone
        // must drive the pending-buy presentation (robust across restart/sync).
        strategy.setLastTriggeredRuleType("BASE_BUY");
        Position position = new Position("META");
        position.applyBuy(1, new BigDecimal("100.00"));

        String label = presenter.displayStatusLabel(
                strategy,
                position,
                false,
                true,
                false,
                false,
                BigDecimal.ZERO,
                new StrategyTablePresenter.PendingOrderSummary(new BigDecimal("98.75"), new BigDecimal("2"))
        );

        assertEquals("Position: 1 filled — Manual Limit Buy Pending Fill - @ $98.75/2 (Accepted)", label);
    }

    @Test
    void manualMarketBuyPendingStatusIsVisibleInGridStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLastTriggeredRuleType("MANUAL_BUY");
        strategy.setLastEvent("Manual market buy order submitted");
        strategy.setLatestOrderStatus("new");

        String label = presenter.displayStatusLabel(strategy, false, true, false);

        assertEquals("Manual Market Buy Pending Fill (New)", label);
    }

    @Test
    void manualMarketBuyPendingStatusShowsQuantityWhenAvailable() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setLastTriggeredRuleType("MANUAL_BUY");
        strategy.setLastEvent("Manual market buy order submitted");
        strategy.setLatestOrderStatus("new");

        String label = presenter.displayStatusLabel(
                strategy,
                new Position("AAPL"),
                false,
                true,
                false,
                false,
                BigDecimal.ZERO,
                new StrategyTablePresenter.PendingOrderSummary(BigDecimal.ZERO, new BigDecimal("4"))
        );

        assertEquals("Manual Market Buy Pending Fill - Qty 4 (New)", label);
    }

    @Test
    void profitablePositionPrioritizesSellTriggerActiveRule() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.STOP_LOSS_ACTIVE);

        Position position = new Position("AAPL");
        position.applyBuy(10, new BigDecimal("100.00"));
        position.setLastPrice(new BigDecimal("120.00"));

        String label = presenter.displayStatusLabel(strategy, position, false, false, false);

        assertEquals("Sell trigger active @ $120.00 - monitoring for sell trigger", label);
    }

    @Test
    void losingPositionShowsStopLossActiveRuleWhenEnabled() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.STOP_LOSS_ACTIVE);

        Position position = new Position("AAPL");
        position.applyBuy(10, new BigDecimal("100.00"));
        position.setLastPrice(new BigDecimal("92.50"));

        String label = presenter.displayStatusLabel(strategy, position, false, false, false);

        assertEquals("Stop loss active @ $85.00 - monitoring downside protection", label);
    }

    @Test
    void profitHoldStatusShowsTrailingConfiguration() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.PROFIT_HOLD_ACTIVE);
        strategy.setProfitControlMode(ProfitControlMode.PROFIT_HOLD);
        strategy.setProfitHoldEnabled(true);
        strategy.setProfitHoldType(ProfitHoldType.PERCENT_TRAILING);
        strategy.setProfitHoldPercent(new BigDecimal("5.00"));

        Position position = new Position("AAPL");
        position.applyBuy(10, new BigDecimal("100.00"));
        position.setLastPrice(new BigDecimal("125.00"));

        String label = presenter.displayStatusLabel(strategy, position, false, false, false);

        assertEquals("Profit Hold by 5.00% ARMED - exit price set on the next price check | Current $125.00", label);
    }

    @Test
    void profitablePositionWithProfitHoldModeShowsProfitHoldInsteadOfSellTrigger() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setProfitControlMode(ProfitControlMode.PROFIT_HOLD);
        strategy.setProfitHoldEnabled(true);
        strategy.setProfitHoldType(ProfitHoldType.PERCENT_TRAILING);
        strategy.setProfitHoldPercent(new BigDecimal("3.50"));
        strategy.setTargetSellEnabled(true);
        strategy.setTargetSellPrice(new BigDecimal("120.00"));

        Position position = new Position("AAPL");
        position.applyBuy(10, new BigDecimal("100.00"));
        position.setLastPrice(new BigDecimal("125.00"));

        String label = presenter.displayStatusLabel(strategy, position, false, false, false);

        assertEquals("Profit Hold by 3.50% - waiting for the threshold, arms on the first print at or above it | Current $125.00", label);
    }

    @Test
    void losingPositionWithProfitHoldModeShowsArmedLossBuyLevel() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_FILLED);
        strategy.setProfitControlMode(ProfitControlMode.PROFIT_HOLD);
        strategy.setProfitHoldEnabled(true);
        strategy.setProfitHoldType(ProfitHoldType.PERCENT_TRAILING);
        strategy.setProfitHoldPercent(new BigDecimal("3.50"));

        Position position = new Position("AAPL");
        position.applyBuy(10, new BigDecimal("100.00"));
        position.setLastPrice(new BigDecimal("99.00"));

        String label = presenter.displayStatusLabel(strategy, position, false, false, false);

        assertEquals("Loss buy limit 1 active @ $95.00 - monitoring loss buy | Current $99.00", label);
    }

    @Test
    void losingPositionAfterLevelOneFillsShowsLossBuyLevelTwo() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BUY_LIMIT_1_FILLED);
        strategy.setProfitControlMode(ProfitControlMode.PROFIT_HOLD);
        strategy.setProfitHoldEnabled(true);
        strategy.setBuyLimit2Quantity(2);
        strategy.setBuyLimit2Price(new BigDecimal("90.00"));

        Position position = new Position("AAPL");
        position.applyBuy(10, new BigDecimal("100.00"));
        position.setLastPrice(new BigDecimal("98.00"));

        String label = presenter.displayStatusLabel(strategy, position, false, false, false);

        assertEquals("Loss buy limit 2 active @ $90.00 - monitoring loss buy | Current $98.00", label);
    }

    @Test
    void brokerUnavailableStatusShowsRetryingMessage() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategy.setLatestOrderStatus("failed_transport");

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals("Limit Sell Placed (Retrying: Unable to reach broker)", label);
    }

    @Test
    void brokerUnavailableStatusIsIgnoredWhenBrokerIsCurrentlyReachable() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategy.setLatestOrderStatus("failed_transport");

        String label = presenter.displayStatusLabel(strategy, new Position("AAPL"), false, true, false, false);

        assertEquals("Limit Sell Placed", label);
    }

    @Test
    void failedExpiredShowsExpiredStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals(
                "Expired for @$100.00 - no auto extension set; manual reposition required"
                        + " | Rules: Base Buy 10 @ $100.00; Buy Limit 1 5 @ $95.00; Buy Limit 2 5 @ $90.00;"
                        + " Stop Loss @ $85.00; Target Sell @ $120.00",
                label
        );
    }

    @Test
    void failedExpiredShowsExpiredStatusWithWaitingBuyRule() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("expired");
        strategy.setLastTriggeredRuleType("BUY_RULE");
        strategy.setResubmitOnExpiryEnabled(true);

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals(
                "Expired (Limit Base Buy Placed - waiting to fill) - auto extension enabled; "
                        + "after polling or closed-market refresh detects expiry, a guarded base limit buy can be reposted. "
                        + "Example: base $100.00 is kept when quote/previous close/yesterday low are above it; "
                        + "weak indicators reduce it by 2.00% and it is never increased automatically"
                        + " | Rules: Base Buy 10 @ $100.00; Buy Limit 1 5 @ $95.00; Buy Limit 2 5 @ $90.00;"
                        + " Stop Loss @ $85.00; Target Sell @ $120.00",
                label
        );
    }

    @Test
    void failedExpiredShowsExpiredStatusWithWaitingLifecycleWhenStillPresent() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.BUY_LIMIT_1_PLACED);
        strategy.setLatestOrderStatus("expired");

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals(
                "Expired (Limit Buy 1 Placed - waiting to fill) - no auto extension set; manual reposition required"
                        + " | Rules: Base Buy 10 @ $100.00; Buy Limit 1 5 @ $95.00; Buy Limit 2 5 @ $90.00;"
                        + " Stop Loss @ $85.00; Target Sell @ $120.00",
                label
        );
    }

    @Test
    void failedInvalidShowsInvalidStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.FAILED);
        strategy.setCurrentState(StrategyLifecycleState.FAILED);
        strategy.setLatestOrderStatus("invalid");

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals("Invalid - not found at broker", label);
    }

    @Test
    void valueAtUsesLastSellPriceButNoPnlForClosedPosition() {
        Position position = new Position("AAPL");
        Strategy completed = completedStrategy();

        assertEquals("120.00", presenter.valueAt(
                completed,
                position,
                new BigDecimal("120.00"),
                new BigDecimal("200.00"),
                4,
                "Completed",
                "Paper"
        ));
        assertEquals("-", presenter.valueAt(
                completed,
                position,
                new BigDecimal("120.00"),
                new BigDecimal("200.00"),
                6,
                "Completed",
                "Paper"
        ));
    }

    @Test
    void dayPriceColumnsRenderBaseBuyFillAndTodaysRange() {
        StrategyTablePresenter.DayPrices prices = new StrategyTablePresenter.DayPrices(
                new BigDecimal("179.31"),
                new BigDecimal("180.10"),
                new BigDecimal("178.20"),
                new BigDecimal("185.90")
        );

        assertEquals("179.31", presenter.valueAt(strategy(), new Position("AAPL"),
                BigDecimal.ZERO, BigDecimal.ZERO, 12, "Active", prices));
        assertEquals("180.10", presenter.valueAt(strategy(), new Position("AAPL"),
                BigDecimal.ZERO, BigDecimal.ZERO, 13, "Active", prices));
        assertEquals("178.20", presenter.valueAt(strategy(), new Position("AAPL"),
                BigDecimal.ZERO, BigDecimal.ZERO, 14, "Active", prices));
        assertEquals("185.90", presenter.valueAt(strategy(), new Position("AAPL"),
                BigDecimal.ZERO, BigDecimal.ZERO, 15, "Active", prices));
    }

    @Test
    void dayPriceColumnsShowDashRatherThanZeroWhenDataIsMissing() {
        // Market data or the fill may simply not be available yet; a fabricated 0.00 would read
        // as a real price on a trading screen, so these must render "-".
        for (int column : new int[]{12, 13, 14, 15}) {
            assertEquals("-", presenter.valueAt(strategy(), new Position("AAPL"),
                            BigDecimal.ZERO, BigDecimal.ZERO, column, "Active",
                            StrategyTablePresenter.DayPrices.EMPTY),
                    "column " + column + " must render a dash when unavailable");
            assertEquals("-", presenter.valueAt(strategy(), new Position("AAPL"),
                            BigDecimal.ZERO, BigDecimal.ZERO, column, "Active",
                            new StrategyTablePresenter.DayPrices(
                                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO)),
                    "column " + column + " must render a dash for a zero price");
        }
    }

    @Test
    void existingColumnContractIsUnchangedByTheNewDayPriceColumns() {
        // The grid expresses ordering via its own mapping table, so presenter indices must stay put.
        Position position = new Position("AAPL");
        position.applyBuy(2, new BigDecimal("100.00"));
        position.setLastPrice(new BigDecimal("110.00"));

        assertEquals("AAPL", presenter.valueAt(strategy(), position, BigDecimal.ZERO, BigDecimal.ZERO, 0, "s"));
        assertEquals(2, presenter.valueAt(strategy(), position, BigDecimal.ZERO, BigDecimal.ZERO, 2, "s"));
        assertEquals("100.00", presenter.valueAt(strategy(), position, BigDecimal.ZERO, BigDecimal.ZERO, 3, "s"));
        assertEquals("110.00", presenter.valueAt(strategy(), position, BigDecimal.ZERO, BigDecimal.ZERO, 4, "s"));
    }

    @Test
    void valueAtShowsConfiguredTimeInForceWithHowLongTheRowHasBeenOnTheGrid() {
        Strategy strategy = strategy();
        strategy.setTimeInForce(com.neuralarc.model.TimeInForce.GTC);

        Object value = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                8,
                "Limit Base Buy Placed"
        );

        String cell = String.valueOf(value);
        org.junit.jupiter.api.Assertions.assertTrue(cell.startsWith("GTC · "), cell);
        assertEquals(StrategyTablePresenter.gridAge(strategy.createdAt(), java.time.LocalDate.now()),
                cell.substring("GTC · ".length()));
    }

    @Test
    void pnlIsBlankWhenNoSharesAreHeldWhateverTheStatus() {
        Strategy cancelled = strategy();
        cancelled.setStatus(StrategyStatus.PAUSED);
        cancelled.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);

        assertEquals("-", presenter.valueAt(cancelled, new Position("AAPL"), new BigDecimal("120.00"),
                new BigDecimal("16.64"), 6, "Cancelled by user. Waiting for manual restart.", "Paper"));
        assertEquals("-", presenter.valueAt(strategy(), new Position("AAPL"), null,
                new BigDecimal("16.64"), 6, "Active", "Paper"));
        assertEquals("-", presenter.valueAt(completedStrategy(), new Position("AAPL"), new BigDecimal("120.00"),
                new BigDecimal("16.64"), 6, "Completed", "Paper"), "a past exit's P&L is not shown beside a re-entry");
    }

    @Test
    void valueAtShowsNoPnlForClosedPositionEvenWhenItLost() {
        Position position = new Position("AAPL");

        assertEquals("-", presenter.valueAt(
                completedStrategy(),
                position,
                new BigDecimal("95.00"),
                new BigDecimal("-45.67"),
                6,
                "Completed",
                "Paper"
        ));
    }

    @Test
    void completedStatusShowsProfitBookedAmount() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.COMPLETED);
        strategy.setCurrentState(StrategyLifecycleState.COMPLETED);

        String label = presenter.displayStatusLabel(
                strategy,
                new Position("AAPL"),
                false,
                false,
                false,
                false,
                new BigDecimal("123.456")
        );

        assertEquals("Completed - Profit Booked $123.46", label);
    }

    @Test
    void completedStatusShowsProfitBookedAmountWithSellPrice() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.COMPLETED);
        strategy.setCurrentState(StrategyLifecycleState.COMPLETED);

        String label = presenter.displayStatusLabel(
                strategy,
                new Position("AAPL"),
                false,
                false,
                false,
                false,
                new BigDecimal("123.456"),
                new BigDecimal("101.234")
        );

        assertEquals("Completed - Profit Booked $123.46 @ $101.23", label);
    }

    @Test
    void sellTriggerCompletedStatusShowsProfitBookedAmountWithSellPrice() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.COMPLETED);
        strategy.setCurrentState(StrategyLifecycleState.COMPLETED);
        strategy.setLastTriggeredRuleType("SELL_RULE");

        String label = presenter.displayStatusLabel(
                strategy,
                new Position("AAPL"),
                false,
                false,
                false,
                false,
                new BigDecimal("123.456"),
                new BigDecimal("101.234")
        );

        assertEquals("Sell Trigger Completed - Profit Booked $123.46 @ $101.23", label);
    }

    @Test
    void completedStatusShowsLossBookedAmount() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.COMPLETED);
        strategy.setCurrentState(StrategyLifecycleState.COMPLETED);

        String label = presenter.displayStatusLabel(
                strategy,
                new Position("AAPL"),
                false,
                false,
                false,
                false,
                new BigDecimal("-45.67")
        );

        assertEquals("Completed - Loss Booked $45.67", label);
    }

    @Test
    void valueAtSourceColumnsExposeEntryAndExitIndependently() {
        Strategy strategy = strategy();
        strategy.setName("I_AM_FEELING_LUCKY: AAPL Paper");
        strategy.setLastEvent("Alpaca Paper mode from I Am Feeling Lucky. Source top mover gainer.");
        strategy.setStatus(StrategyStatus.COMPLETED);
        strategy.setCurrentState(StrategyLifecycleState.COMPLETED);
        strategy.setLastTriggeredRuleType("MANUAL_EXIT");

        Object entryValue = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                9,
                "Active",
                "Paper"
        );
        Object exitValue = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                10,
                "Active",
                "Paper"
        );

        assertEquals("Picks [Gainers]", entryValue);
        assertEquals("Manual - User Exit", exitValue);
    }

    @Test
    void completedLossShowsLossExitWhenRuleWasNotPersisted() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.COMPLETED);
        strategy.setCurrentState(StrategyLifecycleState.COMPLETED);
        strategy.setLastTriggeredRuleType("");

        Object exitValue = presenter.valueAt(
                strategy,
                new Position("JOBY"),
                BigDecimal.ZERO,
                new BigDecimal("-4.90"),
                10,
                "Completed - Loss Booked $4.90",
                "Paper"
        );

        assertEquals("Autonomous - Loss Exit", exitValue);
    }

    @Test
    void autonomousExitSourcesIncludeSystemOwnership() {
        Strategy stopLoss = completedStrategyWithRule("STOP_LOSS_RULE");
        Strategy sellTrigger = completedStrategyWithRule("SELL_RULE");
        Strategy profitExit = completedStrategyWithRule("PROFIT_EXIT");

        assertEquals("Autonomous - Stop Loss", presenter.valueAt(stopLoss, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 10, "Completed", "Paper"));
        assertEquals("Autonomous - Sell Trigger", presenter.valueAt(sellTrigger, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 10, "Completed", "Paper"));
        assertEquals("Autonomous - Profit Exit", presenter.valueAt(profitExit, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 10, "Completed", "Paper"));
    }

    @Test
    void entrySourceUsesLegacyLuckySourceFromNameWhenOrderSubmissionOverwritesLastEvent() {
        Strategy strategy = strategy();
        strategy.setName("I_AM_FEELING_LUCKY_GAINERS: AAPL Paper");
        strategy.setLastEvent("Stop loss sell submitted");

        Object entryValue = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                9,
                "Active",
                "Paper"
        );

        assertEquals("Picks [Gainers]", entryValue);
    }

    @Test
    void aSmartPicksRowInAWorkspaceIsLabelledWithTheWorkspaceAndItsMoverSide() {
        presenter.setWorkspaceNameLookup(id -> "movers-id".equals(id) ? "High Volatility Movers" : null);
        Strategy strategy = strategy();
        strategy.setName("SMART_PICKS_LOSERS: NIO Live");
        strategy.setLastEvent("Order BASE_BUY is SUBMITTED");
        strategy.setWorkspaceId("movers-id");

        assertEquals("High Volatility Movers - Losers", entrySource(strategy));
    }

    @Test
    void aSmartPicksRowWithNoMoverSideShowsJustItsWorkspace() {
        // Diversified Leaders showed "Picks [Reviewed]".
        presenter.setWorkspaceNameLookup(id -> "Diversified Leaders");
        Strategy strategy = strategy();
        strategy.setName("SMART_PICKS_REVIEWED: MSFT Live");
        strategy.setWorkspaceId("leaders-id");

        assertEquals("Diversified Leaders", entrySource(strategy));
    }

    @Test
    void aSmartPicksRowOutsideAnyWorkspaceKeepsTheGenericLabel() {
        presenter.setWorkspaceNameLookup(id -> "Should not be used");
        Strategy strategy = strategy();
        strategy.setName("SMART_PICKS_GAINERS: AAPL Paper");

        assertEquals("Picks [Gainers]", entrySource(strategy));
    }

    private Object entrySource(Strategy strategy) {
        return presenter.valueAt(strategy, new Position(strategy.symbol()), BigDecimal.ZERO, BigDecimal.ZERO, 9, "Active", "Paper");
    }

    @Test
    void entrySourceRecognizesSmartPicksNameToken() {
        Strategy strategy = strategy();
        strategy.setName("SMART_PICKS_GAINERS: AAPL Paper");
        strategy.setLastEvent("Stop loss sell submitted");

        Object entryValue = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                9,
                "Active",
                "Paper"
        );

        assertEquals("Picks [Gainers]", entryValue);
    }

    @Test
    void entrySourceRecognizesSmartPicksLastEvent() {
        Strategy strategy = strategy();
        strategy.setName("AAPL Paper");
        strategy.setLastEvent("Alpaca Paper mode from Smart Picks. Source top mover gainer.");

        Object entryValue = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                9,
                "Active",
                "Paper"
        );

        assertEquals("Picks [Gainers]", entryValue);
    }

    @Test
    void entrySourceRecognizesWeekendReboundSmartPicks() {
        Strategy strategy = strategy();
        strategy.setName("SMART_PICKS_WEEKEND_REBOUND: AAPL Paper");
        strategy.setLastEvent("Order BASE_BUY is ACCEPTED");

        Object entryValue = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                9,
                "Limit Base Buy Placed",
                "Paper"
        );

        assertEquals("Picks [Weekend Rebound]", entryValue);
    }

    @Test
    void entrySourceUsesBrokerSyncedNameWhenPollingOverwritesRemoteSyncEvent() {
        Strategy strategy = strategy();
        strategy.setName("MGRT Remote Strategy");
        strategy.setLastEvent("Order BASE_BUY is ACCEPTED");

        Object entryValue = presenter.valueAt(
                strategy,
                new Position("MGRT"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                9,
                "Limit Base Buy Placed",
                "Paper"
        );

        assertEquals("Broker Synced", entryValue);
    }

    @Test
    void entrySourceRecognizesLegacyReviewedLuckySource() {
        Strategy strategy = strategy();
        strategy.setName("I_AM_FEELING_LUCKY_REVIEWED: INFQ.WS Paper");
        strategy.setLastEvent("Order BASE_BUY is ACCEPTED");

        Object entryValue = presenter.valueAt(
                strategy,
                new Position("INFQ.WS"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                9,
                "Limit Base Buy Placed",
                "Paper"
        );

        assertEquals("Picks [Reviewed]", entryValue);
    }

    @Test
    void entrySourceShowsLegacyLuckyLosersAndExitSourceStaysBlankForBuyRule() {
        Strategy strategy = strategy();
        strategy.setName("I_AM_FEELING_LUCKY_LOSERS: TSLA Paper");
        strategy.setLastEvent("Order BASE_BUY is ACCEPTED");
        strategy.setLastTriggeredRuleType("BASE_BUY");

        Object entryValue = presenter.valueAt(
                strategy,
                new Position("TSLA"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                9,
                "Limit Base Buy Placed",
                "Paper"
        );
        Object exitValue = presenter.valueAt(
                strategy,
                new Position("TSLA"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                10,
                "Limit Base Buy Placed",
                "Paper"
        );

        assertEquals("Picks [Losers]", entryValue);
        assertEquals("", exitValue);
    }

    @Test
    void exitSourceStaysBlankUntilSellCompletes() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategy.setLastTriggeredRuleType("TARGET_SELL");

        Object exitValue = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                10,
                "Limit Sell Placed",
                "Paper"
        );

        assertEquals("", exitValue);
    }

    @Test
    void exitSourceStaysBlankForExpiredOrCancelledBuyOrder() {
        Strategy expired = strategy();
        expired.setStatus(StrategyStatus.FAILED);
        expired.setCurrentState(StrategyLifecycleState.FAILED);
        expired.setLatestOrderStatus("expired");

        Strategy cancelled = strategy();
        cancelled.setStatus(StrategyStatus.PAUSED);
        cancelled.setCurrentState(StrategyLifecycleState.PAUSED);
        cancelled.setPauseReason(PauseReason.MANUAL_LIMIT_BUY_CANCELED);

        assertEquals("", presenter.valueAt(expired, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 10, "Expired", "Paper"));
        assertEquals("", presenter.valueAt(cancelled, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 10, "Canceled", "Paper"));
    }

    @Test
    void sharesColumnShowsPendingBaseBuyQuantityBeforeFill() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategy.setBaseBuyQuantity(25);

        Object quantityValue = presenter.valueAt(
                strategy,
                new Position("AAPL"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                2,
                "Limit Base Buy Placed",
                "Paper"
        );

        assertEquals(25, quantityValue);
    }

    @Test
    void sharesColumnPrefersFilledPositionQuantity() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategy.setBaseBuyQuantity(25);
        Position position = new Position("AAPL");
        position.applyBuy(7, new BigDecimal("100.00"));

        Object quantityValue = presenter.valueAt(
                strategy,
                position,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                2,
                "Limit Base Buy Partially Filled",
                "Paper"
        );

        assertEquals(7, quantityValue);
    }

    @Test
    void statusShowsPendingBaseBuyPriceQuantityAndBrokerStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.BASE_BUY_PLACED);
        strategy.setBaseBuyQuantity(25);
        strategy.setLatestOrderStatus("new");

        String label = presenter.displayStatusLabel(strategy, new Position("AAPL"), false, true, false);

        assertEquals("Limit Base Buy Placed - @ $100.00/25 (New)", label);
    }

    @Test
    void statusShowsLimitSellPriceQuantityAndBrokerStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        strategy.setLatestOrderStatus("new");
        Position position = new Position("AAPL");
        position.applyBuy(8, new BigDecimal("100.00"));

        String label = presenter.displayStatusLabel(strategy, position, false, true, false);

        assertEquals("Limit Sell Placed - @ $120.00/8 (New)", label);
    }

    @Test
    void statusShowsPendingLimitSellAndManualLimitBuyTogetherForHeldPosition() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        Position position = new Position("AAPL");
        position.applyBuy(8, new BigDecimal("100.00"));

        String label = presenter.displayStatusLabel(
                strategy,
                position,
                false,
                false,
                false,
                false,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                new StrategyTablePresenter.PendingOrderSummary(new BigDecimal("98.00"), new BigDecimal("2"), true),
                new StrategyTablePresenter.PendingOrderSummary(new BigDecimal("120.00"), new BigDecimal("8"))
        );

        assertEquals("Position: 8 filled — Limit Sell Pending - @ $120.00/8 + Manual Limit Buy Pending Fill - @ $98.00/2", label);
    }


    private String labelWithBothOrdersPending(String lastPrice) {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.ACTIVE);
        strategy.setCurrentState(StrategyLifecycleState.SELL_PLACED);
        Position position = new Position("AAPL");
        position.applyBuy(8, new BigDecimal("100.00"));
        position.setLastPrice(new BigDecimal(lastPrice));
        return presenter.displayStatusLabel(
                strategy, position, false, false, false, false, BigDecimal.ZERO, BigDecimal.ZERO,
                new StrategyTablePresenter.PendingOrderSummary(new BigDecimal("90.00"), new BigDecimal("5")),
                new StrategyTablePresenter.PendingOrderSummary(new BigDecimal("120.00"), new BigDecimal("8")));
    }

    @Test
    void positionBelowAverageCostLeadsWithTheNextLossBuy() {
        String label = labelWithBothOrdersPending("95.00");
        assertTrue(label.contains("@ $90.00/5"), label);
        assertFalse(label.contains("Limit Sell"), label);
    }

    @Test
    void positionAboveAverageCostLeadsWithTheNextSell() {
        String label = labelWithBothOrdersPending("105.00");
        assertTrue(label.contains("Limit Sell Pending - @ $120.00/8"), label);
        assertFalse(label.contains("$90.00"), label);
    }

    @Test
    void gapRocketRecommendationShowsPendingBaseBuyStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.CREATED);
        strategy.setCurrentState(StrategyLifecycleState.CREATED);
        strategy.setLatestOrderStatus("GAP_ROCKET_RECOMMENDED");
        strategy.setBaseBuyLimitPrice(new BigDecimal("203.60"));

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals("Base buy pending to place order @ $203.60", label);
    }

    @Test
    void pendingBaseBuyNeverShowsAbovetheCurrentPrice() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.CREATED);
        strategy.setCurrentState(StrategyLifecycleState.CREATED);
        strategy.setLatestOrderStatus("GAP_ROCKET_RECOMMENDED");
        strategy.setBaseBuyLimitPrice(new BigDecimal("6.01"));
        Position position = new Position(strategy.symbol());
        position.setLastPrice(new BigDecimal("5.96"));

        String label = presenter.displayStatusLabel(strategy, position, false, false, false);

        assertEquals("Base buy pending to place order @ $5.96", label);
    }

    @Test
    void orbRecommendationShowsPendingBaseBuyStatus() {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.CREATED);
        strategy.setCurrentState(StrategyLifecycleState.CREATED);
        strategy.setLatestOrderStatus("ORB_RECOMMENDED");
        strategy.setBaseBuyLimitPrice(new BigDecimal("101.10"));

        String label = presenter.displayStatusLabel(strategy, false, false, false);

        assertEquals("Base buy pending to place order @ $101.10", label);
    }

    @Test
    void gapRocketRecommendationShowsGapAndGoEntrySource() {
        Strategy strategy = strategy();
        strategy.setName("GAP_ROCKET: NVDA PAPER");
        strategy.setLatestOrderStatus("GAP_ROCKET_RECOMMENDED");

        Object value = presenter.valueAt(strategy, new Position("NVDA"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("Gap and go strategy", value);
    }

    @Test
    void orbRecommendationShowsOrbEntrySource() {
        Strategy strategy = strategy();
        strategy.setName("ORB_ENGINE: AAPL PAPER");
        strategy.setLatestOrderStatus("ORB_ARMED");

        Object value = presenter.valueAt(strategy, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("ORB Engine strategy", value);
    }

    @Test
    void orbEntrySourcePreservedAfterRepositionClearsOrderStatus() {
        Strategy strategy = strategy();
        strategy.setName("ORB_ENGINE: AAPL PAPER");
        strategy.setLatestOrderStatus("new");
        strategy.setLastEvent("Expired strategy reposition requested");

        Object value = presenter.valueAt(strategy, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("ORB Engine strategy", value);
    }

    @Test
    void swingVaultEntrySourcePreservedAfterRepositionClearsOrderStatus() {
        Strategy strategy = strategy();
        strategy.setName("SWING_VAULT: TSLA PAPER");
        strategy.setLatestOrderStatus("new");
        strategy.setLastEvent("Expired strategy reposition requested");

        Object value = presenter.valueAt(strategy, new Position("TSLA"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("Swing Vault strategy", value);
    }

    @Test
    void vwapDeskEntrySourcePreservedAfterRepositionClearsOrderStatus() {
        Strategy strategy = strategy();
        strategy.setName("VWAP_DESK: NVDA PAPER");
        strategy.setLatestOrderStatus("accepted");
        strategy.setLastEvent("Expired strategy reposition requested");

        Object value = presenter.valueAt(strategy, new Position("NVDA"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("VWAP Desk strategy", value);
    }

    @Test
    void rangeRiderEntrySourcePreservedAfterRepositionClearsOrderStatus() {
        Strategy strategy = strategy();
        strategy.setName("RANGE_RIDER: MSFT LIVE");
        strategy.setLatestOrderStatus("accepted");
        strategy.setLastEvent("Expired strategy reposition requested");

        Object value = presenter.valueAt(strategy, new Position("MSFT"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("Range Rider strategy", value);
    }

    @Test
    void dipHunterEntrySourcePreservedAfterRepositionClearsOrderStatus() {
        Strategy strategy = strategy();
        strategy.setName("DIP_HUNTER: AMZN PAPER");
        strategy.setLatestOrderStatus("new");
        strategy.setLastEvent("Expired strategy reposition requested");

        Object value = presenter.valueAt(strategy, new Position("AMZN"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("Dip Hunter strategy", value);
    }

    @Test
    void profitShieldEntrySourcePreservedAfterRepositionClearsOrderStatus() {
        Strategy strategy = strategy();
        strategy.setName("PROFIT_SHIELD: AAPL PAPER");
        strategy.setLatestOrderStatus("new");
        strategy.setLastEvent("Expired strategy reposition requested");

        Object value = presenter.valueAt(strategy, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("Profit Shield strategy", value);
    }

    @Test
    void gapRocketEntrySourcePreservedAfterRepositionClearsOrderStatus() {
        Strategy strategy = strategy();
        strategy.setName("GAP_ROCKET: NVDA PAPER");
        strategy.setLatestOrderStatus("new");
        strategy.setLastEvent("Expired strategy reposition requested");

        Object value = presenter.valueAt(strategy, new Position("NVDA"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("Gap and go strategy", value);
    }

    @Test
    void earningsHunterEntrySourcePreservedAfterRepositionClearsOrderStatus() {
        Strategy strategy = strategy();
        strategy.setName("EARNINGS_HUNTER: AAPL PAPER");
        strategy.setLatestOrderStatus("new");
        strategy.setLastEvent("Expired strategy reposition requested");

        Object value = presenter.valueAt(strategy, new Position("AAPL"), BigDecimal.ZERO, BigDecimal.ZERO, 9, "");

        assertEquals("Earnings Hunter strategy", value);
    }

    private Strategy completedStrategy() {
        Strategy completed = strategy();
        completed.setStatus(StrategyStatus.COMPLETED);
        return completed;
    }

    private Strategy strategy() {
        return new Strategy(
                UUID.randomUUID().toString(),
                "AAPL Strategy",
                "AAPL",
                StrategyMode.PAPER,
                StrategyStatus.ACTIVE,
                StrategyLifecycleState.BASE_BUY_PLACED,
                new BigDecimal("100.00"),
                10,
                new BigDecimal("95.00"),
                5,
                new BigDecimal("90.00"),
                5,
                true,
                StopLossType.FIXED_PRICE,
                new BigDecimal("85.00"),
                BigDecimal.ZERO,
                false,
                BigDecimal.ZERO,
                true,
                new BigDecimal("120.00"),
                new BigDecimal("100.00"),
                true,
                false,
                ProfitHoldType.PERCENT_TRAILING,
                new BigDecimal("5.00"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                false,
                30,
                new BigDecimal("10000.00"),
                5,
                Instant.now(),
                Instant.now()
        );
    }

    private Strategy completedStrategyWithRule(String rule) {
        Strategy strategy = strategy();
        strategy.setStatus(StrategyStatus.COMPLETED);
        strategy.setCurrentState(StrategyLifecycleState.COMPLETED);
        strategy.setLastTriggeredRuleType(rule);
        return strategy;
    }
}
