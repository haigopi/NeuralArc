package com.neuralarc.ui;

import com.neuralarc.model.SellSubmissionType;
import com.neuralarc.model.TaxBracket;
import com.neuralarc.util.FontLoader;
import com.neuralarc.util.Monetary;
import com.neuralarc.util.ThemeColors;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumn;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * The year-end loss-harvest prompt: what gains this year has banked, which losing positions would
 * offset them (never by more than the gains), why each was chosen or kept, and one button that sells
 * exactly the ticked ones.
 */
final class LossHarvestDialog {
    static final String TITLE = "Year-End Loss Harvesting";
    private static final Color MUTED = new Color(120, 124, 135);
    private static final Color LOSS = ThemeColors.color("NeuralArc.pnlNegative", new Color(240, 113, 120));
    private static final Color GAIN = ThemeColors.color("NeuralArc.pnlPositive", new Color(86, 196, 128));
    private static final Font UI_FONT = FontLoader.ui(Font.PLAIN, 11f);
    private static final Font UI_BOLD_FONT = FontLoader.ui(Font.BOLD, 11f);
    private static final Font TITLE_FONT = FontLoader.ui(Font.BOLD, 14f);
    private static final Font DESCRIPTION_FONT = FontLoader.ui(Font.PLAIN, 10f);
    private static final int PROSE_WIDTH = 600;
    private static final int VISIBLE_ROWS = 10;

    private final LossHarvestPlanner.Plan plan;
    private final TaxBracket bracket;
    private final LossHarvestTableModel model;
    private final JRadioButton limitOrder = new JRadioButton("Patient – limit sell near the last price", true);
    private final JRadioButton marketOrder = new JRadioButton("Immediate – market sell now");
    private final JLabel summary = new JLabel();
    private final JLabel orderSummary = label("", UI_FONT, MUTED);
    private final JLabel why = new JLabel();
    private JTable table;
    private final JLabel savings = label("", UI_BOLD_FONT, GAIN);
    private final DefaultTableModel taxModel = taxTableModel();
    private final JLabel pastGainsNote = description("You have ticked more losses than your gains. Every ticked position "
            + "will be sold. Losses past the gains are not in these figures: the IRS lets up to $3,000 a year of them "
            + "reduce other income, and the rest carries to later years.", PROSE_WIDTH);
    private final JButton proceedButton = new JButton();
    private final JPanel root;
    private boolean confirmed;

    LossHarvestDialog(LossHarvestPlanner.Plan plan, String scopeLabel) {
        this(plan, scopeLabel, TaxBracket.NOT_SET);
    }

    LossHarvestDialog(LossHarvestPlanner.Plan plan, String scopeLabel, TaxBracket bracket) {
        this.plan = plan;
        this.bracket = bracket == null ? TaxBracket.NOT_SET : bracket;
        this.model = new LossHarvestTableModel(plan.decisions());
        ButtonGroup orderType = new ButtonGroup();
        orderType.add(limitOrder);
        orderType.add(marketOrder);
        limitOrder.setFont(UI_FONT);
        marketOrder.setFont(UI_FONT);

        root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(new EmptyBorder(14, 16, 12, 16));
        root.add(header(scopeLabel), BorderLayout.NORTH);
        JPanel body = new JPanel(new BorderLayout(0, 10));
        body.setOpaque(false);
        body.add(positionsSection(), BorderLayout.CENTER);
        JPanel lower = new JPanel(new BorderLayout(0, 10));
        lower.setOpaque(false);
        JPanel tax = new JPanel(new BorderLayout(0, 4));
        tax.setOpaque(false);
        tax.add(taxSection(), BorderLayout.CENTER);
        tax.add(pastGainsNote, BorderLayout.SOUTH);
        lower.add(tax, BorderLayout.NORTH);
        lower.add(executionSection(), BorderLayout.SOUTH);
        body.add(lower, BorderLayout.SOUTH);
        root.add(body, BorderLayout.CENTER);
        root.add(footer(), BorderLayout.SOUTH);

        limitOrder.addActionListener(e -> refresh());
        marketOrder.addActionListener(e -> refresh());
        model.setOnChange(this::refresh);
        refresh();
        showWhy(0);
    }

