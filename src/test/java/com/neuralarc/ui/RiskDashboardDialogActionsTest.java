package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JPanel;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Risk Dashboard's action bar: Close always, Harvest Losses as a shortcut into the prompt. */
class RiskDashboardDialogActionsTest {
    @Test
    void harvestButtonSitsBesideCloseAndRunsTheHarvestAction() {
        AtomicInteger harvested = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();

        List<JButton> buttons = buttons(RiskDashboardDialog.actionBar(closed::incrementAndGet, harvested::incrementAndGet));

        assertEquals(List.of(RiskDashboardDialog.HARVEST_BUTTON_TEXT, "Close"),
                buttons.stream().map(JButton::getText).toList());
        buttons.get(0).doClick();
        assertEquals(1, harvested.get());
        assertEquals(0, closed.get());
        buttons.get(1).doClick();
        assertEquals(1, closed.get());
    }

    @Test
    void withoutAHarvestActionOnlyCloseIsShown() {
        List<JButton> buttons = buttons(RiskDashboardDialog.actionBar(() -> { }, null));

        assertEquals(List.of("Close"), buttons.stream().map(JButton::getText).toList());
    }

    private static List<JButton> buttons(JPanel panel) {
        List<JButton> buttons = new ArrayList<>();
        for (Component component : panel.getComponents()) {
            if (component instanceof JButton button) {
                buttons.add(button);
            }
        }
        return buttons;
    }
}
