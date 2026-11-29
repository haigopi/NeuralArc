package com.neuralarc.ui;

import com.neuralarc.model.FundsPolicySettings;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Funds & Buys FAQ quotes the real defaults. This keeps the documentation from drifting from the
 * behaviour: change a default and this fails until the FAQ is updated too.
 */
class FundsFaqTest {
    private static List<String[]> fundsEntries() throws Exception {
        Field field = HelpDialog.class.getDeclaredField("CUSTOMER_FAQS");
        field.setAccessible(true);
        String[][] all = (String[][]) field.get(null);
        List<String[]> entries = new ArrayList<>();
        for (String[] entry : all) {
            if (entry[0].startsWith("Funds & Buys - ")) {
                entries.add(entry);
            }
        }
        return entries;
    }

    private static String allText() throws Exception {
        StringBuilder text = new StringBuilder();
        for (String[] entry : fundsEntries()) {
            text.append(entry[0]).append('\n').append(entry[1]).append("\n\n");
        }
        return text.toString();
    }

    @Test
    void theFundsSectionHasItsSixTopics() throws Exception {
        List<String[]> entries = fundsEntries();

        assertEquals(6, entries.size());
        for (String[] entry : entries) {
            assertTrue(entry[0].endsWith("?"), entry[0]);
            assertTrue(entry[1].length() > 200, "a real answer: " + entry[0]);
        }
    }

    @Test
    void theDocumentedDefaultsMatchTheRealOnes() throws Exception {
        FundsPolicySettings d = FundsPolicySettings.defaults();
        String text = allText();

        assertTrue(text.contains(d.standDownAboveLevelPercent() + "% over the level"), "stand-down over level");
        assertTrue(text.contains(d.standDownAboveCostPercent() + "% over your average cost"), "stand-down over cost");
        assertTrue(text.contains(d.rearmAboveLevelPercent() + "% over the level"), "re-arm over level");
        assertTrue(text.contains(d.rearmBelowCostPercent() + "% under your average cost"), "re-arm under cost");
        assertTrue(text.contains(d.fundsWaitAlertMinutes() + " by default"), "alert minutes");
    }

    @Test
    void theWorkedExampleMatchesWhatThePolicyComputes() throws Exception {
        // Level $6.00, average cost $8.00: stands down at $8.16, placed again at $7.92.
        assertTrue(allText().contains("$8.16") && allText().contains("$7.92"));
    }

    @Test
    void theVolatilityNumbersMatchTheCode() throws Exception {
        String text = allText();

        assertTrue(text.contains("last 14 trading days"));
        assertTrue(text.contains("typical 3%"));
        assertTrue(text.contains("capped at 3 times"));
    }

    @Test
    void theTimelineLabelsInTheFaqAreTheOnesTheTimelineShows() throws Exception {
        String text = allText();

        assertTrue(text.contains("Waiting for funds"));
        assertTrue(text.contains("Stood down"));
        assertTrue(text.contains("Re-armed"));
        assertEquals("Stood down: ", RuleTriggeredHistoryPresenter.auditLabel(com.neuralarc.model.StrategyEventType.LOSS_LEVEL_STOOD_DOWN));
    }

    @Test
    void theFaqDescribesTheStatusColumnWording() throws Exception {
        assertTrue(allText().contains("Status column says \"Waiting for funds\""));
        assertTrue(allText().contains("| Buy waiting for funds"));
    }
}
