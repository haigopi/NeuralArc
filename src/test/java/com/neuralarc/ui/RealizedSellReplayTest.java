package com.neuralarc.ui;

import com.neuralarc.model.StrategyOrder;
import com.neuralarc.model.StrategyOrderSide;
import com.neuralarc.model.StrategyOrderStatus;
import com.neuralarc.model.StrategyOrderType;
import com.neuralarc.model.StrategyStage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealizedSellReplayTest {
    private static StrategyOrder fill(StrategyOrderSide side, String qty, String price, String at) {
        Instant when = Instant.parse(at);
        return new StrategyOrder(UUID.randomUUID().toString(), "s1",
                side == StrategyOrderSide.BUY ? StrategyStage.BASE_BUY : StrategyStage.TARGET_SELL,
                "ord-" + UUID.randomUUID(), "client-" + UUID.randomUUID(), "AAA", side,
                StrategyOrderType.LIMIT, new BigDecimal(price), BigDecimal.ZERO,
                new BigDecimal(qty), new BigDecimal(qty), new BigDecimal(price),
                StrategyOrderStatus.FILLED, when, when, when, "{}");
    }

    @Test
    void eachFilledSellRealizesAgainstTheAverageCostOfTheBuysBeforeIt() {
        List<RealizedSellReplay.Sell> sells = RealizedSellReplay.replay(List.of(
                fill(StrategyOrderSide.BUY, "10", "10", "2026-03-01T15:00:00Z"),
                fill(StrategyOrderSide.SELL, "4", "12", "2026-03-02T15:00:00Z"),
                fill(StrategyOrderSide.SELL, "6", "9", "2026-03-03T15:00:00Z")));

        assertEquals(2, sells.size());
        assertEquals(new BigDecimal("8.00"), sells.get(0).realizedPnl());
        assertEquals(new BigDecimal("-6.00"), sells.get(1).realizedPnl());
    }

    @Test
    void netInYearCountsOnlySellsFilledInThatYearAndNetsLossesAgainstGains() {
        List<RealizedSellReplay.Sell> sells = RealizedSellReplay.replay(List.of(
                fill(StrategyOrderSide.BUY, "30", "10", "2025-12-15T15:00:00Z"),
                fill(StrategyOrderSide.SELL, "10", "20", "2025-12-20T15:00:00Z"),   // +100, last year
                fill(StrategyOrderSide.SELL, "10", "15", "2026-02-01T15:00:00Z"),   // +50
                fill(StrategyOrderSide.SELL, "10", "8", "2026-02-02T15:00:00Z")));  // -20

        assertEquals(new BigDecimal("30.00"), RealizedSellReplay.netInYear(sells, 2026, ZoneOffset.UTC));
        assertEquals(new BigDecimal("100.00"), RealizedSellReplay.netInYear(sells, 2025, ZoneOffset.UTC));
        assertEquals(new BigDecimal("0.00"), RealizedSellReplay.netInYear(sells, 2024, ZoneOffset.UTC));
    }

    @Test
    void sellDatesAreAssignedToTheCalendarDayInTheGivenZone() {
        RealizedSellReplay.Sell sell = new RealizedSellReplay.Sell(
                BigDecimal.ONE, Instant.parse("2026-12-31T23:30:00Z"));

        assertTrue(sell.isOn(LocalDate.of(2026, 12, 31), ZoneOffset.UTC));
        assertTrue(sell.isInYear(2026, ZoneOffset.UTC));
        assertTrue(sell.isInYear(2027, ZoneOffset.ofHours(2)), "it is already January 1st two hours east of UTC");
    }

    @Test
    void earlierYearBuysStillShapeTheAverageCostThisYearsSellsAreMeasuredAgainst() {
        // 10 at 100 last year and 10 at 140 this year average 120; selling 10 at 130 books 100.
        List<RealizedSellReplay.Sell> sells = RealizedSellReplay.replay(List.of(
                fill(StrategyOrderSide.BUY, "10", "100", "2025-05-01T15:00:00Z"),
                fill(StrategyOrderSide.BUY, "10", "140", "2026-01-08T15:00:00Z"),
                fill(StrategyOrderSide.SELL, "10", "130", "2026-06-01T15:00:00Z")));

        assertEquals(new BigDecimal("100.00"), RealizedSellReplay.netInYear(sells, 2026, ZoneOffset.UTC));
    }

    @Test
    void fillsOutOfOrderAreReplayedByFillTime() {
        List<RealizedSellReplay.Sell> sells = RealizedSellReplay.replay(List.of(
                fill(StrategyOrderSide.SELL, "5", "130", "2026-02-02T15:00:00Z"),
                fill(StrategyOrderSide.BUY, "10", "100", "2026-01-02T15:00:00Z")));

        assertEquals(new BigDecimal("150.00"), RealizedSellReplay.netInYear(sells, 2026, ZoneOffset.UTC));
    }
}
