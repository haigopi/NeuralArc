package com.neuralarc.ui;

import com.neuralarc.util.Monetary;

import java.math.BigDecimal;
import java.util.List;

/**
 * What this year's realized gains cost in US federal tax, with and without harvesting the selected
 * losses, at each rate they could be taxed at.
 *
 * <p>Deliberately simple and federal only: the gains are taxed at one flat rate per row. State tax,
 * the 3.8% net investment income tax, bracket changes caused by the gains themselves and losses
 * carried over from earlier years are left out.
 */
final class LossHarvestTaxEstimate {
    /**
     * One rate the gains could be taxed at. Short-term gains (held a year or less) are taxed as
     * ordinary income; long-term gains have their own rates.
     */
    record Rate(int percent, boolean longTerm) {
        String label() {
            return percent + (longTerm ? "% LT" : "%");
        }
    }

    static final List<Rate> RATES = List.of(
            new Rate(10, false), new Rate(12, false), new Rate(22, false), new Rate(24, false),
            new Rate(32, false), new Rate(35, false), new Rate(37, false),
            new Rate(15, true), new Rate(20, true));

    record Line(Rate rate, BigDecimal taxWithoutHarvest, BigDecimal taxWithHarvest, BigDecimal saved) {
    }

    private LossHarvestTaxEstimate() {
    }

    /**
     * @param realizedGains net realized gains this year; nothing is owed on zero or less
     * @param harvestedLoss losses being harvested, as a positive number; only up to the gains counts
     */
    static List<Line> estimate(BigDecimal realizedGains, BigDecimal harvestedLoss) {
        return RATES.stream().map(rate -> line(realizedGains, harvestedLoss, rate)).toList();
    }

    /** The same estimate at one rate. */
    static Line line(BigDecimal realizedGains, BigDecimal harvestedLoss, Rate rate) {
        BigDecimal gains = atLeastZero(realizedGains);
        BigDecimal remaining = gains.subtract(atLeastZero(harvestedLoss).min(gains));
        BigDecimal without = tax(gains, rate);
        BigDecimal with = tax(remaining, rate);
        return new Line(rate, without, with, Monetary.round(without.subtract(with)));
    }

    private static BigDecimal tax(BigDecimal amount, Rate rate) {
        return Monetary.round(amount.multiply(BigDecimal.valueOf(rate.percent())).movePointLeft(2));
    }

    private static BigDecimal atLeastZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value.max(BigDecimal.ZERO);
    }
}
