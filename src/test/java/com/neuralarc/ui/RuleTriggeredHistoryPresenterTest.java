package com.neuralarc.ui;

import com.neuralarc.model.StrategyOrder;
import com.neuralarc.model.StrategyOrderSide;
import com.neuralarc.model.StrategyOrderStatus;
import com.neuralarc.model.StrategyOrderType;
import com.neuralarc.model.StrategyStage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleTriggeredHistoryPresenterTest {
    private final RuleTriggeredHistoryPresenter presenter = new RuleTriggeredHistoryPresenter();

    @Test
    void labelShowsCurrentRuleAndPastPlacedPartialFilledAndSoldHistory() {
        Instant baseTime = Instant.parse("2026-05-18T14:30:00Z");
        StrategyOrder baseBuy = order(
                StrategyStage.BASE_BUY,
                StrategyOrderSide.BUY,
                new BigDecimal("100.00"),
                new BigDecimal("10"),
                new BigDecimal("5"),
                new BigDecimal("100.25"),
                StrategyOrderStatus.PARTIALLY_FILLED,
                baseTime
        );
        StrategyOrder sell = order(
                StrategyStage.TARGET_SELL,
                StrategyOrderSide.SELL,
                new BigDecimal("110.00"),
                new BigDecimal("5"),
                new BigDecimal("5"),
                new BigDecimal("110.50"),
                StrategyOrderStatus.FILLED,
                baseTime.plusSeconds(3600)
        );

        String label = presenter.buildLabel(
                "Rules: Sell trigger active @ $110.00 | Waiting 5m",
                List.of(baseBuy, sell),
                instant -> instant.toString()
        );

        assertTrue(label.contains("<b>Current:</b> Sell trigger active @ $110.00 | Waiting 5m"));
        // Timeline layout: each step is its own row with the timestamp in a separate aligned cell.
        assertTrue(label.contains("Base Buy placed @ $100.00/10"), label);
        assertTrue(label.contains("2026-05-18T14:30:00Z"), label);
        assertTrue(label.contains("Base Buy partially filled @ $100.25/5"), label);
        assertTrue(label.contains("Target Sell sold @ $110.50/5"), label);
        assertTrue(label.contains("<table"), label);
    }

    @Test
    void labelFallsBackToCurrentRuleWhenThereIsNoHistory() {
        String label = presenter.buildLabel("Rules: Monitoring next configured rule", List.of(), Instant::toString);

        assertTrue(label.equals("Rules: Monitoring next configured rule"));
    }

    @Test
    void labelSkipsSupersededFailedRuleWhenLaterStageFillExists() {
        Instant baseTime = Instant.parse("2026-05-18T14:30:00Z");
        StrategyOrder failedBaseBuy = order(
                StrategyStage.BASE_BUY,
                StrategyOrderSide.BUY,
                new BigDecimal("100.00"),
                new BigDecimal("10"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.FAILED,
                baseTime
        );
        StrategyOrder filledBaseBuy = order(
                StrategyStage.BASE_BUY,
                StrategyOrderSide.BUY,
                new BigDecimal("99.75"),
                new BigDecimal("10"),
                new BigDecimal("10"),
                new BigDecimal("99.75"),
                StrategyOrderStatus.FILLED,
                baseTime.plusSeconds(180)
        );

        String label = presenter.buildLabel(
                "Rules: Base Buy Filled",
                List.of(failedBaseBuy, filledBaseBuy),
                Instant::toString
        );

        assertFalse(label.contains("Base Buy failed"));
        assertTrue(label.contains("Base Buy filled @ $99.75/10"));
    }

    @Test
    void labelConsolidatesRepeatedFailedRuleAttempts() {
        Instant baseTime = Instant.parse("2026-05-18T14:30:00Z");
        StrategyOrder firstFailed = order(
                StrategyStage.BASE_BUY,
                StrategyOrderSide.BUY,
                new BigDecimal("100.00"),
                new BigDecimal("10"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.FAILED,
                baseTime
        );
        StrategyOrder secondFailed = order(
                StrategyStage.BASE_BUY,
                StrategyOrderSide.BUY,
                new BigDecimal("100.00"),
                new BigDecimal("10"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.FAILED,
                baseTime.plusSeconds(60)
        );
        StrategyOrder thirdFailed = order(
                StrategyStage.BASE_BUY,
                StrategyOrderSide.BUY,
                new BigDecimal("100.00"),
                new BigDecimal("10"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                StrategyOrderStatus.FAILED,
                baseTime.plusSeconds(120)
        );

        String label = presenter.buildLabel(
                "Rules: Position Closed",
                List.of(firstFailed, secondFailed, thirdFailed),
                Instant::toString
        );

        assertTrue(label.contains("Base Buy failed x3 @ $100.00/10"), label);
        // The repeat window collapses into the single time cell for that consolidated row.
        assertTrue(label.contains("2026-05-18T14:30:00Z"), label);
        assertTrue(label.contains("style='color:#B71C1C; background-color:#FFF59D;'"));
        assertFalse(label.contains("Base Buy placed @ $100.00/10</td>"), label);
    }

    @Test
    void buyLimitFillKeepsBrokerAveragePricePrecisionWhenStopLossSoldAtRoundedPrice() {
        Instant baseTime = Instant.parse("2026-06-10T18:18:42Z");
        StrategyOrder stopLoss = order(
                StrategyStage.STOP_LOSS,
                StrategyOrderSide.SELL,
                new BigDecimal("9.00"),
                new BigDecimal("5.00"),
                new BigDecimal("5.00"),
                new BigDecimal("9.00"),
                StrategyOrderStatus.FILLED,
                baseTime
        );
        StrategyOrder buyLimit = order(
                StrategyStage.BUY_LIMIT_1,
                StrategyOrderSide.BUY,
                new BigDecimal("9.79"),
                new BigDecimal("1.00"),
                new BigDecimal("1.00"),
                new BigDecimal("8.998"),
                StrategyOrderStatus.FILLED,
                baseTime.plusSeconds(1)
        );

        String label = presenter.buildLabel(
                "Rules: Completed @ $9.79",
                List.of(stopLoss, buyLimit),
                Instant::toString
        );

        assertTrue(label.contains("Stop Loss sold @ $9.00/5"));
        assertTrue(label.contains("Buy Limit 1 filled @ $8.998/1"));
        assertFalse(label.contains("Buy Limit 1 filled @ $9.00/1"));
    }

    @Test
    void averagingDownShowsTheBlendedPriceThePositionIsNowAveragedInAt() {
        Instant start = Instant.parse("2026-05-18T14:30:00Z");
        StrategyOrder baseBuy = order(StrategyStage.BASE_BUY, StrategyOrderSide.BUY,
                new BigDecimal("10.00"), new BigDecimal("10"), new BigDecimal("10"),
                new BigDecimal("10.00"), StrategyOrderStatus.FILLED, start);
        StrategyOrder averageDown = order(StrategyStage.MANUAL_BUY, StrategyOrderSide.BUY,
                new BigDecimal("8.00"), new BigDecimal("10"), new BigDecimal("10"),
                new BigDecimal("8.00"), StrategyOrderStatus.FILLED, start.plusSeconds(3600));

        String label = presenter.buildLabel("Rules: Stop loss active",
                List.of(baseBuy, averageDown), Instant::toString);

        // The first entry is not an averaging step, so it shows only its own fill price.
        assertTrue(label.contains("Base Buy filled @ $10.00/10"), label);
        assertFalse(label.contains("Base Buy filled @ $10.00/10 - averaged in"), label);
        // The second buy blends 10 @ $10 with 10 @ $8 → $9.00.
        assertTrue(label.contains("Manual Buy filled @ $8.00/10 - averaged in @ $9.00"), label);
    }

    @Test
    void singleEntryPositionDoesNotClaimToBeAveraged() {
        Instant start = Instant.parse("2026-05-18T14:30:00Z");
        StrategyOrder baseBuy = order(StrategyStage.BASE_BUY, StrategyOrderSide.BUY,
                new BigDecimal("10.00"), new BigDecimal("10"), new BigDecimal("10"),
                new BigDecimal("10.00"), StrategyOrderStatus.FILLED, start);

        String label = presenter.buildLabel("Rules: Stop loss active", List.of(baseBuy), Instant::toString);

        assertFalse(label.contains("averaged in"), label);
    }

    @Test
    void reEntryAfterAFullExitStartsAFreshAverageInsteadOfBlendingAcrossTrades() {
        Instant start = Instant.parse("2026-05-18T14:30:00Z");
        StrategyOrder firstBuy = order(StrategyStage.BASE_BUY, StrategyOrderSide.BUY,
                new BigDecimal("10.00"), new BigDecimal("10"), new BigDecimal("10"),
                new BigDecimal("10.00"), StrategyOrderStatus.FILLED, start);
        StrategyOrder fullExit = order(StrategyStage.TARGET_SELL, StrategyOrderSide.SELL,
                new BigDecimal("12.00"), new BigDecimal("10"), new BigDecimal("10"),
                new BigDecimal("12.00"), StrategyOrderStatus.FILLED, start.plusSeconds(3600));
        StrategyOrder reEntry = order(StrategyStage.MANUAL_BUY, StrategyOrderSide.BUY,
                new BigDecimal("7.00"), new BigDecimal("10"), new BigDecimal("10"),
                new BigDecimal("7.00"), StrategyOrderStatus.FILLED, start.plusSeconds(7200));

        String label = presenter.buildLabel("Rules: Stop loss active",
                List.of(firstBuy, fullExit, reEntry), Instant::toString);

        // Blending the pre-exit cost into the re-entry would report a fictional basis.
        assertFalse(label.contains("averaged in @ $8.50"), label);
        assertTrue(label.contains("Manual Buy filled @ $7.00/10"), label);
    }

    private StrategyOrder order(
            StrategyStage stage,
            StrategyOrderSide side,
            BigDecimal price,
            BigDecimal requestedQuantity,
            BigDecimal filledQuantity,
            BigDecimal filledAveragePrice,
            StrategyOrderStatus status,
            Instant submittedAt
    ) {
        StrategyOrder order = new StrategyOrder(
                java.util.UUID.randomUUID().toString(),
                "strategy-1",
                stage,
                "alpaca-1",
                "client-1",
                "AAPL",
                side,
                StrategyOrderType.LIMIT,
                price,
                BigDecimal.ZERO,
                requestedQuantity,
                filledQuantity,
                filledAveragePrice,
                status,
                submittedAt,
                submittedAt.plusSeconds(60),
                status == StrategyOrderStatus.FILLED ? submittedAt.plusSeconds(120) : null,
                "{}"
        );
        return order;
    }

    @Test
    void stoodDownRearmedAndWaitingDecisionsAppearInTheTimelineWithTheirReason() {
        Instant t0 = Instant.parse("2026-11-28T15:00:00Z");
        List<com.neuralarc.model.StrategyExecutionEvent> audit = List.of(
                new com.neuralarc.model.StrategyExecutionEvent("e1", "s1", com.neuralarc.model.StrategyEventType.BUY_WAITING_FOR_FUNDS,
                        "BASE_BUY buy of 10 @ $8.00 not placed yet: it needs $80.00 but buying power is $20.00.", "{}", t0),
                new com.neuralarc.model.StrategyExecutionEvent("e2", "s1", com.neuralarc.model.StrategyEventType.LOSS_LEVEL_STOOD_DOWN,
                        "Buy Limit 1 cancelled to free its funds: price $9.00 is trending up.", "{}", t0.plusSeconds(60)),
                new com.neuralarc.model.StrategyExecutionEvent("e3", "s1", com.neuralarc.model.StrategyEventType.LOSS_LEVEL_REARMED,
                        "Buy Limit 1 re-armed: price $7.90 fell back.", "{}", t0.plusSeconds(120)),
                // Poll noise is not an audit entry and must not clutter the timeline.
                new com.neuralarc.model.StrategyExecutionEvent("e4", "s1", com.neuralarc.model.StrategyEventType.POLL_SUCCESS,
                        "poll ok", "{}", t0.plusSeconds(30)));

        String label = new RuleTriggeredHistoryPresenter().buildLabel("Current rule", List.of(), audit, instant -> instant.toString());

        assertTrue(label.contains("Waiting for funds: BASE_BUY buy of 10 @ $8.00"), label);
        assertTrue(label.contains("Stood down: Buy Limit 1 cancelled to free its funds: price $9.00 is trending up."), label);
        assertTrue(label.contains("Re-armed: Buy Limit 1 re-armed: price $7.90 fell back."), label);
        assertTrue(!label.contains("poll ok"));
        assertTrue(label.indexOf("Waiting for funds") < label.indexOf("Stood down")
                && label.indexOf("Stood down") < label.indexOf("Re-armed"), "oldest first");
    }

    @Test
    void fourSeparateOrdersOfTheSameSizeAreToldApartByTheirBrokerId() {
        Instant t = Instant.parse("2026-10-12T19:45:00Z");
        List<StrategyOrder> orders = new java.util.ArrayList<>();
        for (String brokerId : new String[]{"b7bf830e-9eaa-4476", "cee3aee7-aac2-4140", "baf5d12f-ba50-4c48", "c90d5eba-bfed-4991"}) {
            orders.add(new StrategyOrder("o-" + brokerId, "s1", StrategyStage.BASE_BUY, brokerId, "c-" + brokerId, "EDRY",
                    StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("48.74"), BigDecimal.ZERO,
                    new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("48.74"), StrategyOrderStatus.FILLED,
                    t.minusSeconds(60), t, t, "{}"));
        }

        String label = new RuleTriggeredHistoryPresenter().buildLabel("Current", orders, instant -> instant.toString());

        for (String shortId : new String[]{"b7bf830e", "cee3aee7", "baf5d12f", "c90d5eba"}) {
            assertTrue(label.contains("filled @ $48.74/10") && label.contains("(order " + shortId + ")"), shortId + " in " + label);
        }
    }

    @Test
    void anOrderWithNoBrokerIdAddsNothing() {
        StrategyOrder local = new StrategyOrder("o1", "s1", StrategyStage.BASE_BUY, "", "c1", "EDRY",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("1"), BigDecimal.ZERO, new BigDecimal("1"),
                BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED, Instant.now(), Instant.now(), null, "{}");

        assertEquals("", RuleTriggeredHistoryPresenter.orderRef(local));
        assertEquals("", RuleTriggeredHistoryPresenter.orderRef(null));
        assertEquals(" (order abc)", RuleTriggeredHistoryPresenter.orderRef(new StrategyOrder("o2", "s1", StrategyStage.BASE_BUY,
                "abc", "c2", "EDRY", StrategyOrderSide.BUY, StrategyOrderType.LIMIT, BigDecimal.ONE, BigDecimal.ZERO,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, StrategyOrderStatus.SUBMITTED, Instant.now(), Instant.now(), null, "{}")));
    }

    private static StrategyOrder buyWithStatus(StrategyOrderStatus status, String filled) {
        Instant at = Instant.parse("2026-11-28T22:00:00Z");
        return new StrategyOrder("o-" + status, "s1", StrategyStage.BUY_LIMIT_1, "", "c-" + status, "NVDA",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("128.00"), BigDecimal.ZERO,
                new BigDecimal("5"), new BigDecimal(filled), new BigDecimal("128.00"), status, at, at.plusSeconds(60),
                status == StrategyOrderStatus.FILLED ? at.plusSeconds(60) : null, "{}");
    }

    private static com.neuralarc.model.StrategyExecutionEvent audit(com.neuralarc.model.StrategyEventType type, String message) {
        return new com.neuralarc.model.StrategyExecutionEvent("e-" + type, "s1", type, message, "{}",
                Instant.parse("2026-11-28T22:16:00Z"));
    }

    private static String label(List<StrategyOrder> orders, com.neuralarc.model.StrategyExecutionEvent... events) {
        return new RuleTriggeredHistoryPresenter().buildLabel("Current", orders, List.of(events), instant -> "t");
    }

    private static final String FAILURE_SPAN = "<span style='color:#B71C1C; background-color:#FFF59D;'>";
    private static final String SUCCESS_SPAN = "<span style='color:" + RuleTriggeredHistoryPresenter.SUCCESS_COLOR + ";'>";
    private static final String WARNING_SPAN = "<span style='color:" + RuleTriggeredHistoryPresenter.WARNING_COLOR + ";'>";

    @Test
    void aFillIsColouredAsSuccessAndAPlacementStaysPlain() {
        String html = label(List.of(buyWithStatus(StrategyOrderStatus.FILLED, "5")));

        assertTrue(html.contains(SUCCESS_SPAN + "Buy Limit 1 filled"), html);
        assertTrue(html.contains("<td>Buy Limit 1 placed"), "placing is neither success nor failure: " + html);
    }

    @Test
    void aBrokerRefusalReadsAsAFailure() {
        String html = label(List.of(), audit(com.neuralarc.model.StrategyEventType.BUY_WAITING_FOR_FUNDS,
                "BUY_LIMIT_1 buy of 5 @ $128.00 rejected by the broker for insufficient buying power."));

        assertTrue(html.contains(FAILURE_SPAN + "Waiting for funds: BUY_LIMIT_1"), html);
    }

    @Test
    void waitingAndStandingDownAreWarningsAndRearmingIsSuccess() {
        String html = label(List.of(),
                audit(com.neuralarc.model.StrategyEventType.BUY_WAITING_FOR_FUNDS, "BASE_BUY not placed yet."),
                audit(com.neuralarc.model.StrategyEventType.LOSS_LEVEL_STOOD_DOWN, "cancelled."),
                audit(com.neuralarc.model.StrategyEventType.LOSS_LEVEL_REARMED, "placed again."));

        assertTrue(html.contains(WARNING_SPAN + "Waiting for funds: BASE_BUY not placed yet."), html);
        assertTrue(html.contains(WARNING_SPAN + "Stood down: cancelled."), html);
        assertTrue(html.contains(SUCCESS_SPAN + "Re-armed: placed again."), html);
    }

    @Test
    void aFailedOrderKeepsTheFailureHighlight() {
        String html = label(List.of(buyWithStatus(StrategyOrderStatus.REJECTED, "0")));

        assertTrue(html.contains(FAILURE_SPAN + "Buy Limit 1 rejected"), html);
    }

    private static com.neuralarc.model.StrategyExecutionEvent refusal(String id, String at, String message) {
        return new com.neuralarc.model.StrategyExecutionEvent(id, "s1",
                com.neuralarc.model.StrategyEventType.BUY_WAITING_FOR_FUNDS, message, "{}", Instant.parse(at));
    }

    private static final String REFUSED = "BUY_LIMIT_1 buy of 5 @ $128.00 rejected by the broker.";

    @Test
    void repeatedIdenticalRefusalsCollapseIntoOneLineWithACountAndTimeSpan() {
        // NVDA: the same refusal on every retry filled all six visible lines.
        String html = new RuleTriggeredHistoryPresenter().buildLabel("Current", List.of(), List.of(
                refusal("e3", "2026-11-28T22:45:00Z", REFUSED),
                refusal("e1", "2026-11-28T22:16:00Z", REFUSED),
                refusal("e2", "2026-11-28T22:20:00Z", REFUSED)), Instant::toString);

        assertEquals(1, html.split("Waiting for funds", -1).length - 1, html);
        assertTrue(html.contains(REFUSED + " x3"), html);
        assertTrue(html.contains("2026-11-28T22:16:00Z → 2026-11-28T22:45:00Z"), html);
        assertTrue(html.contains(FAILURE_SPAN + "Waiting for funds"), "keeps the failure colour");
    }

    @Test
    void aDifferentDecisionInBetweenKeepsTheRunsApart() {
        String html = new RuleTriggeredHistoryPresenter().buildLabel("Current", List.of(), List.of(
                refusal("e1", "2026-11-28T22:00:00Z", REFUSED),
                refusal("e2", "2026-11-28T22:05:00Z", REFUSED),
                new com.neuralarc.model.StrategyExecutionEvent("e3", "s1",
                        com.neuralarc.model.StrategyEventType.LOSS_LEVEL_REARMED, "placed again.", "{}",
                        Instant.parse("2026-11-28T22:10:00Z")),
                refusal("e4", "2026-11-28T22:15:00Z", REFUSED)), Instant::toString);

        assertEquals(2, html.split("Waiting for funds", -1).length - 1, html);
        assertTrue(html.contains(REFUSED + " x2"), html);
        assertTrue(html.indexOf(" x2") < html.indexOf("Re-armed"), "sequence preserved");
    }

    @Test
    void differentMessagesAreNeverMerged() {
        String html = new RuleTriggeredHistoryPresenter().buildLabel("Current", List.of(), List.of(
                refusal("e1", "2026-11-28T22:00:00Z", REFUSED),
                refusal("e2", "2026-11-28T22:05:00Z", REFUSED.replace("128.00", "120.00"))), Instant::toString);

        assertEquals(2, html.split("Waiting for funds", -1).length - 1, html);
        assertTrue(!html.contains(" x2"), html);
    }
}
