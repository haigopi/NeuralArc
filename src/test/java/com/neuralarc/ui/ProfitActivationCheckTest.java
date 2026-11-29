package com.neuralarc.ui;

import com.neuralarc.model.ProfitControlMode;
import com.neuralarc.model.ThresholdType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfitActivationCheckTest {
    private static final BigDecimal BASE = new BigDecimal("4.56");

    @Test
    void aFixedAmountIsShownAsThePriceItArmsAt() {
        // The reported case: a 3.06 threshold beside a 4.56 base buy looked like a price below the entry.
        ProfitActivationCheck.Result result = ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.FIXED_AMOUNT, new BigDecimal("3.06"), BASE);

        assertEquals("Arms when the price reaches $7.62: your $4.56 entry plus $3.06 profit per share (+67.1%).", result.preview());
    }

    @Test
    void aGainOverFiftyPercentAsksForConfirmationAndExplainsTheValueIsNotAPrice() {
        ProfitActivationCheck.Result result = ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.FIXED_AMOUNT, new BigDecimal("3.06"), BASE);

        assertEquals(1, result.warnings().size());
        String warning = result.warnings().getFirst();
        assertTrue(warning.contains("67.1% gain"), warning);
        assertTrue(warning.contains("$7.62"), warning);
        assertTrue(warning.contains("profit amount per share added to the average entry price, not a price itself"), warning);
        assertTrue(result.hasWarnings());
    }

    @Test
    void anAmountThatDoublesTheEntryIsCalledOut() {
        ProfitActivationCheck.Result result = ProfitActivationCheck.check(
                ProfitControlMode.AUTOMATIC_STOP_SELL, ThresholdType.FIXED_AMOUNT, new BigDecimal("5.00"), BASE);

        assertTrue(result.warnings().getFirst().contains("more than double your entry"), result.warnings().toString());
    }

    @Test
    void anOrdinaryFixedAmountPassesWithoutAWarning() {
        ProfitActivationCheck.Result result = ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.FIXED_AMOUNT, new BigDecimal("0.50"), BASE);

        assertFalse(result.hasWarnings());
        assertEquals("Arms when the price reaches $5.06: your $4.56 entry plus $0.50 profit per share (+11%).", result.preview());
    }

    @Test
    void aPercentageIsShownAsPriceAndProfitPerShare() {
        ProfitActivationCheck.Result result = ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.PERCENTAGE, new BigDecimal("10"), new BigDecimal("50.00"));

        assertEquals("Arms when the price reaches $55.00: your $50.00 entry plus 10% (+10%).", result.preview());
        assertFalse(result.hasWarnings());
    }

    @Test
    void aLargePercentageIsFlaggedToo() {
        ProfitActivationCheck.Result result = ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.PERCENTAGE, new BigDecimal("80"), new BigDecimal("50.00"));

        assertTrue(result.warnings().getFirst().contains("80% gain"));
        assertTrue(result.warnings().getFirst().contains("a percentage of the average entry price"));
    }

    @Test
    void aTinyThresholdWarnsThatItArmsOnNoise() {
        ProfitActivationCheck.Result result = ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.FIXED_AMOUNT, new BigDecimal("0.01"), BASE);

        assertTrue(result.warnings().getFirst().contains("ordinary price noise"), result.warnings().toString());
    }

    @Test
    void modesThatDoNotUseActivationAreNotChecked() {
        assertEquals(ProfitActivationCheck.Result.NONE, ProfitActivationCheck.check(
                ProfitControlMode.SELL_TRIGGER, ThresholdType.FIXED_AMOUNT, new BigDecimal("3.06"), BASE));
        assertEquals(ProfitActivationCheck.Result.NONE, ProfitActivationCheck.check(
                ProfitControlMode.NONE, ThresholdType.FIXED_AMOUNT, new BigDecimal("3.06"), BASE));
    }

    @Test
    void missingOrInvalidInputsProduceNothingToShow() {
        assertEquals(ProfitActivationCheck.Result.NONE, ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.FIXED_AMOUNT, BigDecimal.ZERO, BASE));
        assertEquals(ProfitActivationCheck.Result.NONE, ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.FIXED_AMOUNT, new BigDecimal("3.06"), BigDecimal.ZERO));
        assertEquals(ProfitActivationCheck.Result.NONE, ProfitActivationCheck.check(
                ProfitControlMode.PROFIT_HOLD, ThresholdType.FIXED_AMOUNT, null, BASE));
    }
}
