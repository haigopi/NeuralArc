package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The loss-harvest FAQ quotes real numbers; this fails when the behaviour changes and the FAQ does not. */
class LossHarvestFaqTest {
    private static String faqText() throws Exception {
        Field field = HelpDialog.class.getDeclaredField("CUSTOMER_FAQS");
        field.setAccessible(true);
        List<String> entries = new ArrayList<>();
        for (String[] entry : (String[][]) field.get(null)) {
            if (entry[0].startsWith("Loss Harvesting - ")) {
                entries.add(entry[0] + "\n" + entry[1]);
            }
        }
        assertEquals(5, entries.size());
        return String.join("\n\n", entries);
    }

    @Test
    void quotesTheRealWindowAndMinimumLoss() throws Exception {
        String text = faqText();

        assertTrue(text.contains("the 25th to the 31st"));
        assertEquals(25, LossHarvestWindow.FIRST_DAY);
        assertTrue(text.contains("Losses under $" + LossHarvestPlanner.MIN_LOSS.stripTrailingZeros().toPlainString() + " are never recommended"));
    }

    @Test
    void pointsAtTheMenuEntryThatExists() throws Exception {
        assertTrue(faqText().contains("Harvest Tax Losses"));
    }

    @Test
    void namesTheQuickWaysIn() throws Exception {
        String text = faqText();

        assertTrue(text.contains("Ctrl+Alt+H"));
        assertTrue(text.contains(RiskDashboardDialog.HARVEST_BUTTON_TEXT));
    }

    @Test
    void quotesTheRealConvictionThresholds() throws Exception {
        String text = faqText();

        assertTrue(text.contains(com.neuralarc.analytics.HoldConviction.HIGH_AT + " or more is high conviction"));
        assertTrue(text.contains(com.neuralarc.analytics.HoldConviction.LOW_AT + " or less is low conviction"));
        assertTrue(text.contains("weakest conviction first"));
    }

    @Test
    void quotesTheRealWashSaleWindow() throws Exception {
        assertTrue(faqText().contains("within " + com.neuralarc.service.WashSaleLedger.WINDOW_DAYS + " days"));
    }
}
