package com.neuralarc.ui.chart;

import com.formdev.flatlaf.FlatLaf;
import com.neuralarc.model.IntradayValueSample;
import com.neuralarc.util.FontLoader;
import com.neuralarc.util.Monetary;
import com.neuralarc.util.ThemeColors;

import javax.swing.JComponent;
import javax.swing.UIManager;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * A value over time as a single line: today one point per minute, or a longer {@link Span}. Used for the
 * broker account's equity at the top of the window and one workspace's holdings beside the grid.
 *
 * <p>The header states the latest value and the day's change against its baseline (the previous
 * close), with an explicit sign so the direction never rests on colour alone. The baseline is drawn as a
 * dashed reference line in its own color, so above or below it reads as up or down on the day at a glance. The
 * plot keeps a thin line over a faint area, recessive gridlines and time labels at the ends; hovering
 * shows a crosshair and the exact reading for that minute. One series, so the title names it and
 * there is no legend.
 */
public final class IntradayValueChart extends JComponent {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
    private static final int LEFT_AXIS = 58;
    private static final int HEADER = 40;
    private static final int BOTTOM_AXIS = 20;

    private final ZoneId displayZone;
    private List<IntradayValueSample> samples = List.of();
    private String scopeLabel = "";
    private final String title;
    private String baselineLabel = "Prev close";
    private int hoverIndex = -1;
    private Span span;

    /**
     * How to word and label a line that covers more than today. {@code title} heads it ("Past month"),
     * {@code suffix} follows the change ("past month"), {@code axis} and {@code reading} format the end
     * labels and the hovered point, and {@code emptyMessage} stands in while there is no data.
     */
    public record Span(String title, String suffix, DateTimeFormatter axis, DateTimeFormatter reading,
                       String emptyMessage) {
    }

    public IntradayValueChart(ZoneId displayZone) {
        this("Account Equity", displayZone);
    }

    /** {@code title} names the line, e.g. "Account Equity" or "Workspace Value". */
    public IntradayValueChart(String title, ZoneId displayZone) {
        this.title = title == null ? "" : title;
        this.displayZone = displayZone == null ? ZoneId.systemDefault() : displayZone;
        setOpaque(false);
        setPreferredSize(new Dimension(420, 180));
        setMinimumSize(new Dimension(220, 120));
        getAccessibleContext().setAccessibleName(this.title + " today");
        MouseAdapter hover = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent event) {
                setHoverIndex(indexAt(event.getX()));
            }

