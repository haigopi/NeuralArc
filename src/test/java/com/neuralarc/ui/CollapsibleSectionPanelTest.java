package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.awt.Dimension;

import javax.swing.JPanel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollapsibleSectionPanelTest {
    @Test
    void minimumHeightStaysBelowPreferredHeightWhenExpanded() {
        JPanel content = new JPanel();
        content.setPreferredSize(new Dimension(320, 180));
        CollapsibleSectionPanel panel = new CollapsibleSectionPanel("Logs", content);
        panel.setCollapsed(false);

        assertTrue(panel.getMinimumSize().height < panel.getPreferredSize().height);
    }

    @Test
    void theHeadingCanBeChangedAfterTheSectionIsBuilt() {
        // The section draws its own copy of the heading: retitling the label it was created from does nothing.
        javax.swing.JLabel label = new javax.swing.JLabel("Rules Triggered");
        CollapsibleSectionPanel panel = new CollapsibleSectionPanel(label.getText(), new JPanel());

        label.setText("Rules Triggered - NVDA");
        assertEquals("▾ Rules Triggered", panel.displayedTitle(), "changing the label never reached the panel");

        panel.setTitle("Rules Triggered - NVDA");
        assertEquals("▾ Rules Triggered - NVDA", panel.displayedTitle());
    }

    @Test
    void aNewHeadingSurvivesCollapsingAndExpanding() {
        CollapsibleSectionPanel panel = new CollapsibleSectionPanel("Position", new JPanel());
        panel.setTitle("Position - AMZN");

        panel.setCollapsed(true);
        assertEquals("▸ Position - AMZN", panel.displayedTitle());
        panel.setTitle("Position - ZS");
        assertEquals("▸ Position - ZS", panel.displayedTitle(), "keeps the collapsed marker");
        panel.setCollapsed(false);
        assertEquals("▾ Position - ZS", panel.displayedTitle());
    }

    @Test
    void aNullHeadingIsTreatedAsEmpty() {
        CollapsibleSectionPanel panel = new CollapsibleSectionPanel("Position", new JPanel());

        panel.setTitle(null);

        assertEquals("▾ ", panel.displayedTitle());
    }
}
