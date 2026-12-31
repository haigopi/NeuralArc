package com.neuralarc.ui;

import com.neuralarc.model.SellSubmissionType;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** What the operator confirmed in the loss-harvest prompt: how to sell and exactly which rows. */
record LossHarvestSelection(SellSubmissionType submissionType, Set<String> strategyIds, boolean pastGains) {
    /** A selection held to the realized gains. {@code pastGains} means the operator ticked beyond them. */
    LossHarvestSelection(SellSubmissionType submissionType, Set<String> strategyIds) {
        this(submissionType, strategyIds, false);
    }


    LossHarvestSelection {
        strategyIds = strategyIds == null ? Set.of() : Set.copyOf(strategyIds);
    }

    /** The ticked rows that are still sellable: the prompt can sit open while the broker moves on. */
    List<ManagedStrategy> selectedFrom(List<ManagedStrategy> scope, Predicate<ManagedStrategy> stillSellable) {
        return scope.stream()
                .filter(entry -> strategyIds.contains(entry.strategy.id()))
                .filter(stillSellable)
                .toList();
    }
}
