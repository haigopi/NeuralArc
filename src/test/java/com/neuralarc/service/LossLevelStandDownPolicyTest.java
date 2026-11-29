package com.neuralarc.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LossLevelStandDownPolicyTest {
    private static final BigDecimal LEVEL = new BigDecimal("6.00");
    private static final BigDecimal COST = new BigDecimal("8.00");

    @Test
    void theStandDownPriceIsTheHigherOfEightPercentOverTheLevelAndTwoPercentOverCost() {
        assertEquals(new BigDecimal("8.16"), LossLevelStandDownPolicy.standDownPrice(LEVEL, COST));
        // A level close to cost: 8% over the level is the higher bar.
        assertEquals(new BigDecimal("10.80"), LossLevelStandDownPolicy.standDownPrice(new BigDecimal("10.00"), new BigDecimal("10.20")));
    }

    @Test
    void theRearmPriceIsLowerThanTheStandDownPriceSoItCannotFlap() {
        for (String cost : new String[]{"8.00", "6.20", "100.00", "6.00"}) {
            BigDecimal c = new BigDecimal(cost);
            assertTrue(LossLevelStandDownPolicy.rearmPrice(LEVEL, c).compareTo(LossLevelStandDownPolicy.standDownPrice(LEVEL, c)) < 0,
                    "gap for cost " + cost);
        }
        assertEquals(new BigDecimal("7.92"), LossLevelStandDownPolicy.rearmPrice(LEVEL, COST));
    }

    @Test
    void aRestingBuyStaysWhileThePriceIsBelowTheStandDownPrice() {
        assertEquals(LossLevelStandDownPolicy.Action.NONE,
                LossLevelStandDownPolicy.whileWorking(LEVEL, 5, COST, new BigDecimal("8.15")).action());
    }

    @Test
    void aRestingBuyIsStoodDownOnceTheStockTrendsUpAndTheReasonIsStated() {
        LossLevelStandDownPolicy.Decision decision =
                LossLevelStandDownPolicy.whileWorking(LEVEL, 5, COST, new BigDecimal("8.16"));

        assertEquals(LossLevelStandDownPolicy.Action.STAND_DOWN, decision.action());
        assertTrue(decision.reason().contains("5 @ $6.00"));
        assertTrue(decision.reason().contains("$30.00"), "the funds freed");
        assertTrue(decision.reason().contains("trending up"));
        assertTrue(decision.reason().contains("$7.92"), "when it comes back");
    }

    @Test
    void aStoodDownBuyIsRearmedOnceThePriceFallsBack() {
        assertEquals(LossLevelStandDownPolicy.Action.REARM,
                LossLevelStandDownPolicy.whileStoodDown(LEVEL, COST, new BigDecimal("7.92")).action());
        assertEquals(LossLevelStandDownPolicy.Action.REARM,
                LossLevelStandDownPolicy.whileStoodDown(LEVEL, COST, new BigDecimal("6.50")).action());
    }

    @Test
    void aStoodDownBuyStaysDownInsideTheGap() {
        LossLevelStandDownPolicy.Decision decision = LossLevelStandDownPolicy.whileStoodDown(LEVEL, COST, new BigDecimal("8.05"));

        assertEquals(LossLevelStandDownPolicy.Action.STAY_STOOD_DOWN, decision.action());
        assertTrue(decision.reason().contains("re-arm threshold $7.92"));
    }

    @Test
    void unusableInputsNeverStandAnOrderDown() {
        assertEquals(LossLevelStandDownPolicy.Action.NONE,
                LossLevelStandDownPolicy.whileWorking(LEVEL, 5, BigDecimal.ZERO, new BigDecimal("20")).action(),
                "no position cost, no basis to call the stock up");
        assertEquals(LossLevelStandDownPolicy.Action.NONE,
                LossLevelStandDownPolicy.whileWorking(LEVEL, 5, COST, BigDecimal.ZERO).action());
        assertEquals(LossLevelStandDownPolicy.Action.NONE,
                LossLevelStandDownPolicy.whileWorking(null, 5, COST, new BigDecimal("20")).action());
    }
}
