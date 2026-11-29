package com.neuralarc.api;

/**
 * The broker could not answer a read: rate limited past the retries, a server error, a rejected
 * request or a dropped connection.
 *
 * <p>This is deliberately not an empty result. "The account holds nothing" and "the request failed"
 * used to look identical to callers, so a burst of HTTP 429s read as every position having
 * vanished: the grid showed zero shares, rows were failed as "Position Closed", and the engine
 * tried to buy back shares it still held. Callers that cannot tell must treat this as "unknown" and
 * keep what they last knew.
 */
public class BrokerUnavailableException extends RuntimeException {
    public BrokerUnavailableException(String message) {
        super(message);
    }

    public BrokerUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
