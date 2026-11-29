package com.neuralarc.ui;

import com.neuralarc.model.FundsPolicySettings;
import com.neuralarc.util.FontLoader;
import com.neuralarc.util.ThemeColors;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

/**
 * Settings for how limited buying power is shared between buys: whether a resting Buy Limit 1 is
 * cancelled while the stock trends up and another buy needs the money, how wide the bands are, whether
 * volatile stocks get wider ones, which waiting buy is funded first, and when a long wait sends an email.
 */
public class FundsPolicySettingsPanel extends JPanel {
    private static final int FIELD_GAP = 10;
    private static final int SECTION_INNER_PADDING = 10;
    private static final int FORM_LABEL_COLUMN_WIDTH = 280;
    private static final Color TEXT_PRIMARY = UIManager.getColor("Label.foreground") != null
            ? UIManager.getColor("Label.foreground") : new Color(45, 45, 50);
    private static final Color TEXT_MUTED = UIManager.getColor("Label.disabledForeground") != null
            ? UIManager.getColor("Label.disabledForeground") : new Color(130, 130, 130);
    private static final Color INPUT_BG = UIManager.getColor("TextField.background") != null
            ? UIManager.getColor("TextField.background") : Color.WHITE;
    private static final Color INPUT_BORDER = ThemeColors.color("NeuralArc.Input.border", new Color(190, 190, 200));

    private final JCheckBox standDownEnabled = new JCheckBox("Cancel a resting Buy Limit 1 while the stock trends up and another buy needs the funds", true);
    private final JCheckBox volatilityScaling = new JCheckBox("Widen the bands for volatile stocks", true);
    private final JCheckBox prioritizeWaiting = new JCheckBox("Fund the waiting buy closest to filling first", true);
    private final JTextField aboveCostField = new JTextField(6);
    private final JTextField aboveLevelField = new JTextField(6);
    private final JTextField rearmAboveLevelField = new JTextField(6);
    private final JTextField rearmBelowCostField = new JTextField(6);
    private final JTextField alertMinutesField = new JTextField(6);

    public FundsPolicySettingsPanel() {
        super(new GridBagLayout());
        setOpaque(false);
        setBorder(createSectionBorder("Funds & Loss-Level Buys"));
        buildUi();
        applyThemeRecursively(this);
        populate(FundsPolicySettings.defaults());
    }

    public FundsPolicySettings settings() {
        FundsPolicySettings d = FundsPolicySettings.defaults();
        return new FundsPolicySettings(
                standDownEnabled.isSelected(),
                volatilityScaling.isSelected(),
                prioritizeWaiting.isSelected(),
                parse(aboveCostField, d.standDownAboveCostPercent()),
                parse(aboveLevelField, d.standDownAboveLevelPercent()),
                parse(rearmAboveLevelField, d.rearmAboveLevelPercent()),
                parse(rearmBelowCostField, d.rearmBelowCostPercent()),
                parse(alertMinutesField, d.fundsWaitAlertMinutes()));
    }

    public void populate(FundsPolicySettings settings) {
        FundsPolicySettings safe = settings == null ? FundsPolicySettings.defaults() : settings;
        standDownEnabled.setSelected(safe.standDownEnabled());
        volatilityScaling.setSelected(safe.volatilityScaling());
        prioritizeWaiting.setSelected(safe.prioritizeWaitingBuys());
        aboveCostField.setText(String.valueOf(safe.standDownAboveCostPercent()));
        aboveLevelField.setText(String.valueOf(safe.standDownAboveLevelPercent()));
        rearmAboveLevelField.setText(String.valueOf(safe.rearmAboveLevelPercent()));
        rearmBelowCostField.setText(String.valueOf(safe.rearmBelowCostPercent()));
        alertMinutesField.setText(String.valueOf(safe.fundsWaitAlertMinutes()));
        updateControlState();
    }

