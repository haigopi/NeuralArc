package com.neuralarc.ui;

import com.neuralarc.analytics.HoldConviction;
import com.neuralarc.model.MarketBar;
import com.neuralarc.util.FontLoader;
import com.neuralarc.util.ThemeColors;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Works out a {@link HoldConviction} for each losing symbol before the loss-harvest prompt opens.
 *
 * <p>One daily-bars request per symbol, run off the EDT. The operator waits on a small modal window
 * that names the stock being read, because the recommendation is only worth showing once every loser
 * has been judged. A symbol whose history cannot be read is ranked neutral, with that as its reason;
 * Skip stops reading and ranks the rest the same way.
 */
final class LossHarvestAnalysis {
    /** Where daily bars come from: the broker's market data. */
    interface BarSource {
        List<MarketBar> dailyBars(String symbol, LocalDate start, LocalDate end) throws Exception;
    }

    /** Told before each symbol is read: its position in the list (from 1) and the total. */
    interface Progress {
        void reading(String symbol, int index, int total);
    }

    private static final Color MUTED = ThemeColors.color("NeuralArc.Detail.titleForeground", new Color(157, 166, 179));

    private LossHarvestAnalysis() {
    }

    /** Reads and scores every symbol in order; never throws. Stops early when {@code cancelled} is set. */
    static Map<String, HoldConviction.Assessment> assessAll(
            List<String> symbols, BarSource source, LocalDate today, Progress progress, AtomicBoolean cancelled) {
        Map<String, HoldConviction.Assessment> result = new LinkedHashMap<>();
        List<String> keys = symbols == null ? List.of() : symbols.stream().map(LossHarvestPlanner::key).distinct().toList();
        for (int i = 0; i < keys.size(); i++) {
            String symbol = keys.get(i);
            if (source == null) {
                result.put(symbol, HoldConviction.Assessment.unknown(symbol,
                        "Not connected to market data, so it was ranked by the size of its loss."));
                continue;
            }
            if (cancelled != null && cancelled.get()) {
                result.put(symbol, HoldConviction.Assessment.unknown(symbol,
                        "Analysis was skipped, so it was ranked by the size of its loss."));
                continue;
            }
            progress.reading(symbol, i + 1, keys.size());
            try {
                List<MarketBar> bars = source.dailyBars(symbol,
                        today.minusDays(HoldConviction.LOOKBACK_CALENDAR_DAYS), today);
                result.put(symbol, HoldConviction.assess(symbol, bars));
            } catch (Exception ex) {
                result.put(symbol, HoldConviction.Assessment.unknown(symbol,
                        "Price history could not be read (" + ex.getMessage() + "), so it was ranked by the size of its loss."));
            }
        }
        return result;
    }

    /**
     * Scores {@code symbols} while a modal "Analyzing…" window keeps the operator informed, and returns
     * once all are done. Call on the EDT. Without a screen it simply runs inline.
     */
    static Map<String, HoldConviction.Assessment> run(Component parent, List<String> symbols, BarSource source) {
        LocalDate today = LocalDate.now();
        if (symbols == null || symbols.isEmpty()) {
            return Map.of();
        }
        AtomicBoolean cancelled = new AtomicBoolean();
        if (GraphicsEnvironment.isHeadless() || !SwingUtilities.isEventDispatchThread()) {
            return assessAll(symbols, source, today, (symbol, index, total) -> { }, cancelled);
        }
        JDialog dialog = new JDialog(JOptionPane.getFrameForComponent(parent), LossHarvestDialog.TITLE, true);
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        JLabel headline = new JLabel("Analyzing your losing positions before recommending which to sell…");
        headline.setFont(FontLoader.ui(Font.BOLD, 12f));
        JLabel detail = new JLabel("Reading a year of price history for " + symbols.size() + " stock"
                + (symbols.size() == 1 ? "" : "s") + ".");
        detail.setFont(FontLoader.ui(Font.PLAIN, 11f));
        detail.setForeground(MUTED);
        JProgressBar bar = new JProgressBar(0, symbols.size());
        bar.setStringPainted(true);
        bar.setString("0 of " + symbols.size());
        JButton skip = new JButton("Skip Analysis");
        DialogButtonStyles.apply(skip, "icons/close.svg");
        skip.setToolTipText(TooltipStyler.text(
                "Stop reading price history. Stocks not yet analysed are ranked by the size of their loss."));
        skip.addActionListener(event -> {
            cancelled.set(true);
            skip.setEnabled(false);
            detail.setText("Finishing the stock in progress…");
        });

        JPanel text = new JPanel(new BorderLayout(0, 4));
        text.setOpaque(false);
        text.add(headline, BorderLayout.NORTH);
        text.add(detail, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        buttons.setOpaque(false);
        buttons.add(skip);
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(new EmptyBorder(16, 18, 12, 18));
        root.add(text, BorderLayout.NORTH);
        root.add(bar, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(root);

        Map<String, HoldConviction.Assessment>[] result = new Map[]{Map.of()};
        SwingWorker<Map<String, HoldConviction.Assessment>, Object[]> worker = new SwingWorker<>() {
            @Override
            protected Map<String, HoldConviction.Assessment> doInBackground() {
                return assessAll(symbols, source, today, (symbol, index, total) -> publish(new Object[]{symbol, index, total}),
                        cancelled);
            }

            @Override
            protected void process(List<Object[]> updates) {
                Object[] latest = updates.get(updates.size() - 1);
                int index = (Integer) latest[1];
                int total = (Integer) latest[2];
                if (!cancelled.get()) {
                    detail.setText("Reading " + latest[0] + ": trend, momentum, volatility and buying pressure.");
                }
                bar.setValue(index - 1);
                bar.setString(index + " of " + total);
            }

            @Override
            protected void done() {
                try {
                    result[0] = get();
                } catch (Exception ex) {
                    result[0] = Map.of();
                }
                dialog.dispose();
            }
        };
        dialog.pack();
        dialog.setSize(Math.max(dialog.getWidth(), 520), dialog.getHeight());
        dialog.setLocationRelativeTo(parent);
        worker.execute();
        dialog.setVisible(true); // blocks here, with the EDT still pumping, until done() disposes it
        return result[0];
    }
}
