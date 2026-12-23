package com.neuralarc.analytics;

import com.neuralarc.model.MarketBar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * How much conviction a losing holding deserves: is it a strong business in a temporary dip worth
 * holding through, or a stock in a sustained decline whose loss is better booked now?
 *
 * <p>Used by year-end loss harvesting to sell the weakest losers first and keep the strong ones (a
 * mega-cap in a long-term uptrend that is merely down from where it was bought). It reasons only from
 * the daily price and volume history already available from the broker's market data, about a year of
 * it, with no AI call and no outside opinion:
 * <ul>
 *   <li>long-term trend: price against the 200-day average, and whether that average is rising;</li>
 *   <li>trend health: the 50-day average against the 200-day;</li>
 *   <li>momentum: 6- and 12-month returns, RSI(14), and MACD against its signal;</li>
 *   <li>damage: distance below the 1-year high;</li>
 *   <li>risk: annualised volatility over the last 60 sessions;</li>
 *   <li>who is trading it: whether the accumulation/distribution line agrees with the price.</li>
 * </ul>
 * Each signal adds or subtracts points from a neutral 50 and carries a one-line reason, so the
 * recommendation can always say why. The score is clamped to 0..100.
 *
 * <p>This is a ranking aid, not a forecast: it says which losers look weakest relative to each other,
 * from price history alone.
 */
public final class HoldConviction {
    /** At or above this score a loser is kept rather than harvested. */
    public static final int HIGH_AT = 65;
    /** At or below this score a loser is a clear candidate to sell. */
    public static final int LOW_AT = 40;
    /** Fewer sessions than this is too little history to judge; the result is {@link Level#UNKNOWN}. */
    public static final int MIN_SESSIONS = 60;
    /** Calendar days of daily bars to request so the 200-day average and its slope are available. */
    public static final int LOOKBACK_CALENDAR_DAYS = 420;

    private static final int YEAR = 252;
    private static final int HALF_YEAR = 126;
    private static final int VOLATILITY_WINDOW = 60;
    private static final int SLOPE_WINDOW = 20;
    private static final int FLOW_WINDOW = 50;
    private static final int TOP_REASONS = 3;

    private HoldConviction() {
    }

    public enum Level {
        LOW("Low"),
        MEDIUM("Medium"),
        HIGH("High"),
        UNKNOWN("Unknown");

        private final String label;

