package com.neuralarc.ui;

import com.neuralarc.util.Monetary;

import javax.swing.table.AbstractTableModel;
import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Rows of the loss-harvest prompt: every loser the plan considered, each with a checkbox. The ones the
 * plan sells start ticked; the high-conviction ones it keeps, and the ones past the gains, start
 * unticked so the operator can still overrule the recommendation.
 */
final class LossHarvestTableModel extends AbstractTableModel {
    static final int INCLUDE = 0;
    static final String CONVICTION = "Conviction";
    static final String PLAN = "Plan";
    private static final List<String> COLUMNS =
            List.of("", "Symbol", CONVICTION, PLAN, "Shares", "Avg Entry", "Last", "Loss", "Proceeds");

    private final List<LossHarvestPlanner.Decision> decisions;
    private final List<ThresholdSellCandidates.Candidate> rows;
    private final Set<String> excluded = new LinkedHashSet<>();
    private Runnable onChange = () -> { };

    LossHarvestTableModel(List<LossHarvestPlanner.Decision> decisions) {
        this.decisions = decisions == null ? List.of() : List.copyOf(decisions);
        this.rows = this.decisions.stream().map(LossHarvestPlanner.Decision::candidate).toList();
        this.decisions.stream()
                .filter(decision -> decision.action() != LossHarvestPlanner.Action.SELL)
                .forEach(decision -> excluded.add(decision.candidate().strategyId()));
    }

    LossHarvestPlanner.Decision decisionAt(int row) {
        return decisions.get(row);
    }

    void setOnChange(Runnable onChange) {
        this.onChange = onChange == null ? () -> { } : onChange;
    }

    ThresholdSellCandidates.Candidate candidateAt(int row) {
        return rows.get(row);
    }

    Set<String> selectedIds() {
        Set<String> ids = new LinkedHashSet<>();
        rows.stream().filter(this::isTicked).forEach(row -> ids.add(row.strategyId()));
        return Set.copyOf(ids);
    }

    int selectedCount() {
        return (int) rows.stream().filter(this::isTicked).count();
    }

    /** The loss the ticked rows realize, as a positive number. */
    BigDecimal selectedLoss() {
        return Monetary.round(rows.stream()
                .filter(this::isTicked)
                .map(row -> row.unrealizedPnl().negate())
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    BigDecimal selectedProceeds() {
        return Monetary.round(rows.stream()
                .filter(this::isTicked)
                .map(ThresholdSellCandidates.Candidate::estimatedProceeds)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    void selectAll() {
        excluded.clear();
        fireTableDataChanged();
        onChange.run();
    }

    void clearSelection() {
        rows.forEach(row -> excluded.add(row.strategyId()));
        fireTableDataChanged();
        onChange.run();
    }

    private boolean isTicked(ThresholdSellCandidates.Candidate row) {
        return !excluded.contains(row.strategyId());
    }

    @Override
    public int getRowCount() {
        return rows.size();
    }

    @Override
    public int getColumnCount() {
        return COLUMNS.size();
    }

    @Override
    public String getColumnName(int column) {
        return COLUMNS.get(column);
    }

    @Override
    public Class<?> getColumnClass(int column) {
        return column == INCLUDE ? Boolean.class : String.class;
    }

    @Override
    public boolean isCellEditable(int row, int column) {
        return column == INCLUDE;
    }

    @Override
    public void setValueAt(Object value, int row, int column) {
        if (column != INCLUDE) {
            return;
        }
        String id = rows.get(row).strategyId();
        if (Boolean.TRUE.equals(value)) {
            excluded.remove(id);
        } else {
            excluded.add(id);
        }
        fireTableRowsUpdated(row, row);
        onChange.run();
    }

    @Override
    public Object getValueAt(int rowIndex, int column) {
        ThresholdSellCandidates.Candidate row = rows.get(rowIndex);
        return switch (COLUMNS.get(column)) {
            case "" -> isTicked(row);
            case "Symbol" -> row.symbol();
            case CONVICTION -> decisions.get(rowIndex).conviction().label();
            case PLAN -> decisions.get(rowIndex).action().label();
            case "Shares" -> String.valueOf(row.shares());
            case "Avg Entry" -> "$" + row.averageCost().toPlainString();
            case "Last" -> "$" + row.lastPrice().toPlainString();
            case "Loss" -> "-$" + row.unrealizedPnl().negate().toPlainString()
                    + " (" + row.pnlPercent().toPlainString() + "%)";
            case "Proceeds" -> "$" + row.estimatedProceeds().toPlainString();
            default -> "";
        };
    }
}
