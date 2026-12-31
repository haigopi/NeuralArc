package com.neuralarc.ui;

import com.neuralarc.model.StrategyMode;
import com.neuralarc.service.AppSettingsService;
import com.neuralarc.service.WashSaleLedger;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class WashSaleWarningTest {

    /** Paper trades have no tax, so they are never warned about; no ledger lookup is even needed. */
    @Test
    void paperBuysAreNeverWarnedAbout() {
        WashSaleLedger ledger = new WashSaleLedger((AppSettingsService) null);

        assertTrue(WashSaleWarning.message(ledger, List.of("ORCL"), StrategyMode.PAPER).isEmpty());
        assertTrue(WashSaleWarning.message(ledger, List.of("ORCL"), StrategyMode.LIVE).isEmpty());
    }
}
