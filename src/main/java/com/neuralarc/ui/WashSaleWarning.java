package com.neuralarc.ui;

import com.neuralarc.model.StrategyMode;
import com.neuralarc.service.WashSaleLedger;

import javax.swing.JOptionPane;
import java.awt.Component;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Asks before the operator buys back, in LIVE mode, a symbol recently sold to harvest a tax loss. */
final class WashSaleWarning {
    private WashSaleWarning() {
    }

    static Optional<String> message(WashSaleLedger ledger, Collection<String> symbols, StrategyMode mode) {
        if (mode != StrategyMode.LIVE) {
            return Optional.empty();
        }
        List<String> warnings = symbols.stream().distinct()
                .flatMap(symbol -> ledger.warning(symbol).stream())
                .toList();
        return warnings.isEmpty()
                ? Optional.empty()
                : Optional.of(String.join("\n", warnings) + "\n\nBuy anyway?");
    }

    /** True when there is nothing to warn about or the operator chooses to buy anyway. EDT only. */
    static boolean confirm(Component parent, WashSaleLedger ledger, Collection<String> symbols, StrategyMode mode) {
        Optional<String> message = message(ledger, symbols, mode);
        if (message.isEmpty()) {
            return true;
        }
        Object[] options = {"Buy Anyway", "Don't Buy"};
        return JOptionPane.showOptionDialog(parent, message.get(), "Wash Sale Warning", JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, options[1]) == 0;
    }
}
