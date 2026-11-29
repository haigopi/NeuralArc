package com.neuralarc.api;

import org.junit.jupiter.api.Test;

import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiLogPolicyTest {
    @Test
    void aSuccessfulResponseIsNeverLogged() {
        assertFalse(ApiLogPolicy.shouldLogResponse("https://paper-api.alpaca.markets/v2/assets/TRON", 200));
        assertFalse(ApiLogPolicy.shouldLogResponse("https://api.alpaca.markets/v2/orders", 201));
        assertFalse(ApiLogPolicy.shouldLogResponse("https://api.alpaca.markets/v2/orders/abc", 204));
    }

    @Test
    void errorsAreLogged() {
        assertTrue(ApiLogPolicy.shouldLogResponse("https://api.alpaca.markets/v2/orders", 403));
        assertTrue(ApiLogPolicy.shouldLogResponse("https://api.alpaca.markets/v2/positions", 429));
        assertTrue(ApiLogPolicy.shouldLogResponse("https://api.alpaca.markets/v2/account", 500));
        assertTrue(ApiLogPolicy.shouldLogResponse("https://paper-api.alpaca.markets/v2/assets/ZZZZ", 404),
                "an unknown asset is worth knowing about");
    }

    @Test
    void aMissingPositionIsRoutineNotAnError() {
        assertFalse(ApiLogPolicy.shouldLogResponse("https://api.alpaca.markets/v2/positions/NVDA", 404));
        assertTrue(ApiLogPolicy.shouldLogResponse("https://api.alpaca.markets/v2/positions/NVDA", 500));
    }

    @Test
    void onlyReadsAreDemotedToTraceLevel() {
        assertEquals(Level.FINE, ApiLogPolicy.requestLevel("GET"));
        assertEquals(Level.INFO, ApiLogPolicy.requestLevel("POST"));
        assertEquals(Level.INFO, ApiLogPolicy.requestLevel("DELETE"));
    }

    @Test
    void rateLimitsAndServerFaultsAreWarnings() {
        assertEquals(Level.WARNING, ApiLogPolicy.responseLevel(429));
        assertEquals(Level.WARNING, ApiLogPolicy.responseLevel(503));
        assertEquals(Level.INFO, ApiLogPolicy.responseLevel(403));
    }

    @Test
    void anErrorLineCarriesTheStatusRequestIdAndACompactBody() {
        String line = ApiLogPolicy.errorLine("POST", "https://api.alpaca.markets/v2/orders", 403, "req-123",
                "{\n  \"message\": \"insufficient qty\"\n}");

        assertEquals("Alpaca HTTP 403 POST https://api.alpaca.markets/v2/orders requestId=req-123 body={ \"message\": \"insufficient qty\" }", line);
    }

    @Test
    void aLongBodyIsTruncatedAndAMissingIdOrBodyIsOmitted() {
        String line = ApiLogPolicy.errorLine("GET", "https://x/v2/orders", 500, "", "a".repeat(5000));

        assertFalse(line.contains("requestId"));
        assertTrue(line.length() < 800);
        assertTrue(line.endsWith("..."));
        assertEquals("Alpaca HTTP 500 GET https://x/v2/orders", ApiLogPolicy.errorLine("GET", "https://x/v2/orders", 500, null, null));
    }

    @Test
    void theRequestIdIsRememberedPerThread() throws Exception {
        ApiLogPolicy.rememberRequestId("mine");
        String[] other = new String[1];
        Thread thread = new Thread(() -> other[0] = ApiLogPolicy.lastRequestId());
        thread.start();
        thread.join();

        assertEquals("mine", ApiLogPolicy.lastRequestId());
        assertEquals("", other[0]);
    }

    @Test
    void anOrderRejectionNamesTheStockItWasFor() {
        org.json.JSONObject payload = new org.json.JSONObject()
                .put("symbol", "NVDA").put("side", "buy").put("type", "limit").put("qty", 3)
                .put("limit_price", "143.25").put("client_order_id", "NA_LIVE_X_NVDA_BUY_1");

        String line = ApiLogPolicy.errorLine("POST", "https://api.alpaca.markets/v2/orders", 403, "req-9",
                "{\"message\":\"insufficient buying power\"}", ApiLogPolicy.orderContext(payload));

        assertTrue(line.contains("[symbol=NVDA side=buy type=limit qty=3 limit=143.25 clientOrderId=NA_LIVE_X_NVDA_BUY_1]"), line);
        assertTrue(line.contains("requestId=req-9"));
        assertTrue(line.contains("insufficient buying power"));
    }

    @Test
    void orderContextSkipsMissingFieldsAndToleratesNoPayload() {
        assertEquals("symbol=AAPL side=sell", ApiLogPolicy.orderContext(
                new org.json.JSONObject().put("symbol", "AAPL").put("side", "sell").put("qty", "")));
        assertEquals("", ApiLogPolicy.orderContext(null));
        assertEquals("Alpaca HTTP 403 POST https://x/v2/orders", ApiLogPolicy.errorLine("POST", "https://x/v2/orders", 403, "", null, ""));
    }
}