    static Optional<LossHarvestSelection> show(
            Component parent, LossHarvestPlanner.Plan plan, String scopeLabel, TaxBracket bracket) {
        LossHarvestDialog content = new LossHarvestDialog(plan, scopeLabel, bracket);
        Frame owner = JOptionPane.getFrameForComponent(parent);
        JDialog dialog = new JDialog(owner, TITLE, true);
        dialog.setContentPane(content.root);
        content.proceedButton.addActionListener(e -> {
            content.confirmed = true;
            dialog.dispose();
        });
        dialog.getRootPane().setDefaultButton(content.proceedButton);
        dialog.pack();
        // With many losers the preferred height can pass the screen; the position list gives up the space.
        int screenHeight = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds().height;
        if (dialog.getHeight() > screenHeight) {
            dialog.setSize(dialog.getWidth(), screenHeight);
        }
        dialog.setMinimumSize(dialog.getSize());
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return content.confirmed ? Optional.of(content.selection()) : Optional.empty();
    }

    JPanel root() {
        return root;
    }

    LossHarvestTableModel model() {
        return model;
    }

    LossHarvestSelection selection() {
        return new LossHarvestSelection(
                marketOrder.isSelected() ? SellSubmissionType.MARKET : SellSubmissionType.LIMIT,
                model.selectedIds(),
                model.selectedLoss().compareTo(plan.target()) > 0);
    }

    String proceedText() {
        return proceedButton.getText();
    }

    boolean proceedEnabled() {
        return proceedButton.isEnabled();
    }

    String summaryText() {
        return summary.getText();
    }

    void chooseMarketOrder() {
        marketOrder.doClick();
    }

    String whyText() {
        return why.getText();
    }

    void selectRow(int row) {
        table.getSelectionModel().setSelectionInterval(row, row);
    }

    private JComponent header(String scopeLabel) {
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.setOpaque(false);
        panel.add(label("Year-end loss harvesting", TITLE_FONT, null), BorderLayout.NORTH);
        summary.setFont(UI_FONT);
        panel.add(summary, BorderLayout.CENTER);
        panel.add(description("Selling a loser realizes its loss, which offsets this year's realized gains and lowers the tax on them. "
                + plan.rationale()
                + (scopeLabel == null || scopeLabel.isBlank() ? "" : " · " + scopeLabel), PROSE_WIDTH),
                BorderLayout.SOUTH);
        return panel;
    }