    private void buildUi() {
        addRow(0, "Stand Down:", standDownEnabled);
        addRow(1, "", muted("A resting Buy Limit 1 holds cash it cannot use while the stock climbs well above your cost. "
                + "It is cancelled only when another buy is actually waiting for funds, and placed again when the price falls back. "
                + "Every cancel and re-place is written to the Rules Triggered timeline with its reason."));
        addRow(2, "Stand down at (% over average cost):", aboveCostField);
        addRow(3, "Stand down at (% over the level price):", aboveLevelField);
        addRow(4, "", muted("It stands down at whichever of the two prices is higher."));
        addRow(5, "Place again at (% over the level price):", rearmAboveLevelField);
        addRow(6, "Place again at (% under average cost):", rearmBelowCostField);
        addRow(7, "", muted("It is placed again at whichever of the two prices is higher. The re-arm price is always kept "
                + "below the stand-down price, so the order cannot flip back and forth."));
        addRow(8, "Volatility:", volatilityScaling);
        addRow(9, "", muted("A stock whose average daily range over the last 14 days is above a typical 3% gets bands "
                + "wider in proportion, up to 3 times, so an ordinary day's swing does not cancel and re-place its order."));
        addRow(10, "Waiting Buys:", prioritizeWaiting);
        addRow(11, "", muted("When several buys wait for money, the one closest to filling is funded first, then the one that "
                + "has waited longest. A buy too big for the account reserves nothing."));
        addRow(12, "Email After (minutes, 0 = off):", alertMinutesField);
        addRow(13, "", muted("One email when a Live buy has waited this long for funds, if buy alerts are on under Communication."));
        standDownEnabled.addActionListener(e -> updateControlState());
    }

    private void updateControlState() {
        boolean on = standDownEnabled.isSelected();
        for (JTextField field : new JTextField[]{aboveCostField, aboveLevelField, rearmAboveLevelField, rearmBelowCostField}) {
            field.setEnabled(on);
            field.setForeground(on ? TEXT_PRIMARY : TEXT_MUTED);
        }
        volatilityScaling.setEnabled(on);
    }

    private static int parse(JTextField field, int fallback) {
        try {
            int parsed = Integer.parseInt(field.getText() == null ? "" : field.getText().trim());
            return parsed >= 0 ? parsed : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private void addRow(int row, String labelText, Component value) {
        JLabel label = new JLabel(labelText);
        label.setPreferredSize(new Dimension(FORM_LABEL_COLUMN_WIDTH, label.getPreferredSize().height));
        GridBagConstraints labelGbc = new GridBagConstraints();
        labelGbc.gridx = 0;
        labelGbc.gridy = row;
        labelGbc.anchor = GridBagConstraints.NORTHWEST;
        labelGbc.insets = new Insets(0, 0, FIELD_GAP, FIELD_GAP);
        GridBagConstraints valueGbc = new GridBagConstraints();
        valueGbc.gridx = 1;
        valueGbc.gridy = row;
        valueGbc.weightx = 1;
        valueGbc.fill = GridBagConstraints.HORIZONTAL;
        valueGbc.anchor = GridBagConstraints.NORTHWEST;
        valueGbc.insets = new Insets(0, 0, FIELD_GAP, 0);
        add(label, labelGbc);
        add(value, valueGbc);
    }

    private JLabel muted(String text) {
        JLabel label = new JLabel("<html><div style='width:360px;'>" + text + "</div></html>");
        label.setForeground(TEXT_MUTED);
        label.setFont(FontLoader.ui(Font.PLAIN, 10f));
        return label;
    }

    private void applyThemeRecursively(Component component) {
        component.setFont(FontLoader.ui(component.getFont().getStyle(), component.getFont().getSize2D()));
        if (component instanceof JTextField input) {
            input.setBackground(INPUT_BG);
            input.setForeground(TEXT_PRIMARY);
            input.setCaretColor(TEXT_PRIMARY);
            input.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(INPUT_BORDER, 1, true), new EmptyBorder(4, 8, 4, 8)));
        }
        if (component instanceof JCheckBox checkBox) {
            checkBox.setOpaque(false);
            checkBox.setForeground(TEXT_PRIMARY);
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                applyThemeRecursively(child);
            }
        }
    }

    private Border createSectionBorder(String title) {
        TitledBorder border = new TitledBorder(title);
        border.setTitleFont(FontLoader.ui(Font.BOLD, 12f));
        border.setTitleColor(ThemeColors.color("NeuralArc.Section.titleForeground", TEXT_PRIMARY));
        return BorderFactory.createCompoundBorder(border, new EmptyBorder(
                SECTION_INNER_PADDING, SECTION_INNER_PADDING, SECTION_INNER_PADDING, SECTION_INNER_PADDING));
    }
}
