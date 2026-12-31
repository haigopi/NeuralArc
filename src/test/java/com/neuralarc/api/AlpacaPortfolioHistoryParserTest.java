package com.neuralarc.api;

import com.neuralarc.model.EquityPoint;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AlpacaPortfolioHistoryParserTest {
    @Test
    void readsFundedPointsAndSkipsNullAndZeroEquity() {
        List<EquityPoint> points = AlpacaPortfolioHistoryParser.points(new JSONObject("""
                {"timestamp":[100,200,300,400],"equity":[0,null,1000.5,1010]}"""));

        assertEquals(List.of(
                new EquityPoint(Instant.ofEpochSecond(300), new BigDecimal("1000.50")),
                new EquityPoint(Instant.ofEpochSecond(400), new BigDecimal("1010.00"))), points);
    }

    @Test
    void aResponseWithoutTheArraysHasNoPoints() {
        assertTrue(AlpacaPortfolioHistoryParser.points(new JSONObject("{}")).isEmpty());
    }
}
