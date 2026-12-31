package com.neuralarc.ui;

import com.neuralarc.api.AlpacaClient;
import com.neuralarc.db.AppDatabase;
import com.neuralarc.db.SqliteAccountEquityHistoryRepository;
import com.neuralarc.model.EquityPoint;
import com.neuralarc.model.IntradayValueSample;
import com.neuralarc.model.StrategyMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountEquityHistoryTest {
    private static final Instant NOW = Instant.parse("2026-09-18T18:00:00Z");

    @TempDir
    Path tempDir;

    private final List<String> calls = new ArrayList<>();
    private List<EquityPoint> daily = List.of(
            // Alpaca's midnight-UTC labels, which are the evening before in New York.
            point("2026-07-01T00:00:00Z", "800"),
            point("2026-08-18T00:00:00Z", "900"),
            point("2026-09-11T00:00:00Z", "950"),
            point("2026-09-17T00:00:00Z", "980"),
            point("2026-09-18T00:00:00Z", "990"));
    private List<EquityPoint> week = List.of(
            point("2026-09-11T15:00:00Z", "940"),
            point("2026-09-17T15:00:00Z", "970"),
            point("2026-09-18T17:00:00Z", "995"),
            point("2026-09-18T18:00:00Z", "999"));
    private final List<IntradayValueSample> today = List.of(new IntradayValueSample(
            Instant.parse("2026-09-18T18:00:00Z"), new BigDecimal("1000"), new BigDecimal("980")));

    @Test
    void aMonthIsMeasuredFromTheCloseOnItsStartDayAndEndsOnTheLiveReading() {
        AccountEquityHistory history = history();
        history.refresh(StrategyMode.LIVE, client());

        AccountEquityHistory.Series series = history.series(StrategyMode.LIVE, AccountEquityRange.M1, today);

        assertEquals(List.of("900", "950", "980", "1000"), values(series));
        assertEquals(new BigDecimal("900"), series.samples().get(3).baseline());
        assertEquals(Instant.parse("2026-08-18T20:00:00Z"), series.samples().get(0).minute());
        assertEquals(false, series.partial());
    }

    @Test
    void aWeekUsesTheIntradayPointsAfterItsOpeningClose() {
        AccountEquityHistory history = history();
        history.refresh(StrategyMode.LIVE, client());

        assertEquals(List.of("950", "970", "995", "1000"),
                values(history.series(StrategyMode.LIVE, AccountEquityRange.W1, today)));
    }

    @Test
    void aRangeOlderThanTheAccountStartsAtItsFirstPointAndSaysSo() {
        AccountEquityHistory history = history();
        history.refresh(StrategyMode.LIVE, client());

        AccountEquityHistory.Series year = history.series(StrategyMode.LIVE, AccountEquityRange.M12, today);
        AccountEquityHistory.Series all = history.series(StrategyMode.LIVE, AccountEquityRange.ALL, today);

        assertTrue(year.partial());
        assertEquals(false, all.partial());
        assertEquals("800", values(all).get(0));
        assertEquals(5, all.samples().size(), "the live reading replaces today's daily point");
    }

    @Test
    void savedHistoryIsKeptAcrossRestartsFailedReadsAndTheOtherMode() {
        history().refresh(StrategyMode.LIVE, client());
        daily = List.of();
        week = List.of();

        AccountEquityHistory restarted = history();
        restarted.refresh(StrategyMode.LIVE, client());

        assertEquals(5, restarted.series(StrategyMode.LIVE, AccountEquityRange.ALL, List.of()).samples().size());
        restarted.loadSaved(StrategyMode.PAPER);
        assertTrue(restarted.series(StrategyMode.PAPER, AccountEquityRange.ALL, today).samples().isEmpty());
    }

    @Test
    void theBrokerIsAskedOnlyWhenTheSavedCopyIsDue() {
        AccountEquityHistory history = history();
        history.refresh(StrategyMode.LIVE, client());
        history.refresh(StrategyMode.LIVE, client());

        assertEquals(List.of("all 1D", "1W 15Min"), calls);
    }

    @Test
    void thePanelSwitchesBetweenTodayAndARange() throws Exception {
        AccountEquityHistory history = history();
        history.refresh(StrategyMode.LIVE, client());
        SwingUtilities.invokeAndWait(() -> {
            AccountEquityPanel panel = new AccountEquityPanel(history, mode -> today, Runnable::run, ZoneOffset.UTC);
            panel.show(StrategyMode.LIVE);
            assertEquals("$1,000.00  +$20.00 (+2.04%) today", panel.chart().headline());

            panel.rangeButtons().get(AccountEquityRange.M1.ordinal()).doClick();
            assertEquals("$1,000.00  +$100.00 (+11.11%) past month", panel.chart().headline());

            panel.rangeButtons().get(AccountEquityRange.M12.ordinal()).doClick();
            assertEquals("$1,000.00  +$200.00 (+25.00%) since Jul 1, 2026", panel.chart().headline());

            panel.show(StrategyMode.PAPER);
            assertEquals("No account history from Alpaca yet.", panel.chart().headline());
        });
    }

    private AccountEquityHistory history() {
        return new AccountEquityHistory(
                new SqliteAccountEquityHistoryRepository(AppDatabase.open(tempDir.resolve("neuralarc.db"))),
                Clock.fixed(NOW, ZoneOffset.UTC), null);
    }

    private AlpacaClient client() {
        return (AlpacaClient) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{AlpacaClient.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("getPortfolioHistory")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    calls.add(args[0] + " " + args[1]);
                    return args[1].equals("1D") ? daily : week;
                });
    }

    private static List<String> values(AccountEquityHistory.Series series) {
        return series.samples().stream().map(sample -> sample.value().toPlainString()).toList();
    }

    private static EquityPoint point(String time, String equity) {
        return new EquityPoint(Instant.parse(time), new BigDecimal(equity));
    }
}
