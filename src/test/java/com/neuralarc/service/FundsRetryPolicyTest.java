package com.neuralarc.service;

import com.neuralarc.model.StrategyOrder;
import com.neuralarc.model.StrategyOrderSide;
import com.neuralarc.model.StrategyOrderStatus;
import com.neuralarc.model.StrategyOrderType;
import com.neuralarc.model.StrategyStage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FundsRetryPolicyTest {
    private static final Instant NOW = Instant.parse("2026-11-28T18:00:00Z");
    private static final String FUNDS_BODY = "{\"buying_power\":\"0\",\"code\":40310000,\"message\":\"insufficient buying power\"}";

    @Test
    void anAccountThatCoversTheCostCanAffordIt() {
        assertTrue(FundsRetryPolicy.canAfford(new BigDecimal("100.00"), new BigDecimal("100.00")));
        assertFalse(FundsRetryPolicy.canAfford(new BigDecimal("99.99"), new BigDecimal("100.00")));
        assertFalse(FundsRetryPolicy.canAfford(null, new BigDecimal("1")));
    }

    @Test
    void recognisesAnInsufficientBuyingPowerRejection() {
        assertTrue(FundsRetryPolicy.isInsufficientFunds(FUNDS_BODY));
        assertTrue(FundsRetryPolicy.isInsufficientFunds("{\"code\":40310000}"));
        assertTrue(FundsRetryPolicy.isInsufficientFunds("{\"message\":\"Insufficient Buying Power\"}"));
        assertTrue(FundsRetryPolicy.isInsufficientFunds("not json: insufficient buying power"));
    }

    @Test
    void otherRejectionsAreNotFundsProblems() {
        assertFalse(FundsRetryPolicy.isInsufficientFunds("{\"code\":42210000,\"message\":\"asset not tradable\"}"));
        assertFalse(FundsRetryPolicy.isInsufficientFunds("{\"message\":\"insufficient qty available for order\"}"));
        assertFalse(FundsRetryPolicy.isInsufficientFunds(""));
        assertFalse(FundsRetryPolicy.isInsufficientFunds(null));
    }

    @Test
    void aFreshFundsRejectionIsLeftAloneThenRetriedAfterTheCooldown() {
        StrategyOrder rejected = order(StrategyStage.BUY_LIMIT_2, StrategyOrderStatus.FAILED, FUNDS_BODY, NOW.minusSeconds(10));

        assertTrue(FundsRetryPolicy.recentlyRejectedForFunds(List.of(rejected), StrategyStage.BUY_LIMIT_2, NOW));
        assertFalse(FundsRetryPolicy.recentlyRejectedForFunds(List.of(rejected), StrategyStage.BUY_LIMIT_2,
                NOW.plus(FundsRetryPolicy.RETRY_COOLDOWN)));
    }

    @Test
    void onlyTheSameStageAndOnlyFundsRejectionsHoldARetryBack() {
        StrategyOrder otherStage = order(StrategyStage.BUY_LIMIT_1, StrategyOrderStatus.FAILED, FUNDS_BODY, NOW.minusSeconds(5));
        StrategyOrder otherReason = order(StrategyStage.BUY_LIMIT_2, StrategyOrderStatus.FAILED,
                "{\"message\":\"asset not tradable\"}", NOW.minusSeconds(5));

        assertFalse(FundsRetryPolicy.recentlyRejectedForFunds(List.of(otherStage), StrategyStage.BUY_LIMIT_2, NOW));
        assertFalse(FundsRetryPolicy.recentlyRejectedForFunds(List.of(otherReason), StrategyStage.BUY_LIMIT_2, NOW));
        assertFalse(FundsRetryPolicy.recentlyRejectedForFunds(List.of(), StrategyStage.BUY_LIMIT_2, NOW));
        assertFalse(FundsRetryPolicy.recentlyRejectedForFunds(null, StrategyStage.BUY_LIMIT_2, NOW));
    }

    @Test
    void aLaterWorkingOrderEndsTheHold() {
        StrategyOrder rejected = order(StrategyStage.BUY_LIMIT_2, StrategyOrderStatus.FAILED, FUNDS_BODY, NOW.minus(Duration.ofSeconds(30)));
        StrategyOrder placed = order(StrategyStage.BUY_LIMIT_2, StrategyOrderStatus.SUBMITTED, "{}", NOW.minusSeconds(5));

        assertFalse(FundsRetryPolicy.recentlyRejectedForFunds(List.of(rejected, placed), StrategyStage.BUY_LIMIT_2, NOW));
    }

    private static StrategyOrder order(StrategyStage stage, StrategyOrderStatus status, String raw, Instant at) {
        return new StrategyOrder("o-" + at.toEpochMilli(), "s1", stage, "", "c-" + at.toEpochMilli(), "AAPL",
                StrategyOrderSide.BUY, StrategyOrderType.LIMIT, new BigDecimal("6.00"), BigDecimal.ZERO,
                new BigDecimal("5"), BigDecimal.ZERO, BigDecimal.ZERO, status, at, at, null, raw);
    }
}
