package com.neuralarc.api;

import java.util.logging.Level;

/**
 * What an Alpaca call writes to the log.
 *
 * <p>Every call used to log three lines (request, response, request id) - about 145,000 lines on a
 * busy day, nearly all of them {@code status=200}. A successful read says nothing a counter does not,
 * so now only calls that change something (orders, cancels) log their request, and a response is
 * logged only when it is an error, with its request id and body so the failure can be traced with
 * Alpaca support. The request id of every call is still kept in the request-id store.
 */
final class ApiLogPolicy {
    private static final int MAX_ERROR_BODY = 600;
    private static final ThreadLocal<String> LAST_REQUEST_ID = new ThreadLocal<>();

    private ApiLogPolicy() {
    }

    /** Requests that change something stay visible; reads are traced only when a log level asks for it. */
    static Level requestLevel(String method) {
        return "GET".equalsIgnoreCase(method) ? Level.FINE : Level.INFO;
    }

    /** Whether a response is worth a line: errors only, and not the routine "no such position". */
    static boolean shouldLogResponse(String endpoint, int statusCode) {
        if (statusCode >= 200 && statusCode < 300) {
            return false;
        }
        // GET /v2/positions/{symbol} answers 404 for every symbol the account does not hold.
        return !(statusCode == 404 && endpoint != null && endpoint.contains("/v2/positions/"));
    }

    /** Rate limits and server faults are warnings; other rejections are informational. */
    static Level responseLevel(int statusCode) {
        return statusCode == 429 || statusCode >= 500 ? Level.WARNING : Level.INFO;
    }

    static void rememberRequestId(String requestId) {
        LAST_REQUEST_ID.set(requestId == null || requestId.isBlank() ? null : requestId);
    }

    /** The request id of this thread's most recent call, or empty when Alpaca sent none. */
    static String lastRequestId() {
        String id = LAST_REQUEST_ID.get();
        return id == null ? "" : id;
    }

    static String errorLine(String method, String endpoint, int statusCode, String requestId, String body) {
        return errorLine(method, endpoint, statusCode, requestId, body, "");
    }

    /**
     * What an order request was about - symbol, side, type, quantity, price and client order id - read
     * from the JSON it was sent with. An order URL is the same for every symbol, so without this a
     * rejection such as "insufficient buying power" cannot be traced to the stock it was for.
     */
    static String orderContext(org.json.JSONObject payload) {
        if (payload == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        appendField(out, "symbol", payload.opt("symbol"));
        appendField(out, "side", payload.opt("side"));
        appendField(out, "type", payload.opt("type"));
        appendField(out, "qty", payload.opt("qty"));
        appendField(out, "limit", payload.opt("limit_price"));
        appendField(out, "clientOrderId", payload.opt("client_order_id"));
        return out.toString();
    }

    private static void appendField(StringBuilder out, String name, Object value) {
        if (value == null || value.toString().isBlank()) {
            return;
        }
        if (out.length() > 0) {
            out.append(' ');
        }
        out.append(name).append('=').append(value);
    }

    static String errorLine(String method, String endpoint, int statusCode, String requestId, String body, String context) {
        StringBuilder line = new StringBuilder("Alpaca HTTP ").append(statusCode).append(' ')
                .append(method).append(' ').append(ApiLogUrls.readable(endpoint));
        if (context != null && !context.isBlank()) {
            line.append(" [").append(context.trim()).append(']');
        }
        if (requestId != null && !requestId.isBlank()) {
            line.append(" requestId=").append(requestId);
        }
        String compact = compactBody(body);
        if (!compact.isEmpty()) {
            line.append(" body=").append(compact);
        }
        return line.toString();
    }

    static String compactBody(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String single = body.replaceAll("\\s+", " ").trim();
        return single.length() <= MAX_ERROR_BODY ? single : single.substring(0, MAX_ERROR_BODY) + "...";
    }
}
