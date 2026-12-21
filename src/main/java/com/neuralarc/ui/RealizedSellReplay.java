package com.neuralarc.ui;

import com.neuralarc.model.StrategyOrder;
import com.neuralarc.model.StrategyOrderSide;
import com.neuralarc.model.StrategyOrderStatus;
import com.neuralarc.service.SellBasis;
import com.neuralarc.util.Monetary;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Replays one strategy's fills in order to work out what each filled sell realized, tracking the
 * average cost as buys come in. One {@link Sell} per filled sell, with the moment it filled, so the
 * same numbers can feed win rate, today's P&amp;L and the year-to-date total behind loss harvesting.
 */
final class RealizedSellReplay {
    private RealizedSellReplay() {
    }

    /** What one filled sell realized, and when. {@code when} is null only for an order with no timestamps. */
    record Sell(BigDecimal realizedPnl, Instant when) {
        boolean isOn(LocalDate day, ZoneId zone) {
            return when != null && LocalDate.ofInstant(when, zone).equals(day);
        }

        boolean isInYear(int year, ZoneId zone) {
            return when != null && LocalDate.ofInstant(when, zone).getYear() == year;
        }
    }

    static List<Sell> replay(List<StrategyOrder> orders) {
        List<StrategyOrder> filledOrders = orders.stream()
                .filter(order -> order.status() == StrategyOrderStatus.FILLED
                        || order.status() == StrategyOrderStatus.PARTIALLY_FILLED)
                .filter(order -> StrategyOrderFillSupport.resolvedFilledQuantity(order).compareTo(BigDecimal.ZERO) > 0)
                .sorted(Comparator
                        .comparing(StrategyOrder::filledAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(StrategyOrder::submittedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();

        List<Sell> result = new ArrayList<>();
        BigDecimal positionQty = BigDecimal.ZERO;
        BigDecimal averageCost = BigDecimal.ZERO;
        for (StrategyOrder order : filledOrders) {
            BigDecimal quantity = StrategyOrderFillSupport.resolvedFilledQuantity(order);
            BigDecimal fillPrice = StrategyOrderFillSupport.resolvedFillPrice(order);
            if (order.side() == StrategyOrderSide.BUY) {
                BigDecimal runningCost = averageCost.multiply(positionQty).add(fillPrice.multiply(quantity));
                positionQty = positionQty.add(quantity);
                if (positionQty.compareTo(BigDecimal.ZERO) > 0) {
                    averageCost = runningCost.divide(positionQty, 8, RoundingMode.HALF_UP);
                }
                continue;
            }
            SellBasis.Result basis = SellBasis.of(
                    fillPrice, quantity, positionQty, averageCost, SellBasis.brokerAverageEntry(order));
            if (basis.isEmpty()) {
                continue;
            }
            Instant when = order.filledAt() != null ? order.filledAt() : order.submittedAt();
            result.add(new Sell(Monetary.round(basis.realized()), when));
            // Only the tracked shares leave the tracked position, however the sale was priced.
            positionQty = positionQty.subtract(quantity.min(positionQty.max(BigDecimal.ZERO)));
            if (positionQty.compareTo(BigDecimal.ZERO) <= 0) {
                positionQty = BigDecimal.ZERO;
                averageCost = BigDecimal.ZERO;
            }
        }
        return result;
    }

    /** Net realized P&amp;L of the sells that filled in {@code year}: gains minus losses already taken. */
    static BigDecimal netInYear(List<Sell> sells, int year, ZoneId zone) {
        return Monetary.round(sells.stream()
                .filter(sell -> sell.isInYear(year, zone))
                .map(Sell::realizedPnl)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }
}
