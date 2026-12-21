package com.neuralarc.ui;

import com.neuralarc.util.Monetary;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Chooses which losing positions to sell so their losses offset this year's realized gains, and
 * stops there.
 *
 * <p>The target is the net realized gain so far this year: selling losers beyond it would not
 * lower the tax bill any further, it would only close positions for nothing. So the plan never
 * harvests more than the target. Largest losses are taken first (the most offset per sell); a loser
 * too big for what is left is skipped and smaller ones are still considered, so the total can
 * approach the target without crossing it. Losses under {@link #MIN_LOSS} are ignored: they are
 * not worth a sell order.
 */
final class LossHarvestPlanner {
    /** Smallest loss, in dollars, worth harvesting. */
    static final BigDecimal MIN_LOSS = new BigDecimal("25.00");

    private LossHarvestPlanner() {
    }

    /**
     * @param target        net realized gains to offset (never negative)
     * @param sales         the losers to sell, deepest loss first
     * @param harvested     total loss the sales realize, as a positive number, never above {@code target}
     * @param skippedLosers losing positions left alone because they exceed what is left of the target
     */
    record Plan(
            BigDecimal target,
            List<ThresholdSellCandidates.Candidate> sales,
            BigDecimal harvested,
            int skippedLosers
    ) {
        BigDecimal remaining() {
            return Monetary.round(target.subtract(harvested));
        }

        boolean isEmpty() {
            return sales.isEmpty();
        }
    }

    static Plan plan(BigDecimal realizedGainsYearToDate, List<ThresholdSellCandidates.Candidate> candidates) {
        BigDecimal target = realizedGainsYearToDate == null || realizedGainsYearToDate.signum() <= 0
                ? Monetary.zero()
                : Monetary.round(realizedGainsYearToDate);
        List<ThresholdSellCandidates.Candidate> losers = candidates == null
                ? List.of()
                : candidates.stream()
                        .filter(candidate -> candidate.unrealizedPnl().negate().compareTo(MIN_LOSS) >= 0)
                        .sorted(Comparator.comparing(ThresholdSellCandidates.Candidate::unrealizedPnl)
                                .thenComparing(ThresholdSellCandidates.Candidate::symbol))
                        .toList();

        BigDecimal harvested = BigDecimal.ZERO;
        int skipped = 0;
        List<ThresholdSellCandidates.Candidate> sales = new ArrayList<>();
        for (ThresholdSellCandidates.Candidate loser : losers) {
            BigDecimal loss = loser.unrealizedPnl().negate();
            if (harvested.add(loss).compareTo(target) <= 0) {
                sales.add(loser);
                harvested = harvested.add(loss);
            } else {
                skipped++;
            }
        }
        return new Plan(target, List.copyOf(sales), Monetary.round(harvested), skipped);
    }

    /**
     * The plan again, restricted to {@code chosenIds}, for the moment the operator clicks Proceed:
     * prices may have moved since the prompt opened, so what was inside the target may no longer be.
     */
    static Plan replanChosen(
            BigDecimal realizedGainsYearToDate,
            List<ThresholdSellCandidates.Candidate> candidates,
            Set<String> chosenIds
    ) {
        return plan(realizedGainsYearToDate, candidates == null
                ? List.of()
                : candidates.stream().filter(candidate -> chosenIds.contains(candidate.strategyId())).toList());
    }
}
