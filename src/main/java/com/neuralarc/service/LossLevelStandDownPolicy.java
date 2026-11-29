package com.neuralarc.service;

import com.neuralarc.model.FundsPolicySettings;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * When a resting Buy Limit 1 should be cancelled because the stock is running away from it, and when it
 * should be put back.
 *
 * <p>A loss-level buy rests below the entry price to average down if the stock falls. While the stock
 * is climbing well above its cost that order cannot fill, yet it holds cash that another position's
 * buy could be using. So it is cancelled once the price is clearly trending up, and placed again if the
 * price falls back - with a gap between the two thresholds so a price hovering near one of them does
 * not cancel and re-place the order over and over.
 *
 * <p>With the default bands: stand down at or above {@code max(level + 8%, average cost + 2%)}, re-arm
 * at or below {@code max(level + 4%, average cost - 1%)}. The bands come from the operator's settings
 * and are widened for a volatile stock (see {@link VolatilityScale}). Pure, so it can be tested without
 * a broker.
 */
final class LossLevelStandDownPolicy {
    enum Action { NONE, STAND_DOWN, REARM, STAY_STOOD_DOWN }

    record Decision(Action action, String reason, BigDecimal threshold) {
    }

    /** The four bands as price multipliers: 1.08 means 8% over. */
    record Bands(BigDecimal aboveLevel, BigDecimal aboveCost, BigDecimal rearmAboveLevel, BigDecimal rearmBelowCost) {
        static final Bands DEFAULT = from(FundsPolicySettings.defaults(), BigDecimal.ONE);

        /** @param volatility how many times wider than the base bands to go; 1 keeps them as set */
        static Bands from(FundsPolicySettings settings, BigDecimal volatility) {
            BigDecimal scale = volatility == null || volatility.compareTo(BigDecimal.ONE) < 0 ? BigDecimal.ONE : volatility;
            return new Bands(
                    over(settings.standDownAboveLevelPercent(), scale),
                    over(settings.standDownAboveCostPercent(), scale),
                    over(settings.rearmAboveLevelPercent(), scale),
                    BigDecimal.ONE.subtract(percent(settings.rearmBelowCostPercent(), scale)).max(new BigDecimal("0.50")));
        }

        private static BigDecimal over(int percent, BigDecimal scale) {
            return BigDecimal.ONE.add(percent(percent, scale));
        }

        private static BigDecimal percent(int percent, BigDecimal scale) {
            return BigDecimal.valueOf(percent).multiply(scale).movePointLeft(2);
        }
    }

    private LossLevelStandDownPolicy() {
    }

    static BigDecimal standDownPrice(BigDecimal levelPrice, BigDecimal avgCost) {
        return standDownPrice(levelPrice, avgCost, Bands.DEFAULT);
    }

    static BigDecimal standDownPrice(BigDecimal levelPrice, BigDecimal avgCost, Bands bands) {
        return levelPrice.multiply(bands.aboveLevel()).max(avgCost.multiply(bands.aboveCost()))
                .setScale(2, RoundingMode.HALF_UP);
    }

    static BigDecimal rearmPrice(BigDecimal levelPrice, BigDecimal avgCost) {
        return rearmPrice(levelPrice, avgCost, Bands.DEFAULT);
    }

    static BigDecimal rearmPrice(BigDecimal levelPrice, BigDecimal avgCost, Bands bands) {
        return levelPrice.multiply(bands.rearmAboveLevel()).max(avgCost.multiply(bands.rearmBelowCost()))
                .setScale(2, RoundingMode.HALF_UP);
    }

    static Decision whileWorking(BigDecimal levelPrice, int levelQuantity, BigDecimal avgCost, BigDecimal latestPrice) {
        return whileWorking(levelPrice, levelQuantity, avgCost, latestPrice, Bands.DEFAULT);
    }

    /** The level's order is resting at the broker: should it be cancelled? */
    static Decision whileWorking(BigDecimal levelPrice, int levelQuantity, BigDecimal avgCost, BigDecimal latestPrice, Bands bands) {
        if (!usable(levelPrice) || !usable(avgCost) || !usable(latestPrice)) {
            return new Decision(Action.NONE, "", BigDecimal.ZERO);
        }
        BigDecimal threshold = standDownPrice(levelPrice, avgCost, bands);
        if (latestPrice.compareTo(threshold) < 0) {
            return new Decision(Action.NONE, "", threshold);
        }
        BigDecimal freed = levelPrice.multiply(BigDecimal.valueOf(levelQuantity)).setScale(2, RoundingMode.HALF_UP);
        return new Decision(Action.STAND_DOWN,
                "Buy Limit 1 (" + levelQuantity + " @ $" + plain(levelPrice) + ", $" + plain(freed)
                        + ") cancelled to free its funds: price $" + plain(latestPrice)
                        + " is trending up, at or above $" + plain(threshold)
                        + " (the higher of " + pct(bands.aboveLevel()) + " over the level and " + pct(bands.aboveCost())
                        + " over average cost $" + plain(avgCost)
                        + "). It is placed again if the price falls to $" + plain(rearmPrice(levelPrice, avgCost, bands)) + " or lower.",
                threshold);
    }

    static Decision whileStoodDown(BigDecimal levelPrice, BigDecimal avgCost, BigDecimal latestPrice) {
        return whileStoodDown(levelPrice, avgCost, latestPrice, Bands.DEFAULT);
    }

    /** The level was stood down and nothing is resting: put it back yet? */
    static Decision whileStoodDown(BigDecimal levelPrice, BigDecimal avgCost, BigDecimal latestPrice, Bands bands) {
        if (!usable(levelPrice) || !usable(latestPrice)) {
            return new Decision(Action.STAY_STOOD_DOWN, "", BigDecimal.ZERO);
        }
        BigDecimal cost = usable(avgCost) ? avgCost : levelPrice;
        BigDecimal threshold = rearmPrice(levelPrice, cost, bands);
        if (latestPrice.compareTo(threshold) <= 0) {
            return new Decision(Action.REARM,
                    "Buy Limit 1 re-armed: price $" + plain(latestPrice) + " fell back to or below $" + plain(threshold)
                            + " (the higher of " + pct(bands.rearmAboveLevel()) + " over the level $" + plain(levelPrice)
                            + " and " + pct(BigDecimal.ONE.add(BigDecimal.ONE).subtract(bands.rearmBelowCost()))
                            + " under average cost $" + plain(cost) + "), so the loss-level buy is placed again.",
                    threshold);
        }
        return new Decision(Action.STAY_STOOD_DOWN,
                "Buy Limit 1 stood down while the price is trending up: price $" + plain(latestPrice)
                        + " is above the re-arm threshold $" + plain(threshold) + ".",
                threshold);
    }

    private static boolean usable(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private static String plain(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** 1.08 -> "8%", 1.125 -> "12.5%". */
    private static String pct(BigDecimal multiplier) {
        return multiplier.subtract(BigDecimal.ONE).movePointRight(2).setScale(1, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString() + "%";
    }
}