        Level(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * Families of signals, so a strategy can judge a stock only on what matters over its holding
     * period. A dip buyer, for example, leaves out {@link #TIMING}: short-term weakness is the dip it
     * is buying, not a reason against it.
     */
    public enum Group {
        /** 200-day trend and its slope, 12-month return, distance below the 1-year high. */
        LONG_TERM(38),
        /** 50-day against 200-day average, 6-month return. */
        MEDIUM_TERM(18),
        /** RSI, MACD, accumulation/distribution. */
        TIMING(14),
        /** Volatility. */
        RISK(8);

        private final int maxPoints;

        Group(int maxPoints) {
            this.maxPoints = maxPoints;
        }

        /** The most points this group's signals can add or take away together. */
        public int maxPoints() {
            return maxPoints;
        }
    }

    /** Every group: what loss harvesting uses. */
    public static final Set<Group> ALL_GROUPS = Collections.unmodifiableSet(EnumSet.allOf(Group.class));

    /**
     * One signal: points added to (or taken from) the neutral 50, why, and which group it belongs to
     * ({@code null} for a reason that is not a signal, such as missing history).
     */
    public record Factor(Group group, int points, String reason) {
        public Factor(int points, String reason) {
            this(null, points, reason);
        }
    }

    /**
     * @param score    0..100, 50 when unknown
     * @param factors  every signal that moved the score, strongest first
     * @param sessions daily bars the judgement rests on
     */
    public record Assessment(String symbol, int score, Level level, List<Factor> factors, int sessions) {
        public Assessment {
            factors = factors == null ? List.of() : List.copyOf(factors);
        }

        public static Assessment unknown(String symbol, String reason) {
            return new Assessment(symbol, 50, Level.UNKNOWN, List.of(new Factor(0, reason)), 0);
        }

        public boolean isHigh() {
            return level == Level.HIGH;
        }

        /** "Low · 28", or "Unknown" without a score. */
        public String label() {
            return level == Level.UNKNOWN ? level.label() : level.label() + " · " + score;
        }

        /** The strongest few reasons, joined, for a one-line explanation. */
        public String summary() {
            return String.join("; ", factors.stream().limit(TOP_REASONS).map(Factor::reason).toList());
        }
    }

    /** Judges a stock on every signal group. */
    public static Assessment assess(String symbol, List<MarketBar> dailyBars) {
        return assess(symbol, dailyBars, ALL_GROUPS);
    }

    /**
     * Judges a stock on the chosen signal groups only. The points from those groups are stretched so
     * their full range spans the same 0..100 as a judgement on every group: a score from a subset is
     * read on the same scale, and the same {@link #HIGH_AT} and {@link #LOW_AT} thresholds apply.
     */
    public static Assessment assess(String symbol, List<MarketBar> dailyBars, Set<Group> groups) {
        Set<Group> chosen = groups == null || groups.isEmpty() ? ALL_GROUPS : groups;
        List<MarketBar> bars = dailyBars == null ? List.of() : dailyBars.stream()
                .filter(bar -> bar != null && bar.close().signum() > 0)
                .sorted(Comparator.comparing(MarketBar::timestamp, Comparator.nullsFirst(String::compareTo)))
                .toList();
        int n = bars.size();
        if (n < MIN_SESSIONS) {
            return Assessment.unknown(symbol, n == 0
                    ? "No price history was available to judge it."
                    : "Only " + n + " sessions of price history, too few to judge it.");
        }
        double[] close = new double[n];
        double[] high = new double[n];
        double[] low = new double[n];
        double[] volume = new double[n];
        for (int i = 0; i < n; i++) {
            MarketBar bar = bars.get(i);
            close[i] = bar.close().doubleValue();
            high[i] = bar.high().signum() > 0 ? bar.high().doubleValue() : close[i];
            low[i] = bar.low().signum() > 0 ? bar.low().doubleValue() : close[i];
            volume[i] = bar.volume().doubleValue();
        }
        double price = close[n - 1];
        List<Factor> factors = new ArrayList<>();

        Boolean longTrendUp = trend(close, price, factors);
        momentum(close, price, factors);
        drawdown(close, price, longTrendUp, factors);
        oscillators(close, longTrendUp, factors);
        volatility(close, factors);
        flow(high, low, close, volume, factors);

        factors.removeIf(factor -> factor.group() != null && !chosen.contains(factor.group()));
        factors.sort(Comparator.comparingInt((Factor factor) -> Math.abs(factor.points())).reversed());
        int chosenMax = chosen.stream().mapToInt(Group::maxPoints).sum();
        int fullMax = ALL_GROUPS.stream().mapToInt(Group::maxPoints).sum();
        double stretch = chosenMax == 0 ? 1.0 : (double) fullMax / chosenMax;
        int raw = factors.stream().mapToInt(Factor::points).sum();
        int score = Math.max(0, Math.min(100, (int) Math.round(50 + raw * stretch)));
        Level level = score >= HIGH_AT ? Level.HIGH : score <= LOW_AT ? Level.LOW : Level.MEDIUM;
        return new Assessment(symbol, score, level, factors, n);
    }

    /** Long-term trend; returns whether price is above its 200-day (or 50-day) average, null if unknown. */
    private static Boolean trend(double[] close, double price, List<Factor> factors) {
        int n = close.length;
        double sma50 = average(close, n - 50, n);
        if (n >= 200) {
            double sma200 = average(close, n - 200, n);
            double gap = price / sma200 - 1;
            factors.add(gap >= 0
                    ? new Factor(Group.LONG_TERM, 12, percent(gap) + " above its 200-day average: the long-term trend is up")
                    : new Factor(Group.LONG_TERM, -12, percent(-gap) + " below its 200-day average: the long-term trend is down"));
            if (n >= 200 + SLOPE_WINDOW) {
                double earlier = average(close, n - 200 - SLOPE_WINDOW, n - SLOPE_WINDOW);
                double slope = sma200 / earlier - 1;
                if (slope > 0.01) {
                    factors.add(new Factor(Group.LONG_TERM, 8, "200-day average still rising (" + percent(slope) + " in a month)"));
                } else if (slope < -0.01) {
                    factors.add(new Factor(Group.LONG_TERM, -8, "200-day average falling (" + percent(-slope) + " in a month)"));
                }
            }
            factors.add(sma50 >= sma200
                    ? new Factor(Group.MEDIUM_TERM, 6, "50-day average above the 200-day, so the uptrend is intact")
                    : new Factor(Group.MEDIUM_TERM, -6, "50-day average below the 200-day, so the trend has turned down"));
            return gap >= 0;
        }
        double gap = price / sma50 - 1;
        factors.add(gap >= 0
                ? new Factor(Group.MEDIUM_TERM, 6, percent(gap) + " above its 50-day average")
                : new Factor(Group.MEDIUM_TERM, -6, percent(-gap) + " below its 50-day average"));
        return gap >= 0;
    }

    private static void momentum(double[] close, double price, List<Factor> factors) {
        int n = close.length;
        if (n > HALF_YEAR) {
            double change = price / close[n - 1 - HALF_YEAR] - 1;
            int points = clamp((int) Math.round(change * 100 / 3), -12, 12);
            if (points != 0) {
                factors.add(new Factor(Group.MEDIUM_TERM, points, (change >= 0 ? "Up " : "Down ") + percent(Math.abs(change)) + " over 6 months"));
            }
        }
        if (n > YEAR - 2) {
            double change = price / close[Math.max(0, n - YEAR)] - 1;
            int points = clamp((int) Math.round(change * 100 / 5), -8, 8);
            if (points != 0) {
                factors.add(new Factor(Group.LONG_TERM, points, (change >= 0 ? "Up " : "Down ") + percent(Math.abs(change)) + " over 1 year"));
            }
        }
    }

    private static void drawdown(double[] close, double price, Boolean longTrendUp, List<Factor> factors) {
        int n = close.length;
        double peak = 0;
        for (int i = Math.max(0, n - YEAR); i < n; i++) {
            peak = Math.max(peak, close[i]);
        }
        double fall = peak <= 0 ? 0 : 1 - price / peak;
        if (fall >= 0.35) {
            factors.add(new Factor(Group.LONG_TERM, -10, percent(fall) + " below its 1-year high: a deep, sustained decline"));
        } else if (fall >= 0.20 && Boolean.FALSE.equals(longTrendUp)) {
            factors.add(new Factor(Group.LONG_TERM, -5, percent(fall) + " below its 1-year high and still under its long-term average"));
        } else if (fall < 0.15 && Boolean.TRUE.equals(longTrendUp)) {
            factors.add(new Factor(Group.LONG_TERM, 5, "Only " + percent(fall) + " off its 1-year high: a pullback inside an uptrend"));
        }
    }

    private static void oscillators(double[] close, Boolean longTrendUp, List<Factor> factors) {
        double rsi = last(ChartIndicators.rsi(close, 14));
        if (!Double.isNaN(rsi)) {
            String value = "RSI " + Math.round(rsi);
            if (rsi < 30 && Boolean.TRUE.equals(longTrendUp)) {
                factors.add(new Factor(Group.TIMING, 6, "Oversold (" + value + ") while the long-term trend is up, a dip that often recovers"));
            } else if (rsi <= 40 && Boolean.FALSE.equals(longTrendUp)) {
                factors.add(new Factor(Group.TIMING, -3, "Weak momentum (" + value + ") with no long-term uptrend underneath"));
            } else if (rsi >= 55) {
                factors.add(new Factor(Group.TIMING, 3, "Positive momentum (" + value + ")"));
            }
        }
        double histogram = last(ChartIndicators.macd(close, 12, 26, 9).histogram());
        if (!Double.isNaN(histogram) && histogram != 0) {
            factors.add(histogram > 0
                    ? new Factor(Group.TIMING, 4, "MACD above its signal line: momentum turning up")
                    : new Factor(Group.TIMING, -4, "MACD below its signal line: momentum still falling"));
        }
    }

    private static void volatility(double[] close, List<Factor> factors) {
        int n = close.length;
        int from = Math.max(1, n - VOLATILITY_WINDOW);
        double sum = 0;
        double sumSquares = 0;
        int count = 0;
        for (int i = from; i < n; i++) {
            double change = Math.log(close[i] / close[i - 1]);
            sum += change;
            sumSquares += change * change;
            count++;
        }
        if (count < 20) {
            return;
        }
        double mean = sum / count;
        double annual = Math.sqrt(Math.max(0, sumSquares / count - mean * mean)) * Math.sqrt(YEAR);
        String text = percent(annual) + " annualised volatility";
        if (annual > 0.60) {
            factors.add(new Factor(Group.RISK, -8, "Very volatile (" + text + "), harder to hold through a recovery"));
        } else if (annual > 0.40) {
            factors.add(new Factor(Group.RISK, -4, "Volatile (" + text + ")"));
        } else if (annual < 0.25) {
            factors.add(new Factor(Group.RISK, 4, "Steady (" + text + ")"));
        }
    }

    private static void flow(double[] high, double[] low, double[] close, double[] volume, List<Factor> factors) {
        int n = close.length;
        if (n <= FLOW_WINDOW) {
            return;
        }
        double totalVolume = 0;
        for (int i = n - FLOW_WINDOW; i < n; i++) {
            totalVolume += volume[i];
        }
        if (totalVolume <= 0) {
            return;
        }
        double[] line = ChartIndicators.accumulationDistribution(high, low, close, volume);
        // Net money flow over the window as a share of the volume traded in it; small values are noise.
        double flow = (line[n - 1] - line[n - 1 - FLOW_WINDOW]) / totalVolume;
        boolean priceDown = close[n - 1] < close[n - 1 - FLOW_WINDOW];
        if (flow > 0.05 && priceDown) {
            factors.add(new Factor(Group.TIMING, 4, "Buyers accumulating over the last 50 sessions despite the lower price"));
        } else if (flow < -0.05 && priceDown) {
            factors.add(new Factor(Group.TIMING, -4, "Selling pressure: shares distributed over the last 50 sessions"));
        } else if (flow > 0.05) {
            factors.add(new Factor(Group.TIMING, 2, "Buyers accumulating over the last 50 sessions"));
        }
    }

    private static double average(double[] values, int from, int to) {
        int start = Math.max(0, from);
        double sum = 0;
        for (int i = start; i < to; i++) {
            sum += values[i];
        }
        return to > start ? sum / (to - start) : Double.NaN;
    }

    private static double last(double[] values) {
        return values.length == 0 ? Double.NaN : values[values.length - 1];
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String percent(double fraction) {
        return String.format(Locale.US, "%.1f%%", fraction * 100);
    }
}
