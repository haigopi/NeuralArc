package com.neuralarc.ui;

import com.neuralarc.ui.chart.ChartPalette;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Frame;

/**
 * Strategy risk dashboard: hosts the chart-based {@link RiskDashboardPanel} in a scroll pane.
 * Self-contained themed dialog so it doesn't touch the main layout. The only action it offers is a
 * shortcut into the loss-harvest prompt, which does its own review before anything is sold.
 */
final class RiskDashboardDialog extends JDialog {
    static final String HARVEST_BUTTON_TEXT = "Harvest Losses";

    RiskDashboardDialog(Frame owner, JComponent content) {
        this(owner, content, null);
    }

    /** @param onHarvest opens the loss-harvest prompt once the dashboard has closed; null hides the button */
    RiskDashboardDialog(Frame owner, JComponent content, Runnable onHarvest) {
        super(owner, "Strategy Risk Dashboard", true);
        DialogCloseActions.bindEscapeToClose(this);
        setLayout(new BorderLayout());
        getContentPane().setBackground(ChartPalette.CANVAS_BG);

        JScrollPane scrollPane = new JScrollPane(content,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        scrollPane.setBorder(null);
        scrollPane.getViewport().setBackground(ChartPalette.CANVAS_BG);
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        add(scrollPane, BorderLayout.CENTER);

        add(actionBar(this::dispose, onHarvest == null ? null : () -> {
            dispose();
            // The harvest prompt is modal too: open it after this dialog is gone, not on top of it.
            javax.swing.SwingUtilities.invokeLater(onHarvest);
        }), BorderLayout.SOUTH);

        setResizable(true);
        DialogSizing.packAndFitTall(this, 1040, 760);
        setLocationRelativeTo(owner);
    }

    /** Close, plus Harvest Losses when {@code onHarvest} is given. */
    static JPanel actionBar(Runnable onClose, Runnable onHarvest) {
        JPanel actions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 12, 8));
        actions.setBackground(ChartPalette.CANVAS_BG);
        actions.setBorder(new EmptyBorder(0, 0, 4, 8));
        if (onHarvest != null) {
            JButton harvestButton = new JButton(HARVEST_BUTTON_TEXT);
            DialogButtonStyles.apply(harvestButton, "icons/delete.svg");
            harvestButton.setToolTipText(TooltipStyler.text(
                    "Review losing positions that offset this year's realized gains, then sell the ones you tick."));
            harvestButton.addActionListener(event -> onHarvest.run());
            actions.add(harvestButton);
        }
        JButton closeButton = new JButton("Close");
        DialogButtonStyles.apply(closeButton, "icons/close.svg");
        closeButton.addActionListener(event -> onClose.run());
        actions.add(closeButton);
        return actions;
    }
}
