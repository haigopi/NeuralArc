package com.neuralarc.ui;

import com.neuralarc.model.TaxBracket;
import com.neuralarc.util.FontLoader;
import com.neuralarc.util.ThemeColors;

import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

/** Settings for the year-end tax estimate: the federal rate this year's gains are expected to be taxed at. */
final class TaxSettingsPanel extends JPanel {
    private static final int FIELD_GAP = 10;
    private static final int FORM_LABEL_COLUMN_WIDTH = 280;
    private static final Color TEXT_MUTED = UIManager.getColor("Label.disabledForeground") != null
            ? UIManager.getColor("Label.disabledForeground") : new Color(130, 130, 130);

    private final JComboBox<TaxBracket> bracketBox = new JComboBox<>(TaxBracket.values());

    TaxSettingsPanel() {
        super(new GridBagLayout());
        setOpaque(false);
        TitledBorder title = new TitledBorder("Taxes");
        title.setTitleFont(FontLoader.ui(Font.BOLD, 12f));
        Color titleColor = UIManager.getColor("Label.foreground");
        title.setTitleColor(ThemeColors.color("NeuralArc.Section.titleForeground",
                titleColor == null ? new Color(45, 45, 50) : titleColor));
        setBorder(BorderFactory.createCompoundBorder(title, new EmptyBorder(10, 10, 10, 10)));

        JLabel label = new JLabel("Federal Tax Bracket:");
        label.setFont(FontLoader.ui(Font.PLAIN, label.getFont().getSize2D()));
        label.setPreferredSize(new Dimension(FORM_LABEL_COLUMN_WIDTH, label.getPreferredSize().height));
        bracketBox.setFont(FontLoader.ui(Font.PLAIN, bracketBox.getFont().getSize2D()));
        JLabel note = new JLabel("<html><div style='width:360px;'>Used by Year-End Loss Harvesting to show one savings "
                + "figure. Your ordinary income bracket applies to shares held a year or less. An estimate only: state tax "
                + "is not included.</div></html>");
        note.setForeground(TEXT_MUTED);
        note.setFont(FontLoader.ui(Font.PLAIN, 10f));

        add(label, cell(0, 0, 0));
        add(bracketBox, cell(1, 0, 1));
        add(note, cell(1, 1, 1));
    }

    TaxBracket bracket() {
        return (TaxBracket) bracketBox.getSelectedItem();
    }

    void populate(TaxBracket bracket) {
        bracketBox.setSelectedItem(bracket == null ? TaxBracket.NOT_SET : bracket);
    }

    private static GridBagConstraints cell(int x, int y, double weight) {
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = x;
        gbc.gridy = y;
        gbc.weightx = weight;
        gbc.anchor = GridBagConstraints.NORTHWEST;
        gbc.fill = weight > 0 ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE;
        gbc.insets = new Insets(0, 0, FIELD_GAP, FIELD_GAP);
        return gbc;
    }
}
