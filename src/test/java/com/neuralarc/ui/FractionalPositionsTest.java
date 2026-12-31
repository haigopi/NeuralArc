package com.neuralarc.ui;

import com.neuralarc.api.AlpacaOrderData;
import com.neuralarc.api.AlpacaPositionData;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FractionalPositionsTest {
    private static AlpacaPositionData position(String symbol, String qty, String average, String price) {
        return new AlpacaPositionData(symbol, new BigDecimal(qty), new BigDecimal(average), new BigDecimal(price),
                "{\"qty\":\"" + qty + "\",\"current_price\":\"" + price + "\"}");
    }

    @Test
    void listsOnlyPositionsUnderOneShareEvenTinyOnes() {
        List<FractionalPositions.Row> rows = FractionalPositions.from(List.of(
                position("WHOLE", "1", "2", "2"),
                position("VRAX", "0.5", "4.00", "2.00"),
                position("BOXL", "0.004", "1.00", "1.00"),
                position("SHRT", "-0.25", "4.00", "2.00")));

        assertEquals(List.of("BOXL", "SHRT", "VRAX"), rows.stream().map(FractionalPositions.Row::symbol).toList());
    }

    @Test
    void totalsWhatClosingPaysAndLoses() {
        List<FractionalPositions.Row> rows = FractionalPositions.from(List.of(
                position("AAA", "0.5", "4.00", "2.00"),
                position("BBB", "0.5", "2.00", "3.00")));

        assertEquals("Closing 2 position(s): about $2.50 back, a loss of $0.50.", FractionalPositions.summary(rows));
        assertEquals("Nothing selected.", FractionalPositions.summary(List.of()));
    }

    @Test
    void reportsEachRefusalWithTheBrokersReason() {
        List<FractionalPositions.Row> rows = FractionalPositions.from(List.of(
                position("AAA", "0.5", "1", "1"), position("WYFL", "0.5", "1", "1")));

        FractionalPositionCloser.Outcome outcome = FractionalPositionCloser.close(rows, symbol -> new AlpacaOrderData(
                "WYFL".equals(symbol) ? "" : "ord-1", "", symbol, "sell", "market", BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, "accepted", "{\"message\":\"asset WYFL is not active\"}"), new ArrayList<String>()::add);

        assertEquals(List.of("AAA"), outcome.sent());
        assertTrue(outcome.message().contains("WYFL: asset WYFL is not active"), outcome.message());
    }
}
