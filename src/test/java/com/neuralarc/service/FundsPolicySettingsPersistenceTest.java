package com.neuralarc.service;

import com.neuralarc.model.FundsPolicySettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FundsPolicySettingsPersistenceTest {
    @TempDir
    Path tempDir;

    @Test
    void theDefaultsAreTheDocumentedBands() {
        FundsPolicySettings defaults = new AppSettingsService(tempDir.resolve("defaults.db")).loadFundsPolicySettings();

        assertEquals(FundsPolicySettings.defaults(), defaults);
        assertTrue(defaults.standDownEnabled());
        assertTrue(defaults.volatilityScaling());
        assertTrue(defaults.prioritizeWaitingBuys());
        assertEquals(2, defaults.standDownAboveCostPercent());
        assertEquals(8, defaults.standDownAboveLevelPercent());
        assertEquals(4, defaults.rearmAboveLevelPercent());
        assertEquals(1, defaults.rearmBelowCostPercent());
        assertEquals(30, defaults.fundsWaitAlertMinutes());
    }

    @Test
    void savedSettingsSurviveARestart() throws Exception {
        Path db = tempDir.resolve("funds.db");
        new AppSettingsService(db).saveFundsPolicySettings(new FundsPolicySettings(false, false, false, 3, 12, 6, 2, 0));

        FundsPolicySettings loaded = new AppSettingsService(db).loadFundsPolicySettings();

        assertFalse(loaded.standDownEnabled());
        assertFalse(loaded.volatilityScaling());
        assertFalse(loaded.prioritizeWaitingBuys());
        assertEquals(3, loaded.standDownAboveCostPercent());
        assertEquals(12, loaded.standDownAboveLevelPercent());
        assertEquals(6, loaded.rearmAboveLevelPercent());
        assertEquals(2, loaded.rearmBelowCostPercent());
        assertEquals(0, loaded.fundsWaitAlertMinutes(), "0 keeps the alert off");
    }

    @Test
    void theRearmBandIsKeptBelowTheStandDownBandSoTheOrderCannotFlap() {
        FundsPolicySettings crossed = new FundsPolicySettings(true, true, true, 2, 8, 20, 1, 30);

        assertEquals(7, crossed.rearmAboveLevelPercent());
        assertTrue(crossed.rearmAboveLevelPercent() < crossed.standDownAboveLevelPercent());
    }

    @Test
    void absurdValuesAreClamped() {
        FundsPolicySettings wild = new FundsPolicySettings(true, true, true, 0, 1000, 0, 1000, 999999);

        assertEquals(1, wild.standDownAboveCostPercent());
        assertEquals(FundsPolicySettings.MAX_PERCENT, wild.standDownAboveLevelPercent());
        assertEquals(1, wild.rearmAboveLevelPercent());
        assertEquals(FundsPolicySettings.MAX_PERCENT, wild.rearmBelowCostPercent());
        assertEquals(FundsPolicySettings.MAX_ALERT_MINUTES, wild.fundsWaitAlertMinutes());
    }

    @Test
    void theBandsFollowTheSettingsAndWidenWithVolatility() {
        FundsPolicySettings settings = new FundsPolicySettings(true, true, true, 3, 10, 5, 2, 30);

        LossLevelStandDownPolicy.Bands calm = LossLevelStandDownPolicy.Bands.from(settings, BigDecimal.ONE);
        LossLevelStandDownPolicy.Bands wild = LossLevelStandDownPolicy.Bands.from(settings, new BigDecimal("2"));

        assertEquals(0, new BigDecimal("1.10").compareTo(calm.aboveLevel()));
        assertEquals(0, new BigDecimal("1.03").compareTo(calm.aboveCost()));
        assertEquals(0, new BigDecimal("1.05").compareTo(calm.rearmAboveLevel()));
        assertEquals(0, new BigDecimal("0.98").compareTo(calm.rearmBelowCost()));
        assertEquals(0, new BigDecimal("1.20").compareTo(wild.aboveLevel()));
        assertEquals(0, new BigDecimal("0.96").compareTo(wild.rearmBelowCost()));
        // A volatility below 1 never narrows the bands below what the operator set.
        assertEquals(0, calm.aboveLevel().compareTo(
                LossLevelStandDownPolicy.Bands.from(settings, new BigDecimal("0.4")).aboveLevel()));
    }

    @Test
    void widerBandsMoveTheThresholdsAndAreStatedInTheReason() {
        LossLevelStandDownPolicy.Bands wild = LossLevelStandDownPolicy.Bands.from(FundsPolicySettings.defaults(), new BigDecimal("2"));

        // Level $6.00, cost $8.00: base stand-down is $8.16; doubled bands (16% / 4%) make it $8.32.
        assertEquals(new BigDecimal("8.32"), LossLevelStandDownPolicy.standDownPrice(new BigDecimal("6.00"), new BigDecimal("8.00"), wild));
        LossLevelStandDownPolicy.Decision decision = LossLevelStandDownPolicy.whileWorking(
                new BigDecimal("6.00"), 5, new BigDecimal("8.00"), new BigDecimal("8.40"), wild);
        assertEquals(LossLevelStandDownPolicy.Action.STAND_DOWN, decision.action());
        assertTrue(decision.reason().contains("16% over the level"), decision.reason());
        assertTrue(decision.reason().contains("4% over average cost"), decision.reason());
    }
}
