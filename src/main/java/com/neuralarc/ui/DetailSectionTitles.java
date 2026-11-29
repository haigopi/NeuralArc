package com.neuralarc.ui;

import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Headings and summary text for the Position and Rules Triggered sections under the grid.
 *
 * <p>The position's symbol is part of each section heading, so the sections can be matched to a row even
 * when that row has scrolled out of view, and the text below them does not have to repeat it.
 */
final class DetailSectionTitles {
    static final String POSITION = "Position";
    static final String RULES = "Rules Triggered";

    private DetailSectionTitles() {
    }

    static String position(String symbol) {
        return withSymbol(POSITION, symbol);
    }

    static String rules(String symbol) {
        return withSymbol(RULES, symbol);
    }

    private static String withSymbol(String base, String symbol) {
        return symbol == null || symbol.isBlank() ? base : base + " - " + symbol.trim().toUpperCase();
    }

    static String waitingFill(String orderStatus, BigDecimal lastPrice) {
        String price = lastPrice != null && lastPrice.signum() > 0 ? lastPrice.toPlainString() : "-";
        return "Waiting Fill — order submitted to Alpaca (status: " + orderStatus + ", Stock Price=" + price + ")";
    }

    static String figures(int shares, BigDecimal lastPrice, BigDecimal averageCost, BigDecimal marketValue,
                          BigDecimal invested, BigDecimal realized, BigDecimal unrealized) {
        return String.format("Shares=%d | Stock Price=%s | Avg Cost=%s | MarketValue=%s | Invested=%s | Realized=%s | Unrealized=%s",
                shares, lastPrice.toPlainString(), averageCost, marketValue, invested, realized, unrealized);
    }

    static final String BROKER_NOT_CONNECTED = "Position data available when broker is connected.";

    private static final int MAX_OTHERS_SHOWN = 3;

    /**
     * Which strategy this position belongs to, and which other strategies hold the same symbol. A symbol
     * can be bought by several strategies at once; each shows its own row, so without this nothing says
     * that two rows are really the same stock or which strategy a fill came from.
     *
     * @param workspaceName looks up a workspace's display name from its id; may return null
     */
    static String strategyNote(Strategy selected, List<Strategy> all, Function<String, String> workspaceName) {
        if (selected == null) {
            return "";
        }
        String workspace = workspaceName == null ? null : workspaceName.apply(selected.workspaceId());
        StringBuilder note = new StringBuilder("Strategy: ").append(selected.name());
        if (workspace != null && !workspace.isBlank()) {
            note.append(" (").append(workspace).append(')');
        }
        List<String> others = new ArrayList<>();
        if (all != null) {
            for (Strategy other : all) {
                if (other == null || other.id().equals(selected.id()) || other.status() == StrategyStatus.ARCHIVED
                        || other.mode() != selected.mode() || other.symbol() == null
                        || !other.symbol().equalsIgnoreCase(selected.symbol())) {
                    continue;
                }
                others.add(other.name() + " [" + other.status().name() + "]");
            }
        }
        if (!others.isEmpty()) {
            List<String> shown = others.subList(0, Math.min(MAX_OTHERS_SHOWN, others.size()));
            note.append(" | Same symbol also in: ").append(String.join(", ", shown));
            if (others.size() > MAX_OTHERS_SHOWN) {
                note.append(", +").append(others.size() - MAX_OTHERS_SHOWN).append(" more");
            }
        }
        return note.toString();
    }
}