    private JComponent positionsSection() {
        JPanel section = section("Losing positions (" + model.getRowCount() + ")");
        section.setLayout(new BorderLayout(0, 6));
        JPanel links = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        links.setOpaque(false);
        links.add(smallButton("Select all", model::selectAll));
        links.add(smallButton("Clear", model::clearSelection));
        section.add(links, BorderLayout.NORTH);

        table = new JTable(model);
        table.setFont(UI_FONT);
        table.getTableHeader().setFont(UI_BOLD_FONT);
        table.setRowHeight(22);
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        table.getTableHeader().setReorderingAllowed(false);
        LossRenderer renderer = new LossRenderer(model);
        for (int i = 0; i < table.getColumnCount(); i++) {
            TableColumn column = table.getColumnModel().getColumn(i);
            if (i == LossHarvestTableModel.INCLUDE) {
                column.setMinWidth(28);
                column.setMaxWidth(28);
                continue;
            }
            column.setCellRenderer(renderer);
            String name = model.getColumnName(i);
            column.setPreferredWidth("Loss".equals(name) ? 140 : LossHarvestTableModel.CONVICTION.equals(name) ? 96 : 76);
        }
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                showWhy(table.getSelectedRow());
            }
        });
        if (model.getRowCount() > 0) {
            table.setRowSelectionInterval(0, 0);
        }
        JScrollPane scroll = new JScrollPane(table);
        scroll.setColumnHeaderView(table.getTableHeader());
        scroll.setPreferredSize(new Dimension(0, table.getRowHeight() * VISIBLE_ROWS + 26));
        section.add(scroll, BorderLayout.CENTER);
        JPanel below = new JPanel(new BorderLayout(0, 6));
        below.setOpaque(false);
        why.setFont(UI_FONT);
        why.setVerticalAlignment(SwingConstants.TOP);
        below.add(why, BorderLayout.NORTH);
        below.add(description("Weakest outlook first: losers with low conviction are sold before stronger ones, and high-conviction "
                + "losers are kept unticked. Tick or untick any row to overrule. Select a row to see why. A loser that would push the "
                + "total past your gains starts unticked. Selling a position cancels its resting target sell first. If you buy the same stock back within 30 days, the IRS wash-sale rule disallows "
                + "the loss, so keep strategies on these symbols from re-entering until then. Conviction is read from price history "
                + "only; it ranks your losers against each other and is not a forecast or tax advice.", PROSE_WIDTH), BorderLayout.SOUTH);
        section.add(below, BorderLayout.SOUTH);
        return section;
    }

    private JComponent taxSection() {
        JPanel section = section("Estimated federal tax on this year's gains");
        section.setLayout(new BorderLayout(0, 6));
        section.add(savings, BorderLayout.NORTH);
        if (bracket != TaxBracket.NOT_SET) {
            section.add(description("Based on the tax bracket in Settings (" + bracket + "). Federal only: state tax, the "
                    + "3.8% investment income tax and losses carried over from earlier years are not included. An estimate, "
                    + "not tax advice.", PROSE_WIDTH), BorderLayout.CENTER);
            return section;
        }
        JTable taxes = new JTable(taxModel);
        taxes.setFont(UI_FONT);
        taxes.getTableHeader().setFont(UI_BOLD_FONT);
        taxes.setRowHeight(20);
        taxes.setRowSelectionAllowed(false);
        taxes.setFocusable(false);
        taxes.getTableHeader().setReorderingAllowed(false);
        DefaultTableCellRenderer renderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable grid, Object value, boolean selected, boolean focused, int row, int column) {
                super.getTableCellRendererComponent(grid, value, false, false, row, column);
                setHorizontalAlignment(column == 0 ? SwingConstants.LEFT : SwingConstants.RIGHT);
                setForeground(row == 2 ? GAIN : grid.getForeground());
                return this;
            }
        };
        for (int i = 0; i < taxes.getColumnCount(); i++) {
            TableColumn column = taxes.getColumnModel().getColumn(i);
            column.setCellRenderer(renderer);
            column.setPreferredWidth(i == 0 ? 130 : 60);
        }
        JScrollPane scroll = new JScrollPane(taxes);
        scroll.setColumnHeaderView(taxes.getTableHeader());
        scroll.setPreferredSize(new Dimension(0, taxes.getRowHeight() * taxModel.getRowCount() + 26));
        section.add(scroll, BorderLayout.CENTER);
        section.add(description("10% to 37% are your ordinary income bracket, which applies to shares held a year or less. "
                + "LT columns are the long-term rates for shares held longer; at the 0% long-term rate there is nothing to save. "
                + "Federal only: state tax, the 3.8% investment income tax and losses carried over from earlier years are not "
                + "included. An estimate, not tax advice. Set your tax bracket under Settings, Taxes, to see one figure.", PROSE_WIDTH), BorderLayout.SOUTH);
        return section;
    }

    private static DefaultTableModel taxTableModel() {
        List<String> columns = new java.util.ArrayList<>();
        columns.add("Your tax rate");
        LossHarvestTaxEstimate.RATES.forEach(rate -> columns.add(rate.label()));
        DefaultTableModel taxModel = new DefaultTableModel(columns.toArray(), 3) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        taxModel.setValueAt("If you don't harvest", 0, 0);
        taxModel.setValueAt("If you harvest", 1, 0);
        taxModel.setValueAt("You save", 2, 0);
        return taxModel;
    }

    private void refreshTaxes(BigDecimal harvestedLoss) {
        if (bracket != TaxBracket.NOT_SET) {
            LossHarvestTaxEstimate.Line line = LossHarvestTaxEstimate.line(plan.target(), harvestedLoss,
                    new LossHarvestTaxEstimate.Rate(bracket.percent(), bracket.longTerm()));
            savings.setText("<html><body style='width:" + PROSE_WIDTH + "px'>Harvesting saves you about $"
                    + line.saved().toPlainString() + " in federal tax: $" + line.taxWithHarvest().toPlainString()
                    + " owed if you harvest, $" + line.taxWithoutHarvest().toPlainString() + " if you don't.</body></html>");
            return;
        }
        List<LossHarvestTaxEstimate.Line> lines = LossHarvestTaxEstimate.estimate(plan.target(), harvestedLoss);
        for (int i = 0; i < lines.size(); i++) {
            taxModel.setValueAt("$" + lines.get(i).taxWithoutHarvest().toPlainString(), 0, i + 1);
            taxModel.setValueAt("$" + lines.get(i).taxWithHarvest().toPlainString(), 1, i + 1);
            taxModel.setValueAt("$" + lines.get(i).saved().toPlainString(), 2, i + 1);
        }
        BigDecimal least = lines.stream().map(LossHarvestTaxEstimate.Line::saved).min(BigDecimal::compareTo).orElseThrow();
        BigDecimal most = lines.stream().map(LossHarvestTaxEstimate.Line::saved).max(BigDecimal::compareTo).orElseThrow();
        savings.setText(most.signum() == 0
                ? "Nothing ticked: you would save $0.00 in tax."
                : "Harvesting saves about $" + least.toPlainString() + " to $" + most.toPlainString()
                        + " in federal tax, depending on your rate.");
    }

    String savingsText() {
        return savings.getText();
    }

    String taxCell(int row, String rateLabel) {
        return String.valueOf(taxModel.getValueAt(row, taxModel.findColumn(rateLabel)));
    }

    private JComponent executionSection() {
        JPanel section = section("How to sell");
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.anchor = GridBagConstraints.NORTHWEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.weightx = 1;
        gbc.insets = new Insets(2, 0, 2, 0);
        section.add(limitOrder, gbc);
        gbc.gridy++;
        section.add(marketOrder, gbc);
        gbc.gridy++;
        section.add(description("Patient sells wait for the price and may not fill before year end. Immediate sells fill now, "
                + "so the final price can differ from the last price shown.", PROSE_WIDTH), gbc);
        return section;
    }

    private JComponent footer() {
        JPanel panel = new JPanel(new BorderLayout(12, 0));
        panel.setOpaque(false);
        panel.add(orderSummary, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        JButton notNow = new JButton("Not Now");
        notNow.addActionListener(e -> {
            confirmed = false;
            java.awt.Window window = javax.swing.SwingUtilities.getWindowAncestor(root);
            if (window != null) {
                window.dispose();
            }
        });
        buttons.add(notNow);
        buttons.add(proceedButton);
        panel.add(buttons, BorderLayout.EAST);
        return panel;
    }

    private void refresh() {
        BigDecimal loss = model.selectedLoss();
        int selected = model.selectedCount();
        summary.setText("<html><body style='width:" + PROSE_WIDTH + "px'>Realized gains this year: <b>$"
                + plan.target().toPlainString() + "</b> · harvesting <b>$" + loss.toPlainString()
                + "</b> of losses · gains left to be taxed: <b>$"
                + Monetary.round(plan.target().subtract(loss).max(BigDecimal.ZERO)).toPlainString() + "</b></body></html>");
        refreshTaxes(loss);
        pastGainsNote.setVisible(loss.compareTo(plan.target()) > 0);
        boolean market = marketOrder.isSelected();
        String overTarget = loss.compareTo(plan.target()) > 0
                ? "  ·  $" + Monetary.round(loss.subtract(plan.target())).toPlainString() + " past your gains"
                : "";
        orderSummary.setText(selected == 0
                ? "Tick at least one position to continue."
                : selected + (market ? " market sell" : " limit sell") + (selected == 1 ? "" : "s")
                        + "  ·  est. proceeds $" + model.selectedProceeds().toPlainString() + overTarget);
        proceedButton.setEnabled(selected > 0);
        proceedButton.setText(selected == 0
                ? "Harvest Losses"
                : "Harvest $" + loss.toPlainString() + " · Sell " + selected + " Position" + (selected == 1 ? "" : "s"));
    }

    private void showWhy(int row) {
        if (row < 0 || row >= model.getRowCount()) {
            why.setText(model.getRowCount() == 0 ? "" : "<html><i>Select a row to see why it is sold or kept.</i></html>");
            return;
        }
        LossHarvestPlanner.Decision decision = model.decisionAt(row);
        StringBuilder html = new StringBuilder("<html><body style='width:").append(PROSE_WIDTH).append("px'><b>")
                .append(escape(decision.candidate().symbol())).append(" · ").append(escape(decision.conviction().label()))
                .append(" conviction</b><br>").append(escape(decision.reason()));
        if (decision.conviction().factors().size() > 1) {
            html.append("<br><span style='color:#8a8f99'>Signals: ");
            List<String> signals = decision.conviction().factors().stream()
                    .map(factor -> (factor.points() > 0 ? "+" : "") + factor.points() + " " + factor.reason())
                    .toList();
            html.append(escape(String.join(" · ", signals))).append("</span>");
        }
        why.setText(html.append("</body></html>").toString());
    }

    private static JPanel section(String title) {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setOpaque(false);
        TitledBorder border = BorderFactory.createTitledBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0,
                        ThemeColors.color("NeuralArc.Section.border", new Color(190, 194, 202))),
                title);
        border.setTitleFont(UI_BOLD_FONT);
        border.setTitleColor(ThemeColors.color("NeuralArc.Section.titleForeground", new Color(70, 75, 85)));
        panel.setBorder(BorderFactory.createCompoundBorder(border, new EmptyBorder(4, 4, 6, 4)));
        return panel;
    }

    private static JLabel description(String text, int width) {
        JLabel label = new JLabel("<html><body style='width:" + width + "px'>" + escape(text) + "</body></html>");
        label.setFont(DESCRIPTION_FONT);
        label.setForeground(MUTED);
        return label;
    }

    private static JLabel label(String text, Font font, Color color) {
        JLabel label = new JLabel(text);
        label.setFont(font);
        if (color != null) {
            label.setForeground(color);
        }
        return label;
    }

    private static JButton smallButton(String text, Runnable action) {
        JButton button = new JButton(text);
        button.setFont(DESCRIPTION_FONT);
        button.setFocusable(false);
        button.addActionListener(e -> action.run());
        return button;
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Colours the loss and conviction columns and right-aligns the numbers. */
    private static final class LossRenderer extends DefaultTableCellRenderer {
        private final LossHarvestTableModel model;

        private LossRenderer(LossHarvestTableModel model) {
            this.model = model;
        }

        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean selected, boolean focused, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focused, row, column);
            String name = model.getColumnName(table.convertColumnIndexToModel(column));
            boolean text = "Symbol".equals(name) || LossHarvestTableModel.CONVICTION.equals(name) || LossHarvestTableModel.PLAN.equals(name);
            setHorizontalAlignment(text ? SwingConstants.LEFT : SwingConstants.RIGHT);
            if (!selected) {
                setForeground(colourFor(name, table.convertRowIndexToModel(row), table));
            }
            return this;
        }

        private Color colourFor(String column, int modelRow, JTable table) {
            if ("Loss".equals(column)) {
                return LOSS;
            }
            if (LossHarvestTableModel.CONVICTION.equals(column) || LossHarvestTableModel.PLAN.equals(column)) {
                return switch (model.decisionAt(modelRow).conviction().level()) {
                    case LOW -> LOSS;
                    case HIGH -> GAIN;
                    default -> table.getForeground();
                };
            }
            return table.getForeground();
        }
    }
}
