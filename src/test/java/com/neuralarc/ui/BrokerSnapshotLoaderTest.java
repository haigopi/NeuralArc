package com.neuralarc.ui;

import com.neuralarc.api.AlpacaPositionData;
import com.neuralarc.api.HttpAlpacaClient;
import com.neuralarc.model.ApplicationMode;
import com.neuralarc.model.Position;
import com.neuralarc.model.ProfitHoldType;
import com.neuralarc.model.StopLossType;
import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyLifecycleState;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.StrategyStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BrokerSnapshotLoaderTest {
    @Test
    void buildPositionSnapshotUsesRemotePositionWhenOpen() {
        Position snapshot = BrokerSnapshotLoader.buildPositionSnapshot(
                "AAPL",
                new AlpacaPositionData("AAPL", new BigDecimal("10"), new BigDecimal("100.00"), new BigDecimal("105.00"), "{}"),
                new BigDecimal("999.99")
        );

        assertEquals(10, snapshot.getTotalShares());
        assertEquals(new BigDecimal("100.00"), snapshot.getAverageCost());
        assertEquals(new BigDecimal("105.00"), snapshot.getLastPrice());
        assertEquals(new BigDecimal("50.00"), snapshot.unrealizedPnl());
    }

    @Test
    void buildPositionSnapshotFallsBackToLatestPriceWhenNoOpenPosition() {
        Position snapshot = BrokerSnapshotLoader.buildPositionSnapshot(
                "MSFT",
                new AlpacaPositionData("MSFT", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "{}"),
                new BigDecimal("123.45")
        );

        assertEquals(0, snapshot.getTotalShares());
        assertEquals(new BigDecimal("0.00"), snapshot.getAverageCost());
        assertEquals(new BigDecimal("123.45"), snapshot.getLastPrice());
        assertEquals(new BigDecimal("0.00"), snapshot.getRealizedPnl());
    }

    @Test
    void loadPositionSnapshotsUsesProvidedPositionResolver() {
        Strategy strategy = strategy("s1", "AAPL");
        FakeHttpAlpacaClient client = new FakeHttpAlpacaClient();
        AtomicInteger resolverCalls = new AtomicInteger();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(strategy),
                mode -> client,
                ignored -> true,
                (mode, ignoredClient) -> {
                    assertEquals(ApplicationMode.PAPER, mode);
                    resolverCalls.incrementAndGet();
                    return List.of(new AlpacaPositionData("AAPL", new BigDecimal("7"), new BigDecimal("100.00"), new BigDecimal("104.00"), "{}"));
                }
        );

        assertEquals(1, resolverCalls.get());
        assertEquals(0, client.directPositionCalls);
        assertEquals(7, snapshots.get("s1").getTotalShares());
        assertEquals(new BigDecimal("104.00"), snapshots.get("s1").getLastPrice());
    }

    @Test
    void aModeThatIsNotRunningIsNeverCalledForPositions() {
        // Live on screen: the resolver hands back no Paper client, so the Paper account is not read at all.
        Strategy paper = strategy("s1", "AAPL");
        FakeHttpAlpacaClient paperClient = new FakeHttpAlpacaClient();
        AtomicInteger positionReads = new AtomicInteger();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(paper),
                mode -> mode == ApplicationMode.PAPER ? null : paperClient,
                ignored -> true,
                (mode, client) -> {
                    positionReads.incrementAndGet();
                    return List.of();
                }
        );

        assertEquals(Map.of(), snapshots, "no snapshot is produced for a mode that is not running");
        assertEquals(0, positionReads.get());
        assertEquals(0, paperClient.directPositionCalls);
    }

    @Test
    void oneBrokerPositionIsNotShownTwiceWhenTwoStrategiesShareTheSymbol() {
        Strategy holder = strategy("holder", "AVGO", Instant.parse("2026-05-01T10:00:00Z"));
        Strategy duplicate = strategy("duplicate", "AVGO", Instant.parse("2026-05-06T10:00:00Z"));
        FakeHttpAlpacaClient client = new FakeHttpAlpacaClient();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(holder, duplicate),
                mode -> client,
                ignored -> true,
                (mode, ignoredClient) -> List.of(new AlpacaPositionData(
                        "AVGO", new BigDecimal("10"), new BigDecimal("100.00"), new BigDecimal("104.00"), "{}")),
                strategy -> strategy.id().equals("holder") ? 10 : 0
        );

        assertEquals(10, snapshots.get("holder").getTotalShares());
        assertEquals(0, snapshots.get("duplicate").getTotalShares(),
                "the broker holds one AVGO position, so only one row may show it");
        assertEquals(new BigDecimal("104.00"), snapshots.get("duplicate").getLastPrice(),
                "the emptied row still prices its symbol");
    }

    @Test
    void partialSetsOnOneSymbolEachKeepTheirOwnShares() {
        Strategy first = strategy("first", "AVGO", Instant.parse("2026-05-01T10:00:00Z"));
        Strategy second = strategy("second", "AVGO", Instant.parse("2026-05-06T10:00:00Z"));
        FakeHttpAlpacaClient client = new FakeHttpAlpacaClient();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(first, second),
                mode -> client,
                ignored -> true,
                (mode, ignoredClient) -> List.of(new AlpacaPositionData(
                        "AVGO", new BigDecimal("15"), new BigDecimal("100.00"), new BigDecimal("104.00"), "{}")),
                strategy -> strategy.id().equals("first") ? 10 : 5
        );

        assertEquals(10, snapshots.get("first").getTotalShares());
        assertEquals(5, snapshots.get("second").getTotalShares());
    }

    @Test
    void aRowRefreshedAloneDoesNotAdoptTheHoldersPosition() {
        // The reported bug. Only the newly added row is due a refresh this tick; the row that really
        // owns the AVGO position is not in the batch. Judged against the batch alone the new row is
        // the symbol's only claimant and takes the whole position, showing the holder's entry and P&L.
        Strategy holder = strategy("holder", "AVGO", Instant.parse("2026-05-01T10:00:00Z"));
        Strategy justAdded = strategy("just-added", "AVGO", Instant.parse("2026-09-09T10:00:00Z"));
        FakeHttpAlpacaClient client = new FakeHttpAlpacaClient();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(justAdded),
                List.of(holder, justAdded),
                mode -> client,
                ignored -> true,
                (mode, ignoredClient) -> List.of(new AlpacaPositionData(
                        "AVGO", new BigDecimal("10"), new BigDecimal("100.00"), new BigDecimal("104.00"), "{}")),
                strategy -> strategy.id().equals("holder") ? 10 : 0
        );

        Position justAddedSnapshot = snapshots.get("just-added");
        assertEquals(0, justAddedSnapshot.getTotalShares(), "the position belongs to the holder");
        assertEquals(new BigDecimal("0.00"), justAddedSnapshot.getAverageCost(),
                "a row that has bought nothing must not show an entry price");
        assertEquals(new BigDecimal("0.00"), justAddedSnapshot.unrealizedPnl(),
                "and must not show the holder's P&L");
        assertEquals(new BigDecimal("104.00"), justAddedSnapshot.getLastPrice(),
                "it still prices its symbol");
        assertEquals(1, snapshots.size(), "only the refreshed row gets a snapshot");
    }

    @Test
    void anUnclaimedPositionLandsOnAVisibleRowRatherThanACompletedOne() {
        // The NVDA case end to end: four rows, none with local fills, the oldest completed-and-
        // restarting so the grid never draws it. The broker's 10 shares must still be on screen.
        Strategy hiddenOldest = completedRestartingStrategy("hidden", "NVDA", Instant.parse("2026-08-21T02:33:37Z"));
        Strategy visible = strategy("visible", "NVDA", Instant.parse("2026-09-10T13:45:55Z"));
        FakeHttpAlpacaClient client = new FakeHttpAlpacaClient();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(hiddenOldest, visible),
                List.of(hiddenOldest, visible),
                mode -> client,
                ignored -> true,
                (mode, ignoredClient) -> List.of(new AlpacaPositionData(
                        "NVDA", new BigDecimal("10"), new BigDecimal("211.21"), new BigDecimal("214.28"), "{}")),
                strategy -> 0
        );

        assertEquals(10, snapshots.get("visible").getTotalShares(), "the shares are on a row the grid draws");
        assertEquals(new BigDecimal("211.21"), snapshots.get("visible").getAverageCost());
        assertEquals(0, snapshots.get("hidden").getTotalShares(), "and not on the hidden completed row");
    }

    @Test
    void aShortBrokerPositionIsShownRatherThanTreatedAsFlat() {
        // MRVL: short 1 at 201.2005, marked 229.56. This row showed nothing at all before.
        Strategy sole = strategy("sole", "MRVL", Instant.parse("2026-05-01T10:00:00Z"));
        FakeHttpAlpacaClient client = new FakeHttpAlpacaClient();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(sole),
                List.of(sole),
                mode -> client,
                ignored -> true,
                (mode, ignoredClient) -> List.of(new AlpacaPositionData(
                        "MRVL", new BigDecimal("-1"), new BigDecimal("201.2005"), new BigDecimal("229.56"), "{}")),
                strategy -> 0
        );

        Position snapshot = snapshots.get("sole");
        assertEquals(-1, snapshot.getTotalShares());
        assertEquals(new BigDecimal("201.20"), snapshot.getAverageCost());
        assertEquals(new BigDecimal("-229.56"), snapshot.marketValue());
        assertEquals(new BigDecimal("-28.36"), snapshot.unrealizedPnl());
    }

    @Test
    void aGenuinelySoleStrategyStillShowsTheWholePosition() {
        // The counterpart: with no other local row on the symbol, an imported position whose orders
        // were never recorded locally must still appear, or a real holding would vanish from the grid.
        Strategy sole = strategy("sole", "AVGO", Instant.parse("2026-05-01T10:00:00Z"));
        FakeHttpAlpacaClient client = new FakeHttpAlpacaClient();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(sole),
                List.of(sole),
                mode -> client,
                ignored -> true,
                (mode, ignoredClient) -> List.of(new AlpacaPositionData(
                        "AVGO", new BigDecimal("10"), new BigDecimal("100.00"), new BigDecimal("104.00"), "{}")),
                strategy -> 0
        );

        assertEquals(10, snapshots.get("sole").getTotalShares());
        assertEquals(new BigDecimal("100.00"), snapshots.get("sole").getAverageCost());
    }

    @Test
    void anAbsentAllocationPopulationFallsBackToTheRefreshedRows() {
        Strategy holder = strategy("holder", "AVGO", Instant.parse("2026-05-01T10:00:00Z"));
        FakeHttpAlpacaClient client = new FakeHttpAlpacaClient();

        Map<String, Position> snapshots = BrokerSnapshotLoader.loadPositionSnapshots(
                List.of(holder),
                List.of(),
                mode -> client,
                ignored -> true,
                (mode, ignoredClient) -> List.of(new AlpacaPositionData(
                        "AVGO", new BigDecimal("10"), new BigDecimal("100.00"), new BigDecimal("104.00"), "{}")),
                strategy -> 10
        );

        assertEquals(10, snapshots.get("holder").getTotalShares());
    }

    private static Strategy strategy(String id, String symbol) {
        return strategy(id, symbol, Instant.now());
    }

    /** A completed strategy that restarts after exit: a row the current-strategies grid never draws. */
    private static Strategy completedRestartingStrategy(String id, String symbol, Instant createdAt) {
        return new Strategy(
                id,
                symbol + " Strategy",
                symbol,
                StrategyMode.PAPER,
                StrategyStatus.COMPLETED,
                StrategyLifecycleState.COMPLETED,
                new BigDecimal("10"),
                1,
                new BigDecimal("9"),
                1,
                new BigDecimal("8"),
                1,
                true,
                StopLossType.FIXED_PRICE,
                new BigDecimal("7"),
                new BigDecimal("1"),
                false,
                BigDecimal.ZERO,
                true,
                new BigDecimal("11"),
                new BigDecimal("100"),
                false,
                false,
                ProfitHoldType.PERCENT_TRAILING,
                new BigDecimal("1"),
                new BigDecimal("1"),
                BigDecimal.ZERO,
                true,   // restartAfterExitEnabled - what makes the grid hide this row
                10,
                new BigDecimal("1000"),
                2,
                createdAt,
                createdAt
        );
    }

    private static Strategy strategy(String id, String symbol, Instant createdAt) {
        return new Strategy(
                id,
                symbol + " Strategy",
                symbol,
                StrategyMode.PAPER,
                StrategyStatus.ACTIVE,
                StrategyLifecycleState.CREATED,
                new BigDecimal("10"),
                1,
                new BigDecimal("9"),
                1,
                new BigDecimal("8"),
                1,
                true,
                StopLossType.FIXED_PRICE,
                new BigDecimal("7"),
                new BigDecimal("1"),
                false,
                BigDecimal.ZERO,
                true,
                new BigDecimal("11"),
                new BigDecimal("100"),
                false,
                false,
                ProfitHoldType.PERCENT_TRAILING,
                new BigDecimal("1"),
                new BigDecimal("1"),
                BigDecimal.ZERO,
                false,
                10,
                new BigDecimal("1000"),
                2,
                createdAt,
                createdAt
        );
    }

    private static final class FakeHttpAlpacaClient extends HttpAlpacaClient {
        int directPositionCalls;

        FakeHttpAlpacaClient() {
            super("", "", "http://localhost", "http://localhost");
        }

        @Override
        public Map<String, BigDecimal> getLatestPrices(List<String> symbols) {
            return Map.of("AAPL", new BigDecimal("103.00"));
        }

        @Override
        public List<AlpacaPositionData> getPositions() {
            directPositionCalls++;
            return List.of();
        }
    }
}

