package com.neuralarc.ui;

import com.neuralarc.model.ProfitControlMode;
import com.neuralarc.model.ThresholdType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Says what a Profit Activation threshold actually means in prices, and flags values that are probably
 * not what was intended, before the strategy is saved.
 *
 * <p>The Threshold Value is not a price. It is added to the average entry price: a fixed amount is dollars
 * of profit per share, a percentage is a share of the entry price. So a "3.06" next to a "4.56" base buy
 * arms at $7.62, a 67% gain, which reads like a typo to anyone who took it for a price below the entry.
 * Showing the resulting price next to the field makes the meaning unmistakable, and unusual gains ask for
 * a confirmation instead of being saved silently.
 */
final class ProfitActivationCheck {
    /** Above this gain the threshold arms rarely enough to be worth confirming. */
    static final BigDecimal UNUSUALLY_HIGH_GAIN_PERCENT = new BigDecimal("50");
    /** Below this gain it arms on ordinary noise. */
    static final BigDecimal UNUSUALLY_LOW_GAIN_PERCENT = new BigDecimal("0.5");

    record Result(String preview, List<String> warnings) {
        static final Result NONE = new Result("", List.of());

        boolean hasWarnings() {
            return !warnings.isEmpty();
        }
    }

    private ProfitActivationCheck() {
    }

    static Result check(ProfitControlMode mode, ThresholdType type, BigDecimal value, BigDecimal basePrice) {
        boolean usesActivation = mode == ProfitControlMode.AUTOMATIC_STOP_SELL || mode == ProfitControlMode.PROFIT_HOLD;
        if (!usesActivation || value == null || value.signum() <= 0 || basePrice == null || basePrice.signum() <= 0) {
            return Result.NONE;
        }
        boolean percentage = type == ThresholdType.PERCENTAGE;
        BigDecimal profitPerShare = percentage
                ? basePrice.multiply(value).movePointLeft(2)
                : value;
        BigDecimal armsAt = basePrice.add(profitPerShare).setScale(2, RoundingMode.HALF_UP);
        BigDecimal gainPercent = profitPerShare.multiply(new BigDecimal("100"))
                .divide(basePrice, 1, RoundingMode.HALF_UP);

        String how = percentage
                ? "your $" + money(basePrice) + " entry plus " + plain(value) + "%"
                : "your $" + money(basePrice) + " entry plus $" + money(value) + " profit per share";
        String preview = "Arms when the price reaches $" + money(armsAt) + ": " + how + " (+" + plain(gainPercent) + "%).";

        List<String> warnings = new ArrayList<>();
        if (gainPercent.compareTo(UNUSUALLY_HIGH_GAIN_PERCENT) > 0) {
            warnings.add("This arms only after a " + plain(gainPercent) + "% gain, at $" + money(armsAt)
                    + (gainPercent.compareTo(new BigDecimal("100")) >= 0 ? ", more than double your entry" : "")
                    + ". Until then no profit protection is active. The Threshold Value is "
                    + (percentage ? "a percentage of" : "a profit amount per share added to")
                    + " the average entry price, not a price itself.");
        }
        if (gainPercent.compareTo(UNUSUALLY_LOW_GAIN_PERCENT) < 0) {
            warnings.add("This arms at $" + money(armsAt) + ", only " + plain(gainPercent)
                    + "% above your entry, so it will arm on ordinary price noise.");
        }
        return new Result(preview, List.copyOf(warnings));
    }

    private static String money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
