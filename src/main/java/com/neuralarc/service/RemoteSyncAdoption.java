package com.neuralarc.service;

import com.neuralarc.api.AlpacaPositionData;

import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyStatus;

import java.math.BigDecimal;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Whether the broker sync should leave a symbol alone.
 *
 * <p>Deleting a strategy suppresses its symbol so the next sync does not resurrect it. That is right
 * for a symbol the operator is finished with, but a suppressed symbol whose shares are still sitting
 * in the account is a different case: skipping it leaves real stock untracked, invisible to the grid,
 * the totals and the risk report. Held shares therefore win over suppression, while a suppressed
 * symbol with nothing held stays deleted.
 *
 * <p>Pure so the rule can be tested without a database or a broker.
 */
public final class RemoteSyncAdoption {
    private RemoteSyncAdoption() {
    }

    /**
     * @param position the broker's position for this symbol, or null when it holds none
     * @return true when the symbol should be skipped rather than adopted
     */
    static boolean skipSuppressed(String symbol, Set<String> suppressedSymbols, AlpacaPositionData position) {
        if (symbol == null || suppressedSymbols == null || !suppressedSymbols.contains(symbol)) {
            return false;
        }
        return !holdsShares(position);
    }

    /**
     * Whether a broker symbol is an ordinary ticker the strategy engine can trade.
     *
     * <p>Brokers also report corporate-action and derivative instruments as positions — a contingent
     * value right such as {@code 825CVR012}, a CUSIP-style id, an option contract. They are held but
     * not tradable here, so adopting one only creates a row whose orders can never work. Every such
     * identifier carries a digit, which no equity ticker does; share classes use {@code .} or
     * {@code -} (BRK.B). The position still shows in the broker reconciliation report.
     */
    public static boolean isOrdinaryTicker(String symbol) {
        return symbol != null && symbol.matches("[A-Za-z]+([.\\-][A-Za-z]+)?");
    }

    /**
     * Upper-case symbols that already have a local row able to show the broker's position.
     *
     * <p>Any local row used to count, including an archived, stopped or completed one. Those never
     * show a held position in the grid, so a symbol bought again outside the app (or whose earlier
     * strategy had finished) stayed untracked: held at the broker, absent from the grid. A terminal
     * row now only owns its symbol while the broker holds no shares in it.
     */
    static Set<String> symbolsOwnedLocally(List<Strategy> localStrategies, Map<String, AlpacaPositionData> positionsBySymbol) {
        Set<String> owned = new HashSet<>();
        if (localStrategies == null) {
            return owned;
        }
        for (Strategy strategy : localStrategies) {
            if (strategy == null || strategy.symbol() == null || strategy.symbol().isBlank()) {
                continue;
            }
            String symbol = strategy.symbol().toUpperCase(Locale.ROOT);
            boolean terminal = strategy.status() == StrategyStatus.ARCHIVED
                    || strategy.status() == StrategyStatus.STOPPED
                    || strategy.status() == StrategyStatus.COMPLETED;
            if (terminal && positionsBySymbol != null && holdsShares(positionsBySymbol.get(symbol))) {
                continue;
            }
            owned.add(symbol);
        }
        return owned;
    }

    /**
     * A position smaller than one share (a fraction left by a reverse split, say) that nothing is working
     * on. The app trades whole shares, so a row for it could only read as holding nothing: cleaning it up
     * and adopting it again would repeat for ever.
     */
    static boolean isFractionOnly(AlpacaPositionData position, boolean hasOpenOrder) {
        return !hasOpenOrder && position != null && position.quantity().abs().compareTo(BigDecimal.ONE) < 0;
    }

    private static boolean holdsShares(AlpacaPositionData position) {
        return position != null && position.quantity().compareTo(BigDecimal.ONE) >= 0;
    }
}
