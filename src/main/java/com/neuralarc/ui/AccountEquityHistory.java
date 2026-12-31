package com.neuralarc.ui;

import com.neuralarc.api.AlpacaClient;
import com.neuralarc.db.SqliteAccountEquityHistoryRepository;
import com.neuralarc.model.EquityPoint;
import com.neuralarc.model.IntradayValueSample;
import com.neuralarc.model.StrategyMode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Alpaca's account equity history per trading mode, behind the ranges longer than a day.
 *
 * <p>{@link #loadSaved} and {@link #refresh} touch the database and the broker and belong on a background
 * thread; {@link #series} reads only memory, so the chart can call it on the EDT. A failed or empty read
 * keeps the history already saved.
 */
final class AccountEquityHistory {
    static final Duration REFRESH_EVERY = Duration.ofMinutes(15);
    static final Duration RETRY_AFTER = Duration.ofMinutes(1);
    private static final String DAILY = "1D";
    private static final String WEEK = "15Min";

    /** What one range shows. {@code partial} means the history starts later than the range does. */
    record Series(List<IntradayValueSample> samples, boolean partial) {
    }

    private record Saved(List<EquityPoint> daily, List<EquityPoint> week) {
    }

    private final SqliteAccountEquityHistoryRepository repository;
    private final Clock clock;
    private final Consumer<String> log;
    private final Map<StrategyMode, Saved> saved = new ConcurrentHashMap<>();
    private final Map<StrategyMode, Instant> nextFetch = new ConcurrentHashMap<>();

    AccountEquityHistory(SqliteAccountEquityHistoryRepository repository, Clock clock, Consumer<String> log) {
        this.repository = repository;
        this.clock = clock;
        this.log = log == null ? ignored -> { } : log;
    }

    synchronized void loadSaved(StrategyMode mode) {
        saved.computeIfAbsent(mode, ignored -> new Saved(repository.find(mode, DAILY), repository.find(mode, WEEK)));
    }

    /** Reads the mode's history from Alpaca when the saved copy is due, and saves it. */
    synchronized void refresh(StrategyMode mode, AlpacaClient client) {
        Instant now = Instant.now(clock);
        if (client == null || now.isBefore(nextFetch.getOrDefault(mode, Instant.MIN))) {
            return;
        }
        try {
            loadSaved(mode);
            List<EquityPoint> daily = client.getPortfolioHistory("all", "1D").stream()
                    .map(AccountEquityHistory::atSessionClose)
                    .toList();
            List<EquityPoint> week = client.getPortfolioHistory("1W", "15Min");
            Saved before = saved.get(mode);
            if (!daily.isEmpty()) {
                repository.replace(mode, DAILY, daily);
            }
            if (!week.isEmpty()) {
                repository.replace(mode, WEEK, week);
            }
            saved.put(mode, new Saved(daily.isEmpty() ? before.daily() : daily, week.isEmpty() ? before.week() : week));
            nextFetch.put(mode, now.plus(daily.isEmpty() || week.isEmpty() ? RETRY_AFTER : REFRESH_EVERY));
        } catch (RuntimeException ex) {
            nextFetch.put(mode, now.plus(RETRY_AFTER));
            log.accept("[Equity Chart] Could not refresh the account equity history: " + ex.getMessage());
        }
    }

    /**
     * The line for a range longer than a day, ending on the latest of {@code today}'s live readings. Every
     * sample's baseline is the range's starting equity: the last close on or before the day the range
     * starts, or the first point there is. Empty until the history has been read once.
     */
    Series series(StrategyMode mode, AccountEquityRange range, List<IntradayValueSample> today) {
        Saved history = saved.get(mode);
        if (history == null || history.daily().isEmpty() || range == AccountEquityRange.D1) {
            return new Series(List.of(), false);
        }
        LocalDate start = range.startDay(day(Instant.now(clock)));
        EquityPoint opening = null;
        if (start != null) {
            for (EquityPoint point : history.daily()) {
                if (!day(point.time()).isAfter(start)) {
                    opening = point;
                }
            }
        }
        boolean intraday = range == AccountEquityRange.W1 && !history.week().isEmpty();
        List<EquityPoint> points = new ArrayList<>();
        if (opening != null) {
            points.add(opening);
        }
        for (EquityPoint point : intraday ? history.week() : history.daily()) {
            if (start == null || day(point.time()).isAfter(start)) {
                points.add(point);
            }
        }
        if (!today.isEmpty()) {
            IntradayValueSample live = today.get(today.size() - 1);
            // A daily series holds one point per day, so the live reading stands in for today's.
            points.removeIf(point -> intraday
                    ? !point.time().isBefore(live.minute())
                    : !day(point.time()).isBefore(day(live.minute())));
            points.add(new EquityPoint(live.minute(), live.value()));
        }
        if (points.isEmpty()) {
            return new Series(List.of(), false);
        }
        var baseline = points.get(0).equity();
        return new Series(points.stream()
                .map(point -> new IntradayValueSample(point.time(), point.equity(), baseline))
                .toList(), start != null && opening == null);
    }

    /**
     * Stamps a daily point at its session's close. Alpaca labels a day by the start of its window, which
     * can fall on the evening before in New York; six hours on, any such label lands on the right date.
     */
    private static EquityPoint atSessionClose(EquityPoint point) {
        LocalDate day = day(point.time().plus(Duration.ofHours(6)));
        return new EquityPoint(day.atTime(LocalTime.of(16, 0)).atZone(AccountEquityRecorder.SESSION_ZONE).toInstant(),
                point.equity());
    }

    private static LocalDate day(Instant instant) {
        return instant.atZone(AccountEquityRecorder.SESSION_ZONE).toLocalDate();
    }
}
