package com.neuralarc.ui;

import com.neuralarc.analytics.HoldConviction;
import com.neuralarc.util.Monetary;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Chooses which losing positions to sell so their losses offset this year's realized gains, and
 * stops there, preferring to sell the stocks least worth holding.
 *
 * <p>The target is the net realized gain so far this year: losses beyond it do nothing for those gains,
 * so the plan never recommends more than the target. The operator may still tick more in the prompt.
 *
 * <p>Which losers fill it is decided by {@link HoldConviction}: a loser judged high conviction (a
 * strong stock in a long-term uptrend that is only down from where it was bought) is kept, since
 * selling it gives up a likely recovery for a tax saving that a weaker loser can provide just as well.
 * The rest are taken lowest conviction first, deepest loss breaking ties. A loser too big for what is
 * left of the target is skipped and later ones are still considered, so the total can approach the
 * target without crossing it. Losses under {@link #MIN_LOSS} are never recommended, but they are still
 * listed so the operator sees every losing position and can tick them.
 * Without an assessment for a symbol it ranks as neutral, so the plan falls back to deepest loss first.
 */
final class LossHarvestPlanner {
    /** Smallest loss, in dollars, the plan recommends selling on its own. */
    static final BigDecimal MIN_LOSS = new BigDecimal("25.00");

    private LossHarvestPlanner() {
    }

    enum Action {
        SELL("Sell"),
        KEEP("Keep"),
        TOO_BIG("Not needed"),
        SMALL("Small"),
        HARVEST_PENDING("Pending Loss Harvest Fill"),
        SELL_PENDING("Sell Working");

        private final String label;

        Action(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    /** What the plan does with one losing position, and why. */
    record Decision(
            ThresholdSellCandidates.Candidate candidate,
            HoldConviction.Assessment conviction,
            Action action,
            String reason
    ) {
        BigDecimal loss() {
            return candidate.unrealizedPnl().negate();
        }
    }

    /**
     * @param target        net realized gains to offset (never negative)
     * @param sales         the losers to sell, in the order they were chosen
     * @param harvested     total loss the sales realize, as a positive number, never above {@code target}
     * @param skippedLosers losing positions left alone because they exceed what is left of the target
     * @param decisions     every loser: sales first, then the kept ones, the ones not needed and the small ones
     * @param rationale     a plain-language account of how the sales were chosen
     */
    record Plan(
            BigDecimal target,
            List<ThresholdSellCandidates.Candidate> sales,
            BigDecimal harvested,
            int skippedLosers,
            List<Decision> decisions,
            String rationale
    ) {
        Plan {
            sales = List.copyOf(sales);
            decisions = List.copyOf(decisions);
        }

        BigDecimal remaining() {
            return Monetary.round(target.subtract(harvested));
        }

        boolean isEmpty() {
            return sales.isEmpty();
        }

        List<Decision> kept() {
            return decisions.stream().filter(decision -> decision.action() == Action.KEEP).toList();
        }
    }

    /** The plan without conviction data: deepest loss first. */
    static Plan plan(BigDecimal realizedGainsYearToDate, List<ThresholdSellCandidates.Candidate> candidates) {
        return plan(realizedGainsYearToDate, candidates, Map.of());
    }

    /** @param convictions assessments by upper-case symbol; a missing symbol ranks as neutral */
    static Plan plan(
            BigDecimal realizedGainsYearToDate,
            List<ThresholdSellCandidates.Candidate> candidates,
            Map<String, HoldConviction.Assessment> convictions
    ) {
        return build(realizedGainsYearToDate, candidates, convictions, true);
    }

    /**
     * The plan again, restricted to {@code chosenIds}, for the moment the operator clicks Proceed:
     * prices may have moved since the prompt opened, so what was inside the target may no longer be.
     * A high-conviction loser the operator ticked is honoured: ticking it is the operator overruling
     * the recommendation. The gains cap still applies.
     */
    static Plan replanChosen(
            BigDecimal realizedGainsYearToDate,
            List<ThresholdSellCandidates.Candidate> candidates,
            Set<String> chosenIds,
            Map<String, HoldConviction.Assessment> convictions
    ) {
        List<ThresholdSellCandidates.Candidate> chosen = candidates == null
                ? List.of()
                : candidates.stream().filter(candidate -> chosenIds.contains(candidate.strategyId())).toList();
        return build(realizedGainsYearToDate, chosen, convictions, false);
    }

    /** Symbols of the losers big enough to matter: the ones worth analysing before planning. */
    static List<String> losingSymbols(List<ThresholdSellCandidates.Candidate> candidates) {
        return losers(candidates).stream()
                .filter(candidate -> !isSmall(candidate))
                .map(candidate -> key(candidate.symbol())).distinct().toList();
    }

    private static Plan build(
            BigDecimal realizedGainsYearToDate,
            List<ThresholdSellCandidates.Candidate> candidates,
            Map<String, HoldConviction.Assessment> convictions,
            boolean keepHighConviction
    ) {
        BigDecimal target = realizedGainsYearToDate == null || realizedGainsYearToDate.signum() <= 0
                ? Monetary.zero()
                : Monetary.round(realizedGainsYearToDate);
        Map<String, HoldConviction.Assessment> known = convictions == null ? Map.of() : convictions;

        List<Decision> kept = new ArrayList<>();
        List<ThresholdSellCandidates.Candidate> pool = new ArrayList<>();
        List<Decision> small = new ArrayList<>();
        List<Decision> waiting = new ArrayList<>();
        BigDecimal waitingLoss = BigDecimal.ZERO;
        for (ThresholdSellCandidates.Candidate loser : losers(candidates)) {
            HoldConviction.Assessment conviction = conviction(known, loser.symbol());
            // Already being sold: not recommended again, but listed so it can be cancelled and re-sent.
            if (keepHighConviction && ThresholdSellCandidates.isSellWaiting(loser.entry())) {
                boolean harvest = loser.entry().cachedPendingLimitSell().lossHarvest();
                waiting.add(new Decision(loser, conviction, harvest ? Action.HARVEST_PENDING : Action.SELL_PENDING,
                        "A sell is already waiting to fill. Tick it to cancel that order and sell again; "
                                + "choose market sell to get it filled now."));
                waitingLoss = waitingLoss.add(loser.unrealizedPnl().negate());
                continue;
            }
            // Only a recommendation skips small losses; one the operator ticked is sold like any other.
            if (keepHighConviction && isSmall(loser)) {
                small.add(new Decision(loser, conviction, Action.SMALL, "Not recommended: its $"
                        + money(loser.unrealizedPnl().negate()) + " loss saves very little tax. "
                        + "Tick it to sell it anyway."));
            } else if (keepHighConviction && conviction.isHigh()) {
                kept.add(new Decision(loser, conviction, Action.KEEP, "Keep: high conviction (" + conviction.score()
                        + "/100), so holding it for a recovery is worth more than its tax loss. "
                        + conviction.summary() + "."));
            } else {
                pool.add(loser);
            }
        }
        pool.sort(Comparator
                .comparingInt((ThresholdSellCandidates.Candidate loser) -> conviction(known, loser.symbol()).score())
                .thenComparing(ThresholdSellCandidates.Candidate::unrealizedPnl)
                .thenComparing(ThresholdSellCandidates.Candidate::symbol));

        BigDecimal harvested = BigDecimal.ZERO;
        List<ThresholdSellCandidates.Candidate> sales = new ArrayList<>();
        List<Decision> sold = new ArrayList<>();
        List<Decision> tooBig = new ArrayList<>();
        // Losses already on their way count against the gains, so new sales do not over-harvest.
        BigDecimal open = target.subtract(waitingLoss).max(BigDecimal.ZERO);
        for (ThresholdSellCandidates.Candidate loser : pool) {
            HoldConviction.Assessment conviction = conviction(known, loser.symbol());
            BigDecimal loss = loser.unrealizedPnl().negate();
            if (harvested.add(loss).compareTo(open) <= 0) {
                sales.add(loser);
                harvested = harvested.add(loss);
                sold.add(new Decision(loser, conviction, Action.SELL, sellReason(conviction, sold.size() + 1)));
            } else {
                tooBig.add(new Decision(loser, conviction, Action.TOO_BIG, "Not sold: its $" + money(loss)
                        + " loss is more than the $" + money(open.subtract(harvested))
                        + " of gains left to offset. Tick it to sell it anyway. "
                        + describe(conviction)));
            }
        }
        List<Decision> decisions = new ArrayList<>(waiting);
        decisions.addAll(sold);
        decisions.addAll(kept);
        decisions.addAll(tooBig);
        decisions.addAll(small);
        return new Plan(target, sales, Monetary.round(harvested), tooBig.size(), decisions,
                rationale(target, Monetary.round(harvested), sold, kept, tooBig, small.size())
                        + waitingNote(waiting.size(), waitingLoss));
    }

    private static String waitingNote(int count, BigDecimal loss) {
        return count == 0 ? "" : " " + count + (count == 1 ? " sell is" : " sells are") + " already waiting to fill ($"
                + money(loss) + " of losses), listed unticked.";
    }

    private static List<ThresholdSellCandidates.Candidate> losers(List<ThresholdSellCandidates.Candidate> candidates) {
        return candidates == null
                ? List.of()
                : candidates.stream().filter(candidate -> candidate.unrealizedPnl().signum() < 0).toList();
    }

    private static boolean isSmall(ThresholdSellCandidates.Candidate loser) {
        return loser.unrealizedPnl().negate().compareTo(MIN_LOSS) < 0;
    }

    private static HoldConviction.Assessment conviction(Map<String, HoldConviction.Assessment> known, String symbol) {
        HoldConviction.Assessment found = known.get(key(symbol));
        return found != null ? found : HoldConviction.Assessment.unknown(key(symbol),
                "Not analysed, so it was ranked by the size of its loss.");
    }

    private static String sellReason(HoldConviction.Assessment conviction, int rank) {
        String lead = switch (conviction.level()) {
            case LOW -> "Sell: low conviction (" + conviction.score() + "/100), one of the weakest of your losers. ";
            case MEDIUM -> "Sell: middling conviction (" + conviction.score() + "/100), weaker than the losers being kept. ";
            case HIGH -> "Sell (your choice): high conviction (" + conviction.score() + "/100), ticked to harvest anyway. ";
            case UNKNOWN -> "Sell: no conviction reading, so it was ranked by its loss. ";
        };
        return lead + (conviction.level() == HoldConviction.Level.UNKNOWN
                ? conviction.summary()
                : conviction.summary() + ".") + (rank == 1 ? " Picked first." : "");
    }

    private static String describe(HoldConviction.Assessment conviction) {
        return conviction.level() == HoldConviction.Level.UNKNOWN
                ? conviction.summary()
                : conviction.level().label() + " conviction (" + conviction.score() + "/100): " + conviction.summary() + ".";
    }

    private static String rationale(BigDecimal target, BigDecimal harvested, List<Decision> sold,
                                    List<Decision> kept, List<Decision> tooBig, int small) {
        int losers = sold.size() + kept.size() + tooBig.size() + small;
        if (losers == 0) {
            return "No open position has a loss worth harvesting.";
        }
        if (target.signum() <= 0) {
            return "There are no net realized gains this year to offset, so nothing is worth selling for tax.";
        }
        StringBuilder text = new StringBuilder("Each losing stock was scored 0 to 100 from its last year of prices: ")
                .append("long-term trend, momentum, distance from its high, volatility and buying pressure. ");
        if (sold.isEmpty()) {
            text.append("None of your ").append(losers).append(" losers is worth selling now");
        } else {
            text.append("Selling the ").append(sold.size()).append(sold.size() == 1 ? " weakest loser (" : " weakest losers (")
                    .append(symbols(sold)).append(") books $").append(money(harvested)).append(" of the $")
                    .append(money(target)).append(" in gains");
        }
        if (!kept.isEmpty()) {
            text.append(sold.isEmpty() ? ": " : ", and ").append("keeps ").append(symbols(kept))
                    .append(kept.size() == 1 ? ", which scores" : ", which score")
                    .append(" high enough that holding for a recovery is worth more than the tax loss");
        }
        if (!tooBig.isEmpty()) {
            text.append(". ").append(symbols(tooBig)).append(tooBig.size() == 1 ? " is" : " are")
                    .append(" left alone because selling would go past your gains");
        }
        if (small > 0) {
            text.append(". ").append(small).append(small == 1 ? " loss" : " losses").append(" under $")
                    .append(MIN_LOSS.stripTrailingZeros().toPlainString())
                    .append(small == 1 ? " is" : " are").append(" listed unticked");
        }
        return text.append('.').toString();
    }

    private static String symbols(List<Decision> decisions) {
        return String.join(", ", decisions.stream().map(decision -> decision.candidate().symbol()).toList());
    }

    private static String money(BigDecimal value) {
        return Monetary.round(value).toPlainString();
    }

    static String key(String symbol) {
        return symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
    }
}
