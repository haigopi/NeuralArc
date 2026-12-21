package com.neuralarc.ui;

import com.neuralarc.model.SellSubmissionType;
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
    private static final int VISIBLE_ROWS = 8;

    private final LossHarvestPlanner.Plan plan;
    private final LossHarvestTableModel model;
    private final JRadioButton limitOrder = new JRadioButton("Patient – limit sell near the last price", true);
    private final JRadioButton marketOrder = new JRadioButton("Immediate – market sell now");
    private final JLabel summary = new JLabel();
    private final JLabel orderSummary = label("", UI_FONT, MUTED);
    private final JLabel why = new JLabel();
    private JTable table;
    private final JButton proceedButton = new JButton();
    private final JPanel root;
    private boolean confirmed;

    LossHarvestDialog(LossHarvestPlanner.Plan plan, String scopeLabel) {
        this.plan = plan;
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
        body.add(executionSection(), BorderLayout.SOUTH);
        root.add(body, BorderLayout.CENTER);
        root.add(footer(), BorderLayout.SOUTH);

        limitOrder.addActionListener(e -> refresh());
        marketOrder.addActionListener(e -> refresh());
        model.setOnChange(this::refresh);
        refresh();
        showWhy(0);
    }

    static Optional<LossHarvestSelection> show(Component parent, LossHarvestPlanner.Plan plan, String scopeLabel) {
        LossHarvestDialog content = new LossHarvestDialog(plan, scopeLabel);
        Frame owner = JOptionPane.getFrameForComponent(parent);
        JDialog dialog = new JDialog(owner, TITLE, true);
        dialog.setContentPane(content.root);
        content.proceedButton.addActionListener(e -> {
            content.confirmed = true;
            dialog.dispose();
        });
        dialog.getRootPane().setDefaultButton(content.proceedButton);
        dialog.pack();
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
                model.selectedIds());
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
        JPanel section = section("Losing positions to sell");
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
                + "total past your gains is left out. If you buy the same stock back within 30 days, the IRS wash-sale rule disallows "
                + "the loss, so keep strategies on these symbols from re-entering until then. Conviction is read from price history "
                + "only; it ranks your losers against each other and is not a forecast or tax advice.", PROSE_WIDTH), BorderLayout.SOUTH);
        section.add(below, BorderLayout.SOUTH);
        return section;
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
                + Monetary.round(plan.target().subtract(loss)).toPlainString() + "</b></body></html>");
        boolean market = marketOrder.isSelected();
        String overTarget = loss.compareTo(plan.target()) > 0
                ? "  ·  ticked losses exceed your gains: weakest first, only up to $" + plan.target().toPlainString() + " will be sold"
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
