package com.neuralarc.service;

import com.neuralarc.model.StrategyOrder;
import com.neuralarc.model.StrategyOrderStatus;
import com.neuralarc.model.StrategyStage;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Decisions about a buy that the account cannot currently pay for.
 *
 * <p>A loss-level buy rejected for "insufficient buying power" used to fail the whole strategy, and
 * its next attempt came on the very next poll - another rejection every few seconds. Cash is often
 * committed to other buys and comes free when a position elsewhere sells, so a buy that is missing
 * for lack of funds should simply be placed again later: after checking buying power first, and not
 * hammering the broker in between.
 */
final class FundsRetryPolicy {
    /** Alpaca's code for an order refused for lack of buying power. */
    static final int INSUFFICIENT_BUYING_POWER_CODE = 40310000;
    /** How long a funds rejection is left alone before the same buy is tried again. */
    static final Duration RETRY_COOLDOWN = Duration.ofSeconds(60);

    private FundsRetryPolicy() {
    }

    static boolean canAfford(BigDecimal buyingPower, BigDecimal cost) {
        return buyingPower != null && cost != null && buyingPower.compareTo(cost) >= 0;
    }

    /** Whether a broker rejection body says the order failed for lack of buying power. */
    static boolean isInsufficientFunds(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return false;
        }
        try {
            JSONObject json = new JSONObject(rawJson);
            if (json.optInt("code", 0) == INSUFFICIENT_BUYING_POWER_CODE) {
                return true;
            }
            return json.optString("message", "").toLowerCase(Locale.ROOT).contains("insufficient buying power");
        } catch (Exception ex) {
            return rawJson.toLowerCase(Locale.ROOT).contains("insufficient buying power");
        }
    }

    /** True when this stage's latest buy was refused for funds within the cooldown, so it should not be re-sent yet. */
    static boolean recentlyRejectedForFunds(List<StrategyOrder> orders, StrategyStage stage, Instant now) {
        if (orders == null) {
            return false;
        }
        StrategyOrder latest = null;
        for (StrategyOrder order : orders) {
            if (order == null || order.stage() != stage || order.updatedAt() == null) {
                continue;
            }
            if (latest == null || order.updatedAt().isAfter(latest.updatedAt())) {
                latest = order;
            }
        }
        if (latest == null
                || (latest.status() != StrategyOrderStatus.REJECTED && latest.status() != StrategyOrderStatus.FAILED)
                || !isInsufficientFunds(latest.rawResponseJson())) {
            return false;
        }
        return Duration.between(latest.updatedAt(), now).compareTo(RETRY_COOLDOWN) < 0;
    }
}
