package com.neuralarc.model;

public enum StrategyEventType {
    STRATEGY_CREATED,
    STRATEGY_UPDATED,
    VALIDATION_FAILED,
    ORDER_SUBMITTED,
    ORDER_STATUS_UPDATED,
    POLL_SUCCESS,
    POLL_ERROR,
    STOP_LOSS_ACTIVATED,
    STOP_LOSS_TRIGGERED,
    OPTIONAL_LOSS_EXIT_TRIGGERED,
    TARGET_TRIGGERED,
    PROFIT_HOLD_ARMED,
    PROFIT_HOLD_UPDATED,
    STRATEGY_COMPLETED,
    STRATEGY_PAUSED,
    STRATEGY_RESUMED,
    STRATEGY_STOPPED,
    STRATEGY_FAILED,
    STRATEGY_ARCHIVED,
    STRATEGY_PROMOTED,
    /** A resting loss-level buy was cancelled because the price is trending up, to free its funds. */
    LOSS_LEVEL_STOOD_DOWN,
    /** A stood-down loss-level buy was placed again because the price fell back. */
    LOSS_LEVEL_REARMED,
    /** A buy was not placed because the account could not pay for it yet. */
    BUY_WAITING_FOR_FUNDS,
    /** A buy was placed for a symbol sold for tax-loss harvesting within the last 30 days. */
    WASH_SALE_WARNING
}
