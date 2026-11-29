package com.neuralarc.service;

import com.neuralarc.model.MarketBar;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * How much wider than usual a stock's stand-down bands should be, from its recent daily range.
 *
 * <p>A fixed 8% band is generous for a calm blue chip and tight for a stock that routinely moves 10% in
 * a day, where it would cancel and re-place an order on ordinary noise. The multiplier is the stock's
 * average daily range (high minus low, over close) relative to a typical 3%, never below 1 (a calm
 * stock keeps the base bands) and capped at 3.
 */
final class VolatilityScale {
    static final BigDecimal TYPICAL_DAILY_RANGE = new BigDecimal("0.03");
    static final BigDecimal MAX_MULTIPLIER = new BigDecimal("3");
    static final int LOOKBACK_BARS = 14;

    private VolatilityScale() {
    }

    static BigDecimal multiplier(List<MarketBar> bars) {
        if (bars == null || bars.isEmpty()) {
            return BigDecimal.ONE;
        }
        int from = Math.max(0, bars.size() - LOOKBACK_BARS);
        BigDecimal sum = BigDecimal.ZERO;
        int counted = 0;
        for (MarketBar bar : bars.subList(from, bars.size())) {
            if (bar == null || bar.close() == null || bar.high() == null || bar.low() == null
                    || bar.close().signum() <= 0 || bar.high().compareTo(bar.low()) < 0) {
                continue;
            }
            sum = sum.add(bar.high().subtract(bar.low()).divide(bar.close(), 6, RoundingMode.HALF_UP));
            counted++;
        }
        if (counted == 0) {
            return BigDecimal.ONE;
        }
        BigDecimal averageRange = sum.divide(BigDecimal.valueOf(counted), 6, RoundingMode.HALF_UP);
        BigDecimal scale = averageRange.divide(TYPICAL_DAILY_RANGE, 2, RoundingMode.HALF_UP);
        return scale.max(BigDecimal.ONE).min(MAX_MULTIPLIER);
    }
}
