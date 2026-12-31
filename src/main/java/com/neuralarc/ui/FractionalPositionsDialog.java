package com.neuralarc.ui;

import com.neuralarc.util.FontLoader;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Shows each fraction with its gain or loss, and the total for the ticked ones, before anything is sold. */
final class FractionalPositionsDialog {
    static final String TITLE = "Close Fractional Positions";

    private FractionalPositionsDialog() {
    }

    /** @return the ticked rows, or an empty list when the operator backs out. */
    static List<FractionalPositions.Row> show(Component parent, List<FractionalPositions.Row> rows, String modeLabel) {
        boolean[] ticked = new boolean[rows.size()];
        Arrays.fill(ticked, true);
        JLabel total = new JLabel();
        total.setFont(FontLoader.ui(Font.BOLD, 13f));
        Runnable refresh = () -> total.setText(FractionalPositions.summary(selected(rows, ticked)));

        String[] columns = {"Close", "Symbol", "Shares", "Price", "Value", "Gain / Loss"};
        AbstractTableModel model = new AbstractTableModel() {
            @Override
            public int getRowCount() {
                return rows.size();
            }

            @Override
            public int getColumnCount() {
                return columns.length;
            }

            @Override
            public String getColumnName(int column) {
                return columns[column];
            }

            @Override
            public Class<?> getColumnClass(int column) {
                return column == 0 ? Boolean.class : String.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 0;
            }

            @Override
            public Object getValueAt(int index, int column) {
                FractionalPositions.Row row = rows.get(index);
                return switch (column) {
                    case 0 -> ticked[index];
                    case 1 -> row.symbol();
                    case 2 -> row.quantity().stripTrailingZeros().toPlainString();
                    case 3 -> FractionalPositions.money(row.price());
                    case 4 -> FractionalPositions.money(row.value());
                    default -> FractionalPositions.money(row.pnl());
                };
            }

            @Override
            public void setValueAt(Object value, int index, int column) {
                ticked[index] = Boolean.TRUE.equals(value);
                fireTableCellUpdated(index, column);
                refresh.run();
            }
        };
        JTable table = new JTable(model);
        table.setRowHeight(24);
        table.getTableHeader().setReorderingAllowed(false);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(520, Math.min(320, 40 + rows.size() * 24)));

        JLabel intro = new JLabel("<html><body style='width:500px'><b>" + modeLabel + "</b> positions smaller than one"
                + " share. Each ticked one is closed with a market order, so the final amount can differ. Fractions"
                + " trade in regular market hours; outside them Alpaca may queue or reject the order.</body></html>");
        intro.setFont(FontLoader.ui(Font.PLAIN, 12f));
        refresh.run();

        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        panel.add(intro, BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(total, BorderLayout.SOUTH);

        Object[] options = {"Close Selected", "Cancel"};
        int choice = JOptionPane.showOptionDialog(parent, panel, TITLE, JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, options[1]);
        return choice == 0 ? selected(rows, ticked) : List.of();
    }

    private static List<FractionalPositions.Row> selected(List<FractionalPositions.Row> rows, boolean[] ticked) {
        List<FractionalPositions.Row> selected = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (ticked[i]) {
                selected.add(rows.get(i));
            }
        }
        return selected;
    }
}
