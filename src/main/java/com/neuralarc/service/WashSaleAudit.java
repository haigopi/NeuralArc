package com.neuralarc.service;

import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyEventType;
import com.neuralarc.model.StrategyMode;

import java.util.logging.Logger;

/** Writes the wash-sale warning into a live position's rules-triggered history when a buy is placed. */
final class WashSaleAudit {
    private static final Logger LOGGER = Logger.getLogger(WashSaleAudit.class.getName());

    private WashSaleAudit() {
    }

    static void record(WashSaleLedger ledger, StrategyStateMachine stateMachine, Strategy strategy) {
        if (ledger == null || strategy.mode() != StrategyMode.LIVE) {
            return;
        }
        ledger.warning(strategy.symbol()).ifPresent(warning -> {
            LOGGER.warning(() -> "[" + strategy.symbol() + "] " + warning);
            stateMachine.recordAudit(strategy, StrategyEventType.WASH_SALE_WARNING, warning, "{}");
        });
    }
}
