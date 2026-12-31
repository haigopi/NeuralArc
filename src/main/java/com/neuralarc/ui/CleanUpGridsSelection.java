package com.neuralarc.ui;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The one grid clean-up, replacing five overlapping actions.
 *
 * <p>The old menu had Remove All Closed Positions, Remove Inactive List, Clean All Expired, Clean Pending
 * and Cancelled Rows and Clean Invalid Strategies. Their definitions overlapped (a completed row matched
 * two of them), they archived in some places and deleted in others, and none of them claimed a row that
 * is still "active" in name but holds nothing and has no order - which is exactly the kind of row that
 * was left stranded on the grid. Every row now falls into at most one of three kinds, decided in a fixed
 * order, so what a tick will touch is always the number shown beside it.
 */
final class CleanUpGridsSelection {
    enum Kind {
        /** Never reached the broker, or its record is invalid: nothing worth keeping, so it is deleted. */
        NEVER_PLACED("Rows that never reached the broker (delete)",
                "Pending recommendations that were never placed, rows you cancelled yourself, and invalid records."
                        + " They hold no shares and have no fills, so they are permanently deleted locally.",
                true),
        /** The trade is over: archived, with every fill kept in Trade History. */
        FINISHED("Finished trades (archive)",
                "Completed, stopped, failed and expired strategies that hold nothing. Archived out of the grids;"
                        + " every fill stays in Trade History.",
                false),
        /** Recorded as holding shares, but the broker holds none and no order is working. */
        NOTHING_HELD("Rows holding nothing at the broker (delete)",
                "Still active in name, recorded as bought, but no shares are held and no order is working - the"
                        + " \"No shares held at the broker\" rows. Permanently deleted, including their fills in Trade History"
                        + " and realized P&L. If the broker ever shows a position again it is picked up as a new row.",
                true);

        private final String label;
        private final String description;
        private final boolean deletes;

        Kind(String label, String description, boolean deletes) {
            this.label = label;
            this.description = description;
            this.deletes = deletes;
        }

        String label() {
            return label;
        }

        String description() {
            return description;
        }

        /** Deleting cannot be undone; archiving keeps the history. Deleting kinds start unticked. */
        boolean deletes() {
            return deletes;
        }
    }

    private CleanUpGridsSelection() {
    }

    /**
     * The one kind a row belongs to, or empty when it is not clutter. The order matters: a row that never
     * reached the broker is deleted even if it also looks finished, and a finished row is archived even if
     * it also holds nothing.
     */
    static Optional<Kind> classify(ManagedStrategy entry) {
        if (entry == null || entry.strategy == null) {
            return Optional.empty();
        }
        if (PortfolioActionMatchers.isCleanableGridRow(entry) || PortfolioActionMatchers.isInvalidLocalRecord(entry)) {
            return Optional.of(Kind.NEVER_PLACED);
        }
        if (PortfolioActionMatchers.isFinishedAndEmpty(entry)) {
            return Optional.of(Kind.FINISHED);
        }
        if (PortfolioActionMatchers.isHoldingNothing(entry)) {
            return Optional.of(Kind.NOTHING_HELD);
        }
        return Optional.empty();
    }

    /** Each row once, grouped by kind, in the order of {@link Kind}. */
    static Map<Kind, List<ManagedStrategy>> group(List<ManagedStrategy> entries) {
        Map<Kind, List<ManagedStrategy>> byKind = new EnumMap<>(Kind.class);
        for (Kind kind : Kind.values()) {
            byKind.put(kind, new java.util.ArrayList<>());
        }
        if (entries != null) {
            for (ManagedStrategy entry : entries) {
                classify(entry).ifPresent(kind -> byKind.get(kind).add(entry));
            }
        }
        return byKind;
    }

    static Map<Kind, Integer> counts(Map<Kind, List<ManagedStrategy>> byKind) {
        Map<Kind, Integer> counts = new EnumMap<>(Kind.class);
        byKind.forEach((kind, rows) -> counts.put(kind, rows.size()));
        return counts;
    }

    static Set<Kind> available(Map<Kind, Integer> counts) {
        Set<Kind> available = EnumSet.noneOf(Kind.class);
        for (Kind kind : Kind.values()) {
            if (counts != null && counts.getOrDefault(kind, 0) > 0) {
                available.add(kind);
            }
        }
        return available;
    }

    /** Drops ticks for kinds with nothing in them, so a stale tick cannot select an empty set. */
    static Set<Kind> effective(Set<Kind> ticked, Map<Kind, Integer> counts) {
        Set<Kind> result = EnumSet.noneOf(Kind.class);
        if (ticked != null) {
            result.addAll(ticked);
        }
        result.retainAll(available(counts));
        return result;
    }
}
