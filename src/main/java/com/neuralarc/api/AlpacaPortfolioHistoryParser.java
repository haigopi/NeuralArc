package com.neuralarc.api;

import com.neuralarc.model.EquityPoint;
import com.neuralarc.util.Monetary;
import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Reads Alpaca's {@code /v2/account/portfolio/history} response: parallel timestamp and equity arrays. */
final class AlpacaPortfolioHistoryParser {
    private AlpacaPortfolioHistoryParser() {
    }

    /**
     * The funded points in time order. Null and zero equity are skipped: Alpaca reports them for the time
     * before the account had money, and plotting them would draw a false crash to $0.
     */
    static List<EquityPoint> points(JSONObject json) {
        JSONArray times = json.optJSONArray("timestamp");
        JSONArray equities = json.optJSONArray("equity");
        List<EquityPoint> points = new ArrayList<>();
        if (times == null || equities == null) {
            return points;
        }
        for (int i = 0; i < Math.min(times.length(), equities.length()); i++) {
            if (equities.isNull(i)) {
                continue;
            }
            BigDecimal equity = new BigDecimal(equities.get(i).toString());
            if (equity.signum() > 0) {
                points.add(new EquityPoint(Instant.ofEpochSecond(times.getLong(i)), Monetary.round(equity)));
            }
        }
        points.sort((a, b) -> a.time().compareTo(b.time()));
        return points;
    }
}
