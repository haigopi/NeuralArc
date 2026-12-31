package com.neuralarc.ui;

import com.formdev.flatlaf.FlatClientProperties;
import com.neuralarc.model.IntradayValueSample;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.ui.chart.IntradayValueChart;
import com.neuralarc.util.FontLoader;

import javax.swing.ButtonGroup;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * The Account Equity chart with its range selector. Everything shown comes from memory: today's readings
 * from the recorder and longer ranges from {@link AccountEquityHistory}.
 */
final class AccountEquityPanel extends JPanel {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US);
    private static final DateTimeFormatter DAY_YEAR = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US);

    private final IntradayValueChart chart;
    private final AccountEquityHistory history;
    private final Function<StrategyMode, List<IntradayValueSample>> today;
    private final List<JToggleButton> rangeButtons = new ArrayList<>();
    private AccountEquityRange range = AccountEquityRange.D1;
    private StrategyMode mode = StrategyMode.PAPER;

    AccountEquityPanel(AccountEquityHistory history, Function<StrategyMode, List<IntradayValueSample>> today,
                       Executor background, ZoneId displayZone) {
        super(new BorderLayout(0, 4));
        this.history = history;
        this.today = today;
        this.chart = new IntradayValueChart(displayZone);
        setOpaque(false);
        add(chart, BorderLayout.CENTER);
        add(rangeSelector(), BorderLayout.SOUTH);
        background.execute(() -> {
            for (StrategyMode each : StrategyMode.values()) {
                history.loadSaved(each);
            }
            SwingUtilities.invokeLater(this::render);
        });
    }

    /** Shows {@code mode}'s line for the selected range; call on the EDT. */
    void show(StrategyMode mode) {
        this.mode = mode;
        render();
    }

    IntradayValueChart chart() {
        return chart;
    }

    List<JToggleButton> rangeButtons() {
        return List.copyOf(rangeButtons);
    }

    private void render() {
        String account = mode == StrategyMode.LIVE ? "Live account" : "Paper account";
        List<IntradayValueSample> live = today.apply(mode);
        if (range == AccountEquityRange.D1) {
            chart.setSamples(live, account);
            return;
        }
        AccountEquityHistory.Series series = history.series(mode, range, live);
        String title = capitalized(range.description());
        String suffix = range.description();
        if (series.partial()) {
            // The account is younger than the range, so say what is really being measured.
            String since = DAY_YEAR.format(series.samples().get(0).minute().atZone(AccountEquityRecorder.SESSION_ZONE));
            title = "Since " + since;
            suffix = "since " + since;
        }
        DateTimeFormatter axis = range == AccountEquityRange.ALL || range == AccountEquityRange.M12
                ? DAY_YEAR.withZone(AccountEquityRecorder.SESSION_ZONE)
                : DAY.withZone(AccountEquityRecorder.SESSION_ZONE);
        DateTimeFormatter reading = range == AccountEquityRange.W1
                ? DAY_TIME.withZone(chart.displayZone())
                : DAY_YEAR.withZone(AccountEquityRecorder.SESSION_ZONE);
        chart.setSpan(series.samples(), account, new IntradayValueChart.Span(title, suffix, axis, reading,
                "No account history from Alpaca yet."));
    }

    private static String capitalized(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** One row of buttons, wrapping onto more when the panel is too narrow for all of them. */
    private JPanel rangeSelector() {
        JPanel panel = new JPanel(new GridLayout(1, 0, 2, 2));
        panel.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        for (AccountEquityRange each : AccountEquityRange.values()) {
            JToggleButton button = new JToggleButton(each.label(), each == range);
            button.setFont(FontLoader.ui(java.awt.Font.BOLD, 11f));
            button.setFocusable(false);
            button.setMargin(new Insets(2, 3, 2, 3));
            button.putClientProperty(FlatClientProperties.MINIMUM_WIDTH, 0);
            button.setToolTipText(TooltipStyler.text("Show account equity: " + each.description() + "."));
            button.addActionListener(event -> {
                range = each;
                render();
            });
            group.add(button);
            panel.add(button);
            rangeButtons.add(button);
        }
        panel.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent event) {
                int widest = rangeButtons.stream().mapToInt(b -> b.getPreferredSize().width).max().orElse(1);
                int perRow = Math.max(1, (panel.getWidth() + 2) / (widest + 2));
                int rows = (rangeButtons.size() + perRow - 1) / perRow;
                GridLayout layout = (GridLayout) panel.getLayout();
                if (layout.getRows() != rows) {
                    layout.setRows(rows);
                    panel.revalidate();
                }
            }
        });
        return panel;
    }
}
