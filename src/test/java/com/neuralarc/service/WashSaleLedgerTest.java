package com.neuralarc.service;

import com.neuralarc.model.AutoAdjustRiskConfig;
import com.neuralarc.model.ProfitControlMode;
import com.neuralarc.model.ProfitHoldType;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyConfig;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.StrategyOrder;
import com.neuralarc.model.StrategyOrderSide;
import com.neuralarc.model.StrategyOrderStatus;
import com.neuralarc.model.StrategyOrderType;
import com.neuralarc.model.StrategyStage;
import com.neuralarc.model.ThresholdType;
import com.neuralarc.model.TimeInForce;
import com.neuralarc.model.TrailingType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WashSaleLedgerTest {

    @TempDir
    Path directory;

    private WashSaleLedger ledgerAt(String instant) {
        return new WashSaleLedger(new AppSettingsService(directory.resolve("settings.db"), directory),
                Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    @Test
    void recognisesTheExitHarvestingSubmittedPaperOnesWithoutWarningAboutThem() {
        WashSaleLedger ledger = ledgerAt("2026-12-31T19:37:00Z");
        ledger.record("CURI");
        ledger.recordPaper("PN");

        assertTrue(ledger.isHarvestSell(StrategyMode.LIVE, exit("CURI", "2026-12-31T19:37:20Z")));
        assertTrue(ledger.isHarvestSell(StrategyMode.PAPER, exit("PN", "2026-12-31T19:37:20Z")));
        assertTrue(!ledger.isHarvestSell(StrategyMode.LIVE, exit("CURI", "2026-12-30T19:37:20Z")));
        assertTrue(!ledger.isHarvestSell(StrategyMode.LIVE, exit("PN", "2026-12-31T19:37:20Z")));
        assertTrue(ledger.warning("PN").isEmpty());
    }

    private static StrategyOrder exit(String symbol, String submittedAt) {
        Instant at = Instant.parse(submittedAt);
        return new StrategyOrder("o", "s", StrategyStage.MANUAL_EXIT, "a", "c", symbol, StrategyOrderSide.SELL,
                StrategyOrderType.LIMIT, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                StrategyOrderStatus.SUBMITTED, at, null, at, "{}");
    }

    @Test
    void warnsForThirtyDaysAfterTheSaleAndSurvivesARestart() {
        ledgerAt("2026-12-31T15:00:00Z").record("orcl");

        assertEquals(Optional.of(LocalDate.of(2026, 12, 31)),
                ledgerAt("2027-01-30T15:00:00Z").soldWithinWindow("ORCL"));
        assertTrue(ledgerAt("2027-01-30T15:00:00Z").warning("ORCL").orElseThrow().contains("before 2027-01-31"));
        assertTrue(ledgerAt("2027-01-31T15:00:00Z").warning("ORCL").isEmpty());
    }

    @Test
    void symbolsThatWereNotHarvestedAreNotWarnedAbout() {
        assertTrue(ledgerAt("2026-12-31T15:00:00Z").warning("GOOG").isEmpty());
    }

    @Test
    void adoptsYearEndBulkLossSalesMadeBeforeTheLedgerExisted() {
        Strategy live = strategy(StrategyMode.LIVE, "LIVE1");
        Strategy paper = strategy(StrategyMode.PAPER, "PAPER1");
        WashSaleLedger ledger = ledgerAt("2026-12-31T18:00:00Z");

        ledger.adopt(List.of(live, paper), id -> id.equals(live.id())
                ? List.of(exit("LOSS", "5", "2026-12-31T15:00:00Z", "PORTFOLIO_ACTION"),
                        exit("GAIN", "12", "2026-12-31T15:00:00Z", "PORTFOLIO_ACTION"),
                        exit("MANUAL", "5", "2026-12-31T15:00:00Z", "MANUAL_USER"),
                        exit("EARLY", "5", "2026-12-10T15:00:00Z", "PORTFOLIO_ACTION"))
                : List.of(exit("PAPERLOSS", "5", "2026-12-31T15:00:00Z", "PORTFOLIO_ACTION")));

        assertTrue(ledger.warning("LOSS").isPresent());
        for (String symbol : List.of("GAIN", "MANUAL", "EARLY", "PAPERLOSS")) {
            assertTrue(ledger.warning(symbol).isEmpty(), symbol);
        }
    }

    private static StrategyOrder exit(String symbol, String fillPrice, String submittedAt, String source) {
        Instant at = Instant.parse(submittedAt);
        return new StrategyOrder(symbol + "-order", "s", StrategyStage.MANUAL_EXIT, "a", "c", symbol,
                StrategyOrderSide.SELL, StrategyOrderType.LIMIT, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE,
                BigDecimal.ONE, new BigDecimal(fillPrice), StrategyOrderStatus.FILLED, at, at, at,
                "{\"neuralarcExitSource\":\"" + source + "\",\"neuralarcBrokerAverageEntry\":\"10\"}");
    }

    private static Strategy strategy(StrategyMode mode, String id) {
        StrategyConfig config = new StrategyConfig(
                "TEST", new BigDecimal("400"), 10, true, new BigDecimal("365"),
                false, BigDecimal.ZERO,
                new BigDecimal("380"), 5, new BigDecimal("370"), 5, true,
                false, BigDecimal.ZERO, 10, true, false, false,
                ProfitHoldType.PERCENT_TRAILING, BigDecimal.ZERO, BigDecimal.ZERO, false,
                ProfitControlMode.NONE, ThresholdType.FIXED_AMOUNT, BigDecimal.ZERO,
                TrailingType.PERCENTAGE, BigDecimal.ZERO, false,
                StrategyConfig.DEFAULT_BASE_BUY_REPOST_REDUCTION_PERCENT, TimeInForce.DAY,
                new AutoAdjustRiskConfig(true, 3, new BigDecimal("5"), true, true, true));
        return Strategy.fromConfig(id, "Test", config, mode);
    }
}
