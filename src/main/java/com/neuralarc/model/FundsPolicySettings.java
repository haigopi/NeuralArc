package com.neuralarc.model;

/**
 * How NeuralArc shares limited buying power between buys, and when it cancels a resting loss-level buy
 * that cannot fill. Applies to every strategy.
 *
 * <p>The four percentages are the base bands; with volatility scaling on, a stock that swings more than
 * usual gets proportionally wider bands, so a normal day's move does not cancel and re-place an order.
 * Values are clamped so the re-arm price always stays below the stand-down price.
 *
 * @param standDownEnabled cancel a resting Buy Limit 1 while the stock trends up and another buy needs the funds
 * @param volatilityScaling widen the bands for stocks whose recent daily range is larger than typical
 * @param prioritizeWaitingBuys when several buys wait for funds, the one closest to filling is funded first
 * @param standDownAboveCostPercent stand down at this much over average cost (or the level band, whichever is higher)
 * @param standDownAboveLevelPercent stand down at this much over the level price
 * @param rearmAboveLevelPercent place it again at or below this much over the level price
 * @param rearmBelowCostPercent place it again at or below this much under average cost
 * @param fundsWaitAlertMinutes email when a buy has waited this long for funds; 0 turns the alert off
 */
public record FundsPolicySettings(
        boolean standDownEnabled,
        boolean volatilityScaling,
        boolean prioritizeWaitingBuys,
        int standDownAboveCostPercent,
        int standDownAboveLevelPercent,
        int rearmAboveLevelPercent,
        int rearmBelowCostPercent,
        int fundsWaitAlertMinutes
) {
    public static final int MAX_PERCENT = 50;
    public static final int MAX_ALERT_MINUTES = 24 * 60;

    public FundsPolicySettings {
        standDownAboveCostPercent = clamp(standDownAboveCostPercent, 1, MAX_PERCENT);
        standDownAboveLevelPercent = clamp(standDownAboveLevelPercent, 2, MAX_PERCENT);
        // Below the stand-down band, so the two can never cross and make the order flap.
        rearmAboveLevelPercent = clamp(rearmAboveLevelPercent, 1, standDownAboveLevelPercent - 1);
        rearmBelowCostPercent = clamp(rearmBelowCostPercent, 0, MAX_PERCENT);
        fundsWaitAlertMinutes = clamp(fundsWaitAlertMinutes, 0, MAX_ALERT_MINUTES);
    }

    public static FundsPolicySettings defaults() {
        return new FundsPolicySettings(true, true, true, 2, 8, 4, 1, 30);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
