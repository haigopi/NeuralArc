package com.neuralarc.model;

/**
 * Marks a strategy whose buy is waiting for the account to have the money for it. Stored in the
 * strategy's latest-order-status field - the field that already drives its status text - so the grid
 * can say "Waiting for funds" and it survives a restart. It is cleared as soon as the buy is placed.
 */
public final class FundsWaitStatus {
    public static final String LATEST_ORDER_STATUS = "WAITING_FOR_FUNDS";

    private FundsWaitStatus() {
    }

    public static boolean isWaiting(Strategy strategy) {
        return strategy != null && LATEST_ORDER_STATUS.equalsIgnoreCase(strategy.latestOrderStatus());
    }
}
