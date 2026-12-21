package com.neuralarc.service;

/**
 * The AI provider refused the call because the account has no credit left, or NeuralArc did not
 * send it because the credit circuit breaker is open. Unlike other failures, retrying soon will not
 * help, so callers stop issuing further AI calls for the work in hand instead of logging one failure
 * per symbol.
 */
public class AiQuotaExhaustedException extends AiRecommendationException {
    public AiQuotaExhaustedException(String message) {
        super(message);
    }
}
