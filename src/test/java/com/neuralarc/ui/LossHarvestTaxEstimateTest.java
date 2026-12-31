package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LossHarvestTaxEstimateTest {
    private static LossHarvestTaxEstimate.Line line(List<LossHarvestTaxEstimate.Line> lines, String label) {
        return lines.stream().filter(line -> line.rate().label().equals(label)).findFirst().orElseThrow();
    }

    @Test
    void showsTaxWithAndWithoutHarvestingAtEachRate() {
        List<LossHarvestTaxEstimate.Line> lines =
                LossHarvestTaxEstimate.estimate(new BigDecimal("1000"), new BigDecimal("400"));

        assertEquals(new BigDecimal("240.00"), line(lines, "24%").taxWithoutHarvest());
        assertEquals(new BigDecimal("144.00"), line(lines, "24%").taxWithHarvest());
        assertEquals(new BigDecimal("96.00"), line(lines, "24%").saved());
        assertEquals(new BigDecimal("150.00"), line(lines, "15% LT").taxWithoutHarvest());
        assertEquals(new BigDecimal("60.00"), line(lines, "15% LT").saved());
        assertEquals(9, lines.size());
    }

    @Test
    void lossesBeyondTheGainsSaveNothingExtra() {
        LossHarvestTaxEstimate.Line top = line(
                LossHarvestTaxEstimate.estimate(new BigDecimal("100"), new BigDecimal("500")), "37%");

        assertEquals(new BigDecimal("0.00"), top.taxWithHarvest());
        assertEquals(new BigDecimal("37.00"), top.saved());
    }

    @Test
    void noGainsMeansNoTaxAndNoSaving() {
        for (LossHarvestTaxEstimate.Line line : LossHarvestTaxEstimate.estimate(new BigDecimal("-50"), null)) {
            assertEquals(0, line.taxWithoutHarvest().signum());
            assertEquals(0, line.saved().signum());
        }
    }

    @Test
    void withoutHarvestingTheTaxIsUnchanged() {
        LossHarvestTaxEstimate.Line line = line(
                LossHarvestTaxEstimate.estimate(new BigDecimal("200"), BigDecimal.ZERO), "22%");

        assertTrue(line.taxWithHarvest().compareTo(line.taxWithoutHarvest()) == 0);
    }
}
