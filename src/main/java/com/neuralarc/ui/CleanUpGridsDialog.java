package com.neuralarc.ui;

import com.neuralarc.util.FontLoader;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.awt.Component;
import java.awt.Font;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * One dialog for every kind of grid clean-up, with the number of rows beside each kind so the operator sees
 * what a tick will touch before confirming. Archiving kinds start ticked; the deleting kind starts unticked,
 * because deleting cannot be undone.
 */
final class CleanUpGridsDialog {
    private CleanUpGridsDialog() {
    }

    static Optional<Set<CleanUpGridsSelection.Kind>> show(Component parent, Map<CleanUpGridsSelection.Kind, Integer> counts) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        JLabel intro = new JLabel("<html><body style='width:400px'>Choose what to clear off the grids. Rows that hold"
                + " shares or have an order working are never included.</body></html>");
        intro.setFont(FontLoader.ui(Font.PLAIN, 12f));
        intro.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(intro);

        Map<CleanUpGridsSelection.Kind, JCheckBox> boxes = new java.util.EnumMap<>(CleanUpGridsSelection.Kind.class);
        for (CleanUpGridsSelection.Kind kind : CleanUpGridsSelection.Kind.values()) {
            int count = counts.getOrDefault(kind, 0);
            JCheckBox box = new JCheckBox(kind.label() + " (" + count + ")", count > 0 && !kind.deletes());
            box.setEnabled(count > 0);
            box.setToolTipText(kind.description());
            box.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel detail = new JLabel("<html><body style='width:380px;color:#8e97a8;font-size:9px'>"
                    + kind.description() + "</body></html>");
            detail.setAlignmentX(Component.LEFT_ALIGNMENT);
            panel.add(Box.createVerticalStrut(8));
            panel.add(box);
            panel.add(detail);
            boxes.put(kind, box);
        }

        JLabel total = new JLabel();
        total.setFont(FontLoader.ui(Font.BOLD, 12f));
        total.setAlignmentX(Component.LEFT_ALIGNMENT);
        Runnable refreshTotal = () -> {
            int selected = 0;
            for (Map.Entry<CleanUpGridsSelection.Kind, JCheckBox> entry : boxes.entrySet()) {
                if (entry.getValue().isSelected()) {
                    selected += counts.getOrDefault(entry.getKey(), 0);
                }
            }
            total.setText(selected + " row(s) selected");
        };
        boxes.values().forEach(box -> box.addActionListener(event -> refreshTotal.run()));
        refreshTotal.run();
        panel.add(Box.createVerticalStrut(12));
        panel.add(total);

        int choice = JOptionPane.showConfirmDialog(parent, panel, "Clean Up Grids",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return Optional.empty();
        }
        Set<CleanUpGridsSelection.Kind> ticked = EnumSet.noneOf(CleanUpGridsSelection.Kind.class);
        boxes.forEach((kind, box) -> {
            if (box.isSelected()) {
                ticked.add(kind);
            }
        });
        return Optional.of(ticked);
    }
}