            @Override
            public void mouseExited(MouseEvent event) {
                setHoverIndex(-1);
            }
        };
        addMouseListener(hover);
        addMouseMotionListener(hover);
    }

    /** A bare JComponent has no accessible context; screen readers get the headline through this one. */
    @Override
    public javax.accessibility.AccessibleContext getAccessibleContext() {
        if (accessibleContext == null) {
            accessibleContext = new AccessibleJComponent() {
                @Override
                public javax.accessibility.AccessibleRole getAccessibleRole() {
                    return javax.accessibility.AccessibleRole.PANEL;
                }
            };
        }
        return accessibleContext;
    }

    /** Replaces the series; {@code scopeLabel} names what it covers, e.g. "Paper · all workspaces". */
    public void setSamples(List<IntradayValueSample> samples, String scopeLabel) {
        setSamples(samples, scopeLabel, "Prev close");
    }

    /** As above, naming the dashed baseline, e.g. "Prev close" or "Day start". */
    public void setSamples(List<IntradayValueSample> samples, String scopeLabel, String baselineLabel) {
        apply(samples, scopeLabel, baselineLabel, null);
    }

    /**
     * Shows a multi-day line. Each sample's baseline is the value the range starts from, so the change is
     * measured over the range; points are evenly spaced (closed nights and weekends take no room) and no
     * previous-close line is drawn.
     */
    public void setSpan(List<IntradayValueSample> samples, String scopeLabel, Span span) {
        apply(samples, scopeLabel, null, span);
    }

    public ZoneId displayZone() {
        return displayZone;
    }

    private void apply(List<IntradayValueSample> samples, String scopeLabel, String baselineLabel, Span nextSpan) {
        List<IntradayValueSample> next = samples == null ? List.of() : List.copyOf(samples);
        String nextLabel = scopeLabel == null ? "" : scopeLabel;
        String nextBaseline = baselineLabel == null || baselineLabel.isBlank() ? "Prev close" : baselineLabel;
        if (Objects.equals(nextSpan, span) && next.equals(this.samples) && nextLabel.equals(this.scopeLabel) && nextBaseline.equals(this.baselineLabel)) {
            return;
        }
        this.samples = next;
        this.span = nextSpan;
        this.scopeLabel = nextLabel;
        this.baselineLabel = nextBaseline;
        if (hoverIndex >= next.size()) {
            hoverIndex = -1;
        }
        getAccessibleContext().setAccessibleName(title + " " + suffix());
        getAccessibleContext().setAccessibleDescription(headline());
        repaint();
    }

    List<IntradayValueSample> samples() {
        return samples;
    }

    /** "$20,512.40  +$312.10 (+1.54%) today", or a waiting message before the first sample. */
    public String headline() {
        if (samples.isEmpty()) {
            return span == null ? "Waiting for the first reading" : span.emptyMessage();
        }
        IntradayValueSample last = samples.get(samples.size() - 1);
        return money(last.value()) + "  " + change(last.baseline(), last.value()) + " " + suffix();
    }

    private String suffix() {
        return span == null ? "today" : span.suffix();
    }

    /** Signed change from {@code start} to {@code value}, with its percent: "+$312.10 (+1.54%)". */
    static String change(BigDecimal start, BigDecimal value) {
        BigDecimal delta = Monetary.round(value.subtract(start));
        String sign = delta.signum() < 0 ? "-" : "+";
        String text = sign + "$" + String.format(Locale.US, "%,.2f", delta.abs());
        if (start.signum() > 0) {
            BigDecimal percent = delta.multiply(BigDecimal.valueOf(100)).divide(start, 2, RoundingMode.HALF_UP);
            text += " (" + sign + percent.abs().toPlainString() + "%)";
        }
        return text;
    }

    /** Index of the sample nearest to plot x-coordinate {@code x}, or -1 with nothing to point at. */
    int indexAt(int x) {
        if (samples.isEmpty()) {
            return -1;
        }
        Insets insets = getInsets();
        int left = insets.left + LEFT_AXIS;
        int width = getWidth() - left - insets.right - 8;
        if (width <= 0 || samples.size() == 1) {
            return 0;
        }
        double fraction = Math.max(0, Math.min(1, (x - left) / (double) width));
        if (span != null) {
            return (int) Math.round(fraction * (samples.size() - 1));
        }
        long start = samples.get(0).minute().getEpochSecond();
        long span = samples.get(samples.size() - 1).minute().getEpochSecond() - start;
        long target = start + Math.round(fraction * span);
        int best = 0;
        for (int i = 1; i < samples.size(); i++) {
            long distance = Math.abs(samples.get(i).minute().getEpochSecond() - target);
            if (distance < Math.abs(samples.get(best).minute().getEpochSecond() - target)) {
                best = i;
            }
        }
        return best;
    }

    private void setHoverIndex(int index) {
        if (index != hoverIndex) {
            hoverIndex = index;
            repaint();
        }
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Insets insets = getInsets();
            int x0 = insets.left + 8;
            int y0 = insets.top + 6;
            int right = getWidth() - insets.right - 8;
            paintHeader(g, x0, y0, right);
            int plotLeft = insets.left + LEFT_AXIS;
            int plotTop = y0 + HEADER;
            int plotBottom = getHeight() - insets.bottom - BOTTOM_AXIS;
            if (plotBottom - plotTop < 30 || right - plotLeft < 60) {
                return;
            }
            if (samples.isEmpty()) {
                g.setFont(FontLoader.ui(Font.PLAIN, 11f));
                g.setColor(mutedText());
                String message = span == null
                        ? "The first point appears once the Alpaca account is read."
                        : span.emptyMessage();
                FontMetrics metrics = g.getFontMetrics();
                g.drawString(message, (plotLeft + right - metrics.stringWidth(message)) / 2, (plotTop + plotBottom) / 2);
                return;
            }
            paintPlot(g, plotLeft, plotTop, right, plotBottom);
        } finally {
            g.dispose();
        }
    }

    private void paintHeader(Graphics2D g, int x, int y, int right) {
        g.setFont(FontLoader.ui(Font.BOLD, 12f));
        FontMetrics titleMetrics = g.getFontMetrics();
        g.setColor(primaryText());
        g.drawString(title, x, y + titleMetrics.getAscent());
        int afterTitle = x + titleMetrics.stringWidth(title) + 8;
        g.setFont(FontLoader.ui(Font.PLAIN, 11f));
        g.setColor(mutedText());
        g.drawString((span == null ? "Today" : span.title()) + (scopeLabel.isBlank() ? "" : " · " + scopeLabel), afterTitle, y + titleMetrics.getAscent());
        if (samples.isEmpty()) {
            return;
        }
        IntradayValueSample last = samples.get(samples.size() - 1);
        int line2 = y + titleMetrics.getHeight() + g.getFontMetrics().getAscent() + 2;
        g.setFont(FontLoader.ui(Font.BOLD, 15f));
        String value = money(last.value());
        g.setColor(primaryText());
        g.drawString(value, x, line2 + 2);
        int afterValue = x + g.getFontMetrics().stringWidth(value) + 10;
        g.setFont(FontLoader.ui(Font.BOLD, 11f));
        g.setColor(ChartPalette.signColor(last.dayChange().doubleValue()));
        String dayChange = change(last.baseline(), last.value()) + " " + suffix();
        g.drawString(dayChange, afterValue, line2 + 2);
    }

    private void paintPlot(Graphics2D g, int left, int top, int right, int bottom) {
        double previousClose = samples.get(samples.size() - 1).baseline().doubleValue();
        // The baseline is in range (over a span it is the first point), so the reference line stays on the plot.
        double min = Math.min(previousClose, samples.stream().mapToDouble(s -> s.value().doubleValue()).min().orElse(0));
        double max = Math.max(previousClose, samples.stream().mapToDouble(s -> s.value().doubleValue()).max().orElse(0));
        double pad = Math.max((max - min) * 0.12, Math.max(1, Math.abs(max) * 0.002));
        double low = min - pad;
        double high = max + pad;

        g.setFont(FontLoader.ui(Font.PLAIN, 10f));
        FontMetrics metrics = g.getFontMetrics();
        for (int i = 0; i <= 2; i++) {
            double value = low + (high - low) * i / 2.0;
            int y = yFor(value, low, high, top, bottom);
            g.setColor(gridColor());
            g.drawLine(left, y, right, y);
            g.setColor(mutedText());
            // On a quiet day "$20.5K" would repeat on every gridline; whole dollars keep them distinct.
            String label = high - low < 300 ? String.format(Locale.US, "$%,.0f", value) : compactMoney(value);
            g.drawString(label, left - 6 - metrics.stringWidth(label), y + metrics.getAscent() / 2 - 1);
        }

        long start = samples.get(0).minute().getEpochSecond();
        long seconds = Math.max(1, samples.get(samples.size() - 1).minute().getEpochSecond() - start);
        int[] xs = new int[samples.size()];
        int[] ys = new int[samples.size()];
        for (int i = 0; i < samples.size(); i++) {
            double fraction = span == null
                    ? (samples.get(i).minute().getEpochSecond() - start) / (double) seconds
                    : i / (double) Math.max(1, samples.size() - 1);
            xs[i] = samples.size() == 1 ? right : left + (int) Math.round(fraction * (right - left));
            ys[i] = yFor(samples.get(i).value().doubleValue(), low, high, top, bottom);
        }

        if (span == null) {
            paintBaseline(g, previousClose, low, high, left, top, right, bottom);
        }

        Color line = lineColor();
        if (samples.size() > 1) {
            Path2D.Double area = new Path2D.Double();
            Path2D.Double path = new Path2D.Double();
            area.moveTo(xs[0], bottom);
            for (int i = 0; i < xs.length; i++) {
                area.lineTo(xs[i], ys[i]);
                if (i == 0) {
                    path.moveTo(xs[i], ys[i]);
                } else {
                    path.lineTo(xs[i], ys[i]);
                }
            }
            area.lineTo(xs[xs.length - 1], bottom);
            area.closePath();
            g.setPaint(new GradientPaint(0, top, withAlpha(line, 70), 0, bottom, withAlpha(line, 0)));
            g.fill(area);
            g.setColor(line);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(path);
        }
        int lastIndex = samples.size() - 1;
        dot(g, xs[lastIndex], ys[lastIndex], line);

        g.setColor(mutedText());
        DateTimeFormatter axis = span == null ? TIME.withZone(displayZone) : span.axis();
        String first = axis.format(samples.get(0).minute());
        String last = axis.format(samples.get(lastIndex).minute());
        int labelY = bottom + metrics.getAscent() + 4;
        g.drawString(first, left, labelY);
        if (lastIndex > 0 && right - metrics.stringWidth(last) > left + metrics.stringWidth(first) + 12) {
            g.drawString(last, right - metrics.stringWidth(last), labelY);
        }

        if (hoverIndex >= 0 && hoverIndex < samples.size()) {
            paintHover(g, xs[hoverIndex], ys[hoverIndex], top, bottom, left, right, line);
        }
    }

    private void paintBaseline(Graphics2D g, double previousClose, double low, double high,
                               int left, int top, int right, int bottom) {
        FontMetrics metrics = g.getFontMetrics();
        int closeY = yFor(previousClose, low, high, top, bottom);
        // Its own hue, so the reference line never reads as a gridline or as part of the value line.
        g.setColor(baselineColor());
        g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{4f, 4f}, 0f));
        g.drawLine(left, closeY, right, closeY);
        g.setStroke(new BasicStroke(1f));
        String closeLabel = baselineLabel;
        g.drawString(closeLabel, right - metrics.stringWidth(closeLabel),
                closeY < top + metrics.getHeight() ? closeY + metrics.getAscent() + 2 : closeY - 3);
    }

    private void paintHover(Graphics2D g, int x, int y, int top, int bottom, int left, int right, Color line) {
        g.setColor(withAlpha(mutedText(), 150));
        g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{3f, 3f}, 0f));
        g.drawLine(x, top, x, bottom);
        g.setStroke(new BasicStroke(1f));
        dot(g, x, y, line);

        IntradayValueSample sample = samples.get(hoverIndex);
        String[] rows = {
                (span == null ? TIME.withZone(displayZone) : span.reading()).format(sample.minute()),
                money(sample.value()),
                change(sample.baseline(), sample.value()) + " since "
                        + (span == null ? baselineLabel.toLowerCase(Locale.US)
                        : span.axis().format(samples.get(0).minute()))
        };
        g.setFont(FontLoader.ui(Font.PLAIN, 11f));
        FontMetrics metrics = g.getFontMetrics();
        int width = 0;
        for (String row : rows) {
            width = Math.max(width, metrics.stringWidth(row));
        }
        width += 16;
        int height = rows.length * metrics.getHeight() + 10;
        int boxX = x + 12 + width > right ? x - 12 - width : x + 12;
        boxX = Math.max(left, boxX);
        int boxY = Math.max(top, Math.min(y - height / 2, bottom - height));
        g.setColor(tooltipBackground());
        g.fillRoundRect(boxX, boxY, width, height, 8, 8);
        g.setColor(gridColor());
        g.drawRoundRect(boxX, boxY, width, height, 8, 8);
        int textY = boxY + 5 + metrics.getAscent();
        for (int i = 0; i < rows.length; i++) {
            g.setFont(FontLoader.ui(i == 1 ? Font.BOLD : Font.PLAIN, 11f));
            g.setColor(i == 1 ? primaryText() : mutedText());
            g.drawString(rows[i], boxX + 8, textY);
            textY += metrics.getHeight();
        }
    }

    private void dot(Graphics2D g, int x, int y, Color fill) {
        g.setColor(tooltipBackground());
        g.fillOval(x - 6, y - 6, 12, 12);
        g.setColor(fill);
        g.fillOval(x - 4, y - 4, 8, 8);
    }

    private static int yFor(double value, double low, double high, int top, int bottom) {
        double fraction = high == low ? 0.5 : (value - low) / (high - low);
        return (int) Math.round(bottom - fraction * (bottom - top));
    }

    static String compactMoney(double value) {
        double abs = Math.abs(value);
        String sign = value < 0 ? "-" : "";
        if (abs >= 1_000_000) {
            return sign + "$" + String.format(Locale.US, "%.2fM", abs / 1_000_000);
        }
        if (abs >= 10_000) {
            return sign + "$" + String.format(Locale.US, "%.1fK", abs / 1_000);
        }
        return sign + "$" + String.format(Locale.US, "%,.0f", abs);
    }

    private static String money(BigDecimal value) {
        return (value.signum() < 0 ? "-$" : "$") + String.format(Locale.US, "%,.2f", Monetary.round(value).abs());
    }

    private static boolean dark() {
        return FlatLaf.isLafDark();
    }

    private static Color primaryText() {
        Color color = UIManager.getColor("Label.foreground");
        return color == null ? ChartPalette.TEXT_PRIMARY : color;
    }

    private static Color mutedText() {
        return dark() ? new Color(150, 156, 168) : ChartPalette.TEXT_MUTED;
    }

    private static Color gridColor() {
        return dark() ? new Color(255, 255, 255, 28) : ChartPalette.GRID;
    }

    private static Color lineColor() {
        // The dashboard accent, lifted for the dark surface so the 2px line keeps its contrast.
        return dark() ? new Color(102, 144, 227) : ChartPalette.ACCENT;
    }

    static Color baselineColor() {
        return ThemeColors.color("NeuralArc.statusWarning", new Color(196, 138, 24));
    }

    private static Color tooltipBackground() {
        Color panel = UIManager.getColor("Panel.background");
        return panel == null ? Color.WHITE : panel;
    }

    private static Color withAlpha(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha);
    }
}
