package com.neuralarc.db;

import com.neuralarc.model.EquityPoint;
import com.neuralarc.model.StrategyMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SqliteAccountEquityHistoryRepositoryTest {
    @TempDir
    Path tempDir;

    @Test
    void aSaveReplacesOnlyItsOwnModeAndResolutionAndSurvivesARestart() {
        Path file = tempDir.resolve("neuralarc.db");
        SqliteAccountEquityHistoryRepository repository = new SqliteAccountEquityHistoryRepository(AppDatabase.open(file));
        repository.replace(StrategyMode.LIVE, "1D", List.of(point(100, "1"), point(200, "2")));
        repository.replace(StrategyMode.PAPER, "1D", List.of(point(100, "9")));
        repository.replace(StrategyMode.LIVE, "15Min", List.of(point(150, "5")));

        repository.replace(StrategyMode.LIVE, "1D", List.of(point(300, "3")));

        SqliteAccountEquityHistoryRepository reopened = new SqliteAccountEquityHistoryRepository(AppDatabase.open(file));
        assertEquals(List.of(point(300, "3")), reopened.find(StrategyMode.LIVE, "1D"));
        assertEquals(List.of(point(100, "9")), reopened.find(StrategyMode.PAPER, "1D"));
        assertEquals(List.of(point(150, "5")), reopened.find(StrategyMode.LIVE, "15Min"));
    }

    private static EquityPoint point(long epoch, String equity) {
        return new EquityPoint(Instant.ofEpochSecond(epoch), new BigDecimal(equity));
    }
}
