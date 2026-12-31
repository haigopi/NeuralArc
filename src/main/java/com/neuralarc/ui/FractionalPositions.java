package com.neuralarc.ui;

import com.neuralarc.api.AlpacaPositionData;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * The broker positions smaller than one share, and what closing them would bring in. The app trades
 * whole shares, so these have no strategy row that could ever sell them.
 *
 * <p>Figures are read from the broker's own answer: rounding to two decimals, as positions are
 * elsewhere, would turn a fraction like 0.004 into nothing.
 */
final class FractionalPositions {
    private FractionalPositions() {
    }

    /**
     * @param quantity signed; negative is a short fraction that closing buys back
     * @param value signed market value: what closing pays in (negative: costs)
     * @param pnl gain or loss closing would book at the current price
     */
    record Row(String symbol, BigDecimal quantity, BigDecimal price, BigDecimal value, BigDecimal pnl) {
    }

    record Totals(BigDecimal value, BigDecimal pnl) {
    }

    static List<Row> from(List<AlpacaPositionData> positions) {
        return positions.stream()
                .map(FractionalPositions::row)
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(Row::symbol))
                .toList();
    }

    static Totals totals(List<Row> rows) {
        BigDecimal value = BigDecimal.ZERO;
        BigDecimal pnl = BigDecimal.ZERO;
        for (Row row : rows) {
            value = value.add(row.value());
            pnl = pnl.add(row.pnl());
        }
        return new Totals(value, pnl);
    }

    static String money(BigDecimal amount) {
        BigDecimal cents = amount.setScale(2, RoundingMode.HALF_UP);
        return (cents.signum() < 0 ? "-$" : "$") + cents.abs().toPlainString();
    }

    static String summary(List<Row> selected) {
        if (selected.isEmpty()) {
            return "Nothing selected.";
        }
        Totals totals = totals(selected);
        String result = totals.pnl().setScale(2, RoundingMode.HALF_UP).signum() < 0 ? "a loss of " : "a gain of ";
        return "Closing " + selected.size() + " position(s): about " + money(totals.value())
                + " back, " + result + money(totals.pnl().abs()) + ".";
    }

    private static Row row(AlpacaPositionData position) {
        JSONObject json = parse(position.rawJson());
        BigDecimal quantity = number(json, "qty", position.quantity());
        if (position.symbol().isBlank() || quantity.signum() == 0 || quantity.abs().compareTo(BigDecimal.ONE) >= 0) {
            return null;
        }
        BigDecimal price = number(json, "current_price", position.marketPrice());
        BigDecimal value = number(json, "market_value", price.multiply(quantity));
        BigDecimal pnl = number(json, "unrealized_pl", price.subtract(position.avgEntryPrice()).multiply(quantity));
        return new Row(position.symbol(), quantity, price, value, pnl);
    }

    private static JSONObject parse(String raw) {
        try {
            return new JSONObject(raw);
        } catch (JSONException ex) {
            return new JSONObject();
        }
    }

    private static BigDecimal number(JSONObject json, String key, BigDecimal fallback) {
        try {
            String text = json.optString(key, "").trim();
            return text.isEmpty() || "null".equals(text) ? fallback : new BigDecimal(text);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
