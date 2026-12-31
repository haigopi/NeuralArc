package com.neuralarc.api;

import com.neuralarc.model.EquityPoint;
import com.neuralarc.model.MarketBar;
import com.neuralarc.model.TimeInForce;
import com.neuralarc.service.ApiRequestIdStore;
import com.neuralarc.util.Monetary;
import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

public class HttpAlpacaClient implements AlpacaClient {
    private static final Logger LOGGER = Logger.getLogger(HttpAlpacaClient.class.getName());
    private static final String REQUEST_ID_HEADER = "X-Request-ID";
    private static final Duration ASSET_METADATA_TTL = Duration.ofHours(6);

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ApiRequestIdStore requestIdStore = new ApiRequestIdStore();
    private final String apiKey;
    private final String secretKey;
    private final String tradingBaseUrl;
    private final String dataBaseUrl;
    private final boolean extendedHoursEnabled;
    private final Map<String, CachedOvernightEligibility> overnightEligibilityCache = new ConcurrentHashMap<>();

    public HttpAlpacaClient(String apiKey, String secretKey, String tradingBaseUrl, String dataBaseUrl) {
        this(apiKey, secretKey, tradingBaseUrl, dataBaseUrl, false);
    }

    public HttpAlpacaClient(String apiKey, String secretKey, String tradingBaseUrl, String dataBaseUrl, boolean extendedHoursEnabled) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.secretKey = secretKey == null ? "" : secretKey.trim();
        this.tradingBaseUrl = normalizeBaseUrl(tradingBaseUrl);
        this.dataBaseUrl = normalizeBaseUrl(dataBaseUrl);
        this.extendedHoursEnabled = extendedHoursEnabled;
    }

    @Override
    public AlpacaOrderData submitLimitBuyOrder(String symbol, int quantity, BigDecimal limitPrice, String clientOrderId) {
        return submitLimitBuyOrder(symbol, quantity, limitPrice, clientOrderId, TimeInForce.DAY);
    }

    @Override
    public AlpacaOrderData submitLimitBuyOrder(
            String symbol,
            int quantity,
            BigDecimal limitPrice,
            String clientOrderId,
            TimeInForce timeInForce
    ) {
        return submitLimitOrder(symbol, quantity, limitPrice, clientOrderId, "buy", timeInForce);
    }

    @Override
    public AlpacaOrderData submitMarketBuyOrder(String symbol, int quantity, String clientOrderId) {
        JSONObject payload = new JSONObject()
                .put("symbol", symbol == null ? "" : symbol.toUpperCase())
                .put("qty", quantity)
                .put("side", "buy")
                .put("type", "market")
                .put("time_in_force", "day")
                .put("client_order_id", clientOrderId == null ? "" : clientOrderId);
        String endpoint = tradingBaseUrl + "/v2/orders";
        HttpRequest request = baseRequest(endpoint)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();
        return executeOrderSubmission(request, payload, endpoint, symbol, clientOrderId, "buy", "market", BigDecimal.ZERO);
    }

    @Override
    public AlpacaOrderData submitLimitSellOrder(String symbol, int quantity, BigDecimal limitPrice, String clientOrderId) {
        return submitLimitOrder(symbol, quantity, limitPrice, clientOrderId, "sell", TimeInForce.DAY);
    }

    @Override
    public AlpacaOrderData submitLimitSellOrder(
            String symbol,
            int quantity,
            BigDecimal limitPrice,
            String clientOrderId,
            TimeInForce timeInForce
    ) {
        return submitLimitOrder(symbol, quantity, limitPrice, clientOrderId, "sell", timeInForce);
    }

    @Override
    public AlpacaOrderData submitMarketSellOrder(String symbol, int quantity, String clientOrderId) {
        JSONObject payload = new JSONObject()
                .put("symbol", symbol == null ? "" : symbol.toUpperCase())
                .put("qty", quantity)
                .put("side", "sell")
                .put("type", "market")
                .put("time_in_force", "day")
                .put("client_order_id", clientOrderId == null ? "" : clientOrderId);
        String endpoint = tradingBaseUrl + "/v2/orders";
        HttpRequest request = baseRequest(endpoint)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();
        return executeOrderSubmission(request, payload, endpoint, symbol, clientOrderId, "sell", "market", BigDecimal.ZERO);
    }

    @Override
    public AlpacaOrderData submitTrailingStopSellOrder(
            String symbol,
            int quantity,
            BigDecimal trailPercent,
            BigDecimal trailPrice,
            String clientOrderId
    ) {
        JSONObject payload = new JSONObject()
                .put("symbol", symbol == null ? "" : symbol.toUpperCase())
                .put("qty", quantity)
                .put("side", "sell")
                .put("type", "trailing_stop")
                .put("time_in_force", "day")
                .put("client_order_id", clientOrderId == null ? "" : clientOrderId);
        BigDecimal normalizedTrailPercent = Monetary.round(trailPercent);
        BigDecimal normalizedTrailPrice = Monetary.round(trailPrice);
        if (normalizedTrailPercent.compareTo(BigDecimal.ZERO) > 0) {
            payload.put("trail_percent", normalizedTrailPercent.toPlainString());
        } else {
            payload.put("trail_price", normalizedTrailPrice.toPlainString());
        }
        String endpoint = tradingBaseUrl + "/v2/orders";
        HttpRequest request = baseRequest(endpoint)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();
        return executeOrderSubmission(request, payload, endpoint, symbol, clientOrderId, "sell", "trailing_stop", BigDecimal.ZERO);
    }

    @Override
    public Optional<AlpacaOrderData> getOrder(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return Optional.empty();
        }
        String endpoint = tradingBaseUrl + "/v2/orders/" + orderId;
        HttpRequest request = baseRequest(endpoint).GET().build();
        HttpResponse<String> response = sendReadWithRetry(request, "getOrder");
        if (response.statusCode() == 404) {
            // The one answer that really means "the broker has no such order".
            return Optional.empty();
        }
        // Anything else that is not a success is "could not find out", never "no such order": treating a
        // rate limit as a missing order is what made the engine place a replacement for a live order.
        requireSuccess(response, "order " + orderId);
        return Optional.of(toOrderData(parseObject(response.body())));
    }

    @Override
    public List<AlpacaOrderData> getOpenOrders(String symbol) {
        String endpoint = buildOpenOrdersEndpoint(symbol);
        return fetchOpenOrders(endpoint);
    }

    @Override
    public List<AlpacaOrderData> getOpenOrders() {
        return fetchOpenOrders(buildOpenOrdersEndpoint(null));
    }

    @Override
    public List<AlpacaOrderData> getOrderHistory(String symbol, Instant after) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        String endpoint = tradingBaseUrl + "/v2/orders?status=all&limit=500&direction=desc&symbols="
                + URLEncoder.encode(symbol.trim().toUpperCase(), StandardCharsets.UTF_8)
                + (after == null ? "" : "&after=" + URLEncoder.encode(after.toString(), StandardCharsets.UTF_8));
        return fetchOpenOrders(endpoint);
    }

    @Override
    public boolean cancelOrder(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return false;
        }
        String endpoint = tradingBaseUrl + "/v2/orders/" + orderId;
        HttpRequest request = baseRequest(endpoint).DELETE().build();
        try {
            logRequest("DELETE", endpoint, null);
            HttpResponse<String> response = sendTracked(request);
            recordRequestId("cancelOrder", "DELETE", endpoint, response);
            logResponse("DELETE", endpoint, response.statusCode(), response.body());
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to cancel order " + orderId, ex);
            return false;
        }
    }

    /**
     * Closes the whole position with a market order, fractions included. A refusal comes back as an order
     * with no id and the broker's answer as its raw JSON.
     */
    public AlpacaOrderData liquidatePosition(String symbol) {
        String endpoint = tradingBaseUrl + "/v2/positions/" + URLEncoder.encode(symbol.toUpperCase(), StandardCharsets.UTF_8);
        HttpRequest request = baseRequest(endpoint).DELETE().build();
        try {
            logRequest("DELETE", endpoint, null);
            HttpResponse<String> response = sendTracked(request);
            recordRequestId("liquidatePosition", "DELETE", endpoint, response);
            String body = response.body() == null ? "{}" : response.body();
            logResponse("DELETE", endpoint, response.statusCode(), body);
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return toOrderData(parseObject(body));
            }
            return new AlpacaOrderData("", "", symbol, "", "market", Monetary.zero(), Monetary.zero(),
                    Monetary.zero(), "api_error", parseObject(body).toString(), null);
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to close position " + symbol, ex);
            return AlpacaOrderData.transportFailure(ex.getMessage());
        }
    }

    @Override
    public Optional<AlpacaPositionData> getPosition(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return Optional.empty();
        }
        String endpoint = tradingBaseUrl + "/v2/positions/" + URLEncoder.encode(symbol.toUpperCase(), StandardCharsets.UTF_8);
        HttpRequest request = baseRequest(endpoint).GET().build();
        HttpResponse<String> response = sendReadWithRetry(request, "getPosition");
        if (response.statusCode() == 404) {
            // The one answer that really means "no such position".
            return Optional.empty();
        }
        requireSuccess(response, "position " + symbol);
        try {
            JSONObject json = new JSONObject(response.body() == null ? "{}" : response.body());
            return Optional.of(new AlpacaPositionData(
                    json.optString("symbol", ""),
                    parseMoney(json.optString("qty", "0")),
                    parseMoney(json.optString("avg_entry_price", "0")),
                    parseMoney(json.optString("current_price", "0")),
                    json.toString()
            ));
        } catch (Exception ex) {
            throw new BrokerUnavailableException("Unreadable position response for " + symbol, ex);
        }
    }

    @Override
    public List<AlpacaPositionData> getPositions() {
        String endpoint = tradingBaseUrl + "/v2/positions";
        HttpRequest request = baseRequest(endpoint).GET().build();
        String body = executeReadStrict(request, "getPositions");
        List<AlpacaPositionData> result = new ArrayList<>();
        try {
            JSONArray json = new JSONArray(body);
            for (int i = 0; i < json.length(); i++) {
                JSONObject item = json.optJSONObject(i);
                if (item != null) {
                    result.add(new AlpacaPositionData(
                            item.optString("symbol", ""),
                            parseMoney(item.optString("qty", "0")),
                            parseMoney(item.optString("avg_entry_price", "0")),
                            parseMoney(item.optString("current_price", "0")),
                            item.toString()
                    ));
                }
            }
        } catch (Exception ex) {
            throw new BrokerUnavailableException("Unreadable positions response", ex);
        }
        return result;
    }

    private static final long BUYING_POWER_TTL_MILLIS = 10_000L;
    private volatile BigDecimal cachedBuyingPower;
    private volatile long cachedBuyingPowerAtMillis;

    @Override
    public Optional<BigDecimal> getBuyingPower() {
        long now = System.currentTimeMillis();
        BigDecimal cached = cachedBuyingPower;
        if (cached != null && now - cachedBuyingPowerAtMillis < BUYING_POWER_TTL_MILLIS) {
            return Optional.of(cached);
        }
        // Waiting strategies all ask every poll; one account read serves them for a few seconds.
        HttpRequest request = baseRequest(tradingBaseUrl + "/v2/account").GET().build();
        Optional<String> body = executeBody(request);
        if (body.isEmpty()) {
            return Optional.empty();
        }
        try {
            JSONObject json = new JSONObject(body.get());
            if (!json.has("buying_power")) {
                return Optional.empty();
            }
            BigDecimal buyingPower = Monetary.round(parseMoney(json.optString("buying_power", "0")));
            cachedBuyingPower = buyingPower;
            cachedBuyingPowerAtMillis = now;
            return Optional.of(buyingPower);
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to parse buying power", ex);
            return Optional.empty();
        }
    }

    @Override
    public void reserveBuyingPower(BigDecimal cost) {
        BigDecimal cached = cachedBuyingPower;
        if (cached != null && cost != null && cost.signum() > 0) {
            cachedBuyingPower = cached.subtract(cost).max(BigDecimal.ZERO);
        }
    }

    @Override
    public Optional<BigDecimal> getAvailableFunds() {
        String endpoint = tradingBaseUrl + "/v2/account";
        HttpRequest request = baseRequest(endpoint).GET().build();
        Optional<String> body = executeBody(request);
        if (body.isEmpty()) {
            return Optional.empty();
        }
        try {
            JSONObject json = new JSONObject(body.get());
            BigDecimal funds = AlpacaAccountFundsParser.availableFunds(json);
            return Optional.of(Monetary.round(funds));
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to parse account funds", ex);
            return Optional.empty();
        }
    }

    @Override
    public Optional<AlpacaAccountEquity> getAccountEquity() {
        HttpRequest request = baseRequest(tradingBaseUrl + "/v2/account").GET().build();
        Optional<String> body = executeBody(request);
        if (body.isEmpty()) {
            return Optional.empty();
        }
        try {
            return AlpacaAccountFundsParser.equity(new JSONObject(body.get()));
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to parse account equity", ex);
            return Optional.empty();
        }
    }

    @Override
    public List<EquityPoint> getPortfolioHistory(String period, String timeframe) {
        String endpoint = tradingBaseUrl + "/v2/account/portfolio/history?period="
                + URLEncoder.encode(period, StandardCharsets.UTF_8)
                + "&timeframe=" + URLEncoder.encode(timeframe, StandardCharsets.UTF_8);
        Optional<String> body = executeBody(baseRequest(endpoint).GET().build());
        if (body.isEmpty()) {
            return List.of();
        }
        try {
            return AlpacaPortfolioHistoryParser.points(new JSONObject(body.get()));
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to parse portfolio history", ex);
            return List.of();
        }
    }

    @Override
    public BigDecimal getLatestPrice(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return Monetary.zero();
        }
        String endpoint = dataBaseUrl + "/v2/stocks/" + URLEncoder.encode(symbol.toUpperCase(), StandardCharsets.UTF_8) + "/trades/latest";
        HttpRequest request = baseRequest(endpoint).GET().build();
        Optional<String> body = executeBody(request);
        if (body.isEmpty()) {
            return Monetary.zero();
        }
        try {
            JSONObject json = new JSONObject(body.get());
            JSONObject trade = json.optJSONObject("trade");
            if (trade == null) {
                return Monetary.zero();
            }
            Object price = trade.opt("p");
            return parseMoney(price == null ? "0" : String.valueOf(price));
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to parse latest price", ex);
            return Monetary.zero();
        }
    }

    public Map<String, BigDecimal> getLatestPrices(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return Map.of();
        }
        LinkedHashSet<String> normalizedSymbols = new LinkedHashSet<>();
        for (String symbol : symbols) {
            if (symbol != null && !symbol.isBlank()) {
                normalizedSymbols.add(symbol.trim().toUpperCase());
            }
        }
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        for (String body : fetchSymbolBatchBodies("/v2/stocks/trades/latest", List.copyOf(normalizedSymbols))) {
            try {
                JSONObject trades = new JSONObject(body).optJSONObject("trades");
                if (trades == null) {
                    continue;
                }
                for (String symbol : normalizedSymbols) {
                    JSONObject trade = trades.optJSONObject(symbol);
                    if (trade == null) {
                        continue;
                    }
                    Object price = trade.opt("p");
                    BigDecimal parsed = parseMoney(price == null ? "0" : String.valueOf(price));
                    if (parsed.compareTo(BigDecimal.ZERO) > 0) {
                        prices.put(symbol, parsed);
                    }
                }
            } catch (Exception ex) {
                LOGGER.log(Level.WARNING, "Failed to parse batch latest prices", ex);
            }
        }
        return prices;
    }

    @Override
    public Map<String, MarketBar> getDailySnapshots(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return Map.of();
        }
        LinkedHashSet<String> normalizedSymbols = new LinkedHashSet<>();
        for (String symbol : symbols) {
            if (symbol != null && !symbol.isBlank()) {
                normalizedSymbols.add(symbol.trim().toUpperCase());
            }
        }
        if (normalizedSymbols.isEmpty()) {
            return Map.of();
        }
        Map<String, MarketBar> result = new LinkedHashMap<>();
        for (String body : fetchSymbolBatchBodies("/v2/stocks/snapshots", List.copyOf(normalizedSymbols))) {
            try {
                JSONObject json = new JSONObject(body);
                // Multi-symbol snapshots come back keyed by symbol at the top level; some responses
                // nest them under "snapshots". Accept either shape.
                JSONObject snapshots = json.optJSONObject("snapshots");
                JSONObject source = snapshots != null ? snapshots : json;
                for (String symbol : normalizedSymbols) {
                    JSONObject snapshot = source.optJSONObject(symbol);
                    if (snapshot == null) {
                        continue;
                    }
                    JSONObject dailyBar = snapshot.optJSONObject("dailyBar");
                    if (dailyBar == null) {
                        continue;
                    }
                    result.put(symbol, new MarketBar(
                            symbol,
                            dailyBar.optString("t", ""),
                            parseMoneyValue(dailyBar.opt("o")),
                            parseMoneyValue(dailyBar.opt("h")),
                            parseMoneyValue(dailyBar.opt("l")),
                            parseMoneyValue(dailyBar.opt("c")),
                            parseMoneyValue(dailyBar.opt("v"))
                    ));
                }
            } catch (Exception ex) {
                LOGGER.log(Level.WARNING, "Failed to parse batch daily snapshots", ex);
            }
        }
        return result;
    }

    /** Symbols per market-data request: keeps the URL short and limits what one bad symbol can take down. */
    private static final int BATCH_SYMBOL_LIMIT = 100;

    /**
     * Fetches a multi-symbol market-data endpoint in chunks. Alpaca answers 400 for the whole request when
     * any one symbol is not a valid asset (a CVR or delisted identifier), which would blank the price and
     * Open/Low/High columns for every row. A rejected chunk is therefore split to isolate the offender, so
     * only that symbol goes without data. Network and server failures are not split: they would fail again.
     */
    private List<String> fetchSymbolBatchBodies(String path, List<String> symbols) {
        List<String> bodies = new ArrayList<>();
        for (int from = 0; from < symbols.size(); from += BATCH_SYMBOL_LIMIT) {
            collectSymbolBatchBodies(path, symbols.subList(from, Math.min(symbols.size(), from + BATCH_SYMBOL_LIMIT)), bodies);
        }
        return bodies;
    }

    private void collectSymbolBatchBodies(String path, List<String> chunk, List<String> bodies) {
        String endpoint = dataBaseUrl + path + "?symbols="
                + URLEncoder.encode(String.join(",", chunk), StandardCharsets.UTF_8);
        boolean[] rejected = {false};
        Optional<String> body = executeBody(baseRequest(endpoint).GET().build(), rejected);
        if (body.isPresent()) {
            bodies.add(body.get());
            return;
        }
        if (!rejected[0] || chunk.size() < 2) {
            if (rejected[0]) {
                LOGGER.warning("Alpaca rejected market-data symbol " + chunk.get(0) + "; skipping it.");
            }
            return;
        }
        int mid = chunk.size() / 2;
        collectSymbolBatchBodies(path, chunk.subList(0, mid), bodies);
        collectSymbolBatchBodies(path, chunk.subList(mid, chunk.size()), bodies);
    }

    @Override
    public List<MarketBar> getDailyBars(String symbol, LocalDate startDate, LocalDate endDate) {
        if (symbol == null || symbol.isBlank() || startDate == null || endDate == null) {
            return List.of();
        }
        String upperSymbol = symbol.trim().toUpperCase();
        String endpoint = dataBaseUrl + "/v2/stocks/"
                + URLEncoder.encode(upperSymbol, StandardCharsets.UTF_8)
                + "/bars?timeframe=1Day&start=" + DateTimeFormatter.ISO_LOCAL_DATE.format(startDate)
                + "&end=" + DateTimeFormatter.ISO_LOCAL_DATE.format(endDate)
                + "&limit=10&feed=iex";
        HttpRequest request = baseRequest(endpoint).GET().build();
        Optional<String> body = executeBody(request);
        if (body.isEmpty()) {
            return List.of();
        }
        try {
            JSONObject json = new JSONObject(body.get());
            JSONArray bars = json.optJSONArray("bars");
            if (bars == null) {
                return List.of();
            }
            List<MarketBar> result = new ArrayList<>();
            for (int i = 0; i < bars.length(); i++) {
                JSONObject bar = bars.optJSONObject(i);
                if (bar != null) {
                    result.add(new MarketBar(
                            upperSymbol,
                            bar.optString("t", ""),
                            parseMoneyValue(bar.opt("o")),
                            parseMoneyValue(bar.opt("h")),
                            parseMoneyValue(bar.opt("l")),
                            parseMoneyValue(bar.opt("c")),
                            parseMoneyValue(bar.opt("v"))
                    ));
                }
            }
            return result;
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to parse daily bars", ex);
            return List.of();
        }
    }

    @Override
    public boolean supportsOvernightSession(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return false;
        }
        String upperSymbol = symbol.trim().toUpperCase();
        CachedOvernightEligibility cached = overnightEligibilityCache.get(upperSymbol);
        Instant now = Instant.now();
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return cached.eligible();
        }

        String endpoint = tradingBaseUrl + "/v2/assets/" + URLEncoder.encode(upperSymbol, StandardCharsets.UTF_8);
        HttpRequest request = baseRequest(endpoint).GET().build();
        Optional<String> body = executeBody(request);
        if (body.isEmpty()) {
            return cacheAndReturnOvernightEligibility(upperSymbol, false, now);
        }
        try {
            JSONObject json = new JSONObject(body.get());
            boolean tradable = json.optBoolean("tradable", false);
            String status = json.optString("status", "");
            JSONArray attributes = json.optJSONArray("attributes");
            boolean has24x5 = false;
            if (attributes != null) {
                for (int i = 0; i < attributes.length(); i++) {
                    String attribute = attributes.optString(i, "");
                    if ("24_5".equalsIgnoreCase(attribute)) {
                        has24x5 = true;
                        break;
                    }
                }
            }
            boolean eligible = tradable && has24x5 && (status.isBlank() || "active".equalsIgnoreCase(status));
            return cacheAndReturnOvernightEligibility(upperSymbol, eligible, now);
        } catch (Exception ex) {
            LOGGER.log(Level.FINE, "Failed parsing asset metadata for overnight eligibility: " + upperSymbol, ex);
            return cacheAndReturnOvernightEligibility(upperSymbol, false, now);
        }
    }

    private AlpacaOrderData submitLimitOrder(
            String symbol,
            int quantity,
            BigDecimal limitPrice,
            String clientOrderId,
            String side,
            TimeInForce timeInForce
    ) {
        TimeInForce tif = timeInForce == null ? TimeInForce.DAY : timeInForce;
        JSONObject payload = new JSONObject()
                .put("symbol", symbol == null ? "" : symbol.toUpperCase())
                .put("qty", quantity)
                .put("side", side)
                .put("type", "limit")
                .put("time_in_force", tif.brokerValue())
                .put("limit_price", Monetary.round(limitPrice).toPlainString())
                .put("client_order_id", clientOrderId == null ? "" : clientOrderId);
        if (extendedHoursEnabled) {
            payload.put("extended_hours", true);
        }
        String endpoint = tradingBaseUrl + "/v2/orders";
        HttpRequest request = baseRequest(endpoint)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();

        return executeOrderSubmission(request, payload, endpoint, symbol, clientOrderId, side, "limit", Monetary.round(limitPrice));
    }

    private AlpacaOrderData executeOrderSubmission(
            HttpRequest request,
            JSONObject payload,
            String endpoint,
            String symbol,
            String clientOrderId,
            String side,
            String orderType,
            BigDecimal limitPrice
    ) {

        try {
            logRequest("POST", endpoint, payload.toString());
            HttpResponse<String> response = sendTracked(request);
            // A 429 means Alpaca refused the order without accepting it, so resending is safe (and the
            // unique client_order_id would make the broker reject a true duplicate anyway). Sending a
            // batch of picks back to back used to fail four of six with "Rate limit exceeded".
            for (int attempt = 1; response.statusCode() == 429 && RateLimitBackoff.hasAttemptsLeft(attempt); attempt++) {
                long delay = RateLimitBackoff.delayMillis(attempt);
                LOGGER.info("Alpaca rate limited the " + side + " order for " + symbol + "; retrying in " + delay + "ms.");
                orderRetrySleeper.sleep(delay);
                response = sendTracked(request);
            }
            recordRequestId("submitOrder", "POST", endpoint, response);
            String body = response.body() == null ? "{}" : response.body();
            logResponse("POST", endpoint, response.statusCode(), body, ApiLogPolicy.orderContext(payload));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                JSONObject error = parseObject(body);
                String brokerStatus = error.optString("status", "");
                if (brokerStatus == null || brokerStatus.isBlank()) {
                    brokerStatus = "api_error";
                }
                return new AlpacaOrderData(
                        "",
                        clientOrderId,
                        symbol,
                        side,
                        orderType,
                        Monetary.round(limitPrice),
                        Monetary.zero(),
                        Monetary.zero(),
                        brokerStatus,
                        error.toString(),
                        null
                );
            }
            return toOrderData(parseObject(body));
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "Failed to submit order", ex);
            return AlpacaOrderData.transportFailure(ex.getMessage());
        }
    }

    private HttpRequest.Builder baseRequest(String endpoint) {
        return HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(15))
                .header("APCA-API-KEY-ID", apiKey)
                .header("APCA-API-SECRET-KEY", secretKey);
    }

    /** Waits between order retries; replaceable so tests do not sleep. */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    Sleeper orderRetrySleeper = Thread::sleep;

    /** Sends a request while recording it in {@link ApiCallMetrics} for the network-usage view. */
    HttpResponse<String> sendTracked(HttpRequest request) throws java.io.IOException, InterruptedException {
        // Paced per account and host so a burst of polls cannot exceed Alpaca's per-minute allowance.
        RequestThrottle.shared(request.uri().getHost() + "|" + apiKey).acquire(!"GET".equals(request.method()));
        ApiActivity.begin();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            ApiCallMetrics.record(response.statusCode() < 500);
            return response;
        } catch (java.io.IOException | InterruptedException ex) {
            ApiCallMetrics.record(false);
            throw ex;
        } finally {
            ApiActivity.end();
        }
    }

    /**
     * Sends a read, backing off and retrying while Alpaca rate limits it. Returns the last response;
     * a transport failure is thrown as {@link BrokerUnavailableException}.
     */
    private HttpResponse<String> sendReadWithRetry(HttpRequest request, String callName) {
        try {
            logRequest(request.method(), request.uri().toString(), null);
            HttpResponse<String> response = sendTracked(request);
            for (int attempt = 1; response.statusCode() == 429 && RateLimitBackoff.hasAttemptsLeft(attempt); attempt++) {
                long delay = RateLimitBackoff.delayMillis(attempt);
                LOGGER.info("Alpaca rate limited " + callName + "; retrying in " + delay + "ms.");
                orderRetrySleeper.sleep(delay);
                response = sendTracked(request);
            }
            recordRequestId(callName, request.method(), request.uri().toString(), response);
            logResponse(request.method(), request.uri().toString(), response.statusCode(), response.body());
            return response;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BrokerUnavailableException(callName + " interrupted", ex);
        } catch (java.io.IOException ex) {
            throw new BrokerUnavailableException(callName + " failed: " + ex.getMessage(), ex);
        }
    }

    private static void requireSuccess(HttpResponse<String> response, String what) {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new BrokerUnavailableException("Alpaca answered " + response.statusCode() + " reading " + what);
        }
    }

    /** A read whose failure must never be mistaken for an empty answer. */
    private String executeReadStrict(HttpRequest request, String callName) {
        HttpResponse<String> response = sendReadWithRetry(request, callName);
        requireSuccess(response, callName);
        return response.body() == null ? "[]" : response.body();
    }

    private Optional<String> executeBody(HttpRequest request) {
        return executeBody(request, null);
    }

    /** @param clientRejected when non-null, element 0 is set true if the server answered with a 4xx status */
    private Optional<String> executeBody(HttpRequest request, boolean[] clientRejected) {
        try {
            logRequest(request.method(), request.uri().toString(), null);
            HttpResponse<String> response = sendTracked(request);
            recordRequestId("executeBody", request.method(), request.uri().toString(), response);
            logResponse(request.method(), request.uri().toString(), response.statusCode(), response.body());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                if (clientRejected != null && response.statusCode() >= 400 && response.statusCode() < 500
                        && response.statusCode() != 429) {
                    clientRejected[0] = true;
                }
                return Optional.empty();
            }
            return Optional.ofNullable(response.body());
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "HTTP call failed", ex);
            return Optional.empty();
        }
    }

    private String buildOpenOrdersEndpoint(String symbol) {
        String endpoint = tradingBaseUrl + "/v2/orders?status=open&direction=desc&limit=200";
        if (symbol != null && !symbol.isBlank()) {
            endpoint += "&symbols=" + URLEncoder.encode(symbol.toUpperCase(), StandardCharsets.UTF_8);
        }
        return endpoint;
    }

    private List<AlpacaOrderData> fetchOpenOrders(String endpoint) {
        HttpRequest request = baseRequest(endpoint).GET().build();
        String body = executeReadStrict(request, "getOrders");
        List<AlpacaOrderData> result = new ArrayList<>();
        try {
            JSONArray json = new JSONArray(body);
            for (int i = 0; i < json.length(); i++) {
                JSONObject item = json.optJSONObject(i);
                if (item != null) {
                    result.add(toOrderData(item));
                }
            }
        } catch (Exception ex) {
            throw new BrokerUnavailableException("Unreadable orders response", ex);
        }
        return result;
    }

    private Optional<JSONObject> executeJson(HttpRequest request) {
        return executeBody(request).map(this::parseObject);
    }

    private void logRequest(String method, String endpoint, String body) {
        Level level = ApiLogPolicy.requestLevel(method);
        if (!LOGGER.isLoggable(level)) {
            return;
        }
        String suffix = ApiRequestLogConfig.isVerboseJsonLogging() && body != null && !body.isBlank()
                ? System.lineSeparator() + "body=" + formatBodyForLog(body)
                : "";
        LOGGER.log(level, () -> "Request: " + method + " " + ApiLogUrls.readable(endpoint) + suffix);
    }

    /** Errors only: a successful response adds nothing a call counter does not already say. */
    private void logResponse(String method, String endpoint, int statusCode, String body) {
        logResponse(method, endpoint, statusCode, body, "");
    }

    private void logResponse(String method, String endpoint, int statusCode, String body, String context) {
        if (!ApiLogPolicy.shouldLogResponse(endpoint, statusCode)) {
            return;
        }
        Level level = ApiLogPolicy.responseLevel(statusCode);
        if (LOGGER.isLoggable(level)) {
            LOGGER.log(level, () -> ApiLogPolicy.errorLine(
                    method, endpoint, statusCode, ApiLogPolicy.lastRequestId(), body, context));
        }
    }

    private String formatBodyForLog(String body) {
        if (body == null || body.isBlank()) {
            return "<empty>";
        }
        String pretty = tryPrettyJson(body);
        int maxLength = 4000;
        return pretty.length() <= maxLength ? pretty : pretty.substring(0, maxLength) + System.lineSeparator() + "...";
    }

    private String tryPrettyJson(String body) {
        String trimmed = body == null ? "" : body.trim();
        try {
            if (trimmed.startsWith("{")) {
                return new JSONObject(trimmed).toString(2);
            }
            if (trimmed.startsWith("[")) {
                return new JSONArray(trimmed).toString(2);
            }
        } catch (Exception ignored) {
            // Fall through to plain text formatting for non-JSON or malformed content.
        }
        return trimmed.replaceAll("\\s+", " ").trim();
    }

    private void recordRequestId(String source, String method, String endpoint, HttpResponse<String> response) {
        String requestId = response.headers().firstValue(REQUEST_ID_HEADER).orElse("");
        // Kept for support and traced on errors; no longer a log line per call.
        ApiLogPolicy.rememberRequestId(requestId);
        if (!requestId.isBlank()) {
            requestIdStore.record(source, method, endpoint, requestId);
        }
    }

    private JSONObject parseObject(String body) {
        try {
            return new JSONObject(body == null ? "{}" : body);
        } catch (Exception ex) {
            return new JSONObject();
        }
    }

    private AlpacaOrderData toOrderData(JSONObject json) {
        String status = json.optString("status", "unknown");
        Instant submittedAt = parseInstant(json.optString("submitted_at", ""));
        if (submittedAt == null) {
            submittedAt = parseInstant(json.optString("created_at", ""));
        }
        return new AlpacaOrderData(
                json.optString("id", ""),
                json.optString("client_order_id", ""),
                json.optString("symbol", ""),
                json.optString("side", ""),
                json.optString("type", ""),
                parseMoney(json.optString("limit_price", "0")),
                parseMoney(json.optString("filled_avg_price", "0")),
                parseMoney(json.optString("filled_qty", "0")),
                status,
                json.toString(),
                submittedAt
        );
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank() || "null".equalsIgnoreCase(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception ex) {
            return null;
        }
    }

    private BigDecimal parseMoney(String value) {
        if (value == null || value.isBlank() || "null".equalsIgnoreCase(value)) {
            return Monetary.zero();
        }
        try {
            return Monetary.round(new BigDecimal(value));
        } catch (NumberFormatException ex) {
            return Monetary.zero();
        }
    }

    private BigDecimal parseMoneyValue(Object value) {
        return parseMoney(value == null ? "0" : String.valueOf(value));
    }

    private String normalizeBaseUrl(String value) {
        String url = value == null ? "" : value.trim();
        if (url.endsWith("/")) {
            return url.substring(0, url.length() - 1);
        }
        return url;
    }

    private boolean cacheAndReturnOvernightEligibility(String symbol, boolean eligible, Instant now) {
        overnightEligibilityCache.put(symbol, new CachedOvernightEligibility(eligible, now.plus(ASSET_METADATA_TTL)));
        return eligible;
    }

    private record CachedOvernightEligibility(boolean eligible, Instant expiresAt) {
    }
}
