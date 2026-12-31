package com.neuralarc.db;

import com.neuralarc.model.EquityPoint;
import com.neuralarc.model.StrategyMode;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The broker's account equity history, one series per mode and resolution. Each save replaces the whole
 * series with what the broker returned, so a series never outgrows the window it was asked for and rows
 * from a previously connected account do not linger. Callers keep their own in-memory copy.
 */
public final class SqliteAccountEquityHistoryRepository {
    private final AppDatabase db;

    public SqliteAccountEquityHistoryRepository(AppDatabase db) {
        this.db = db;
    }

    public synchronized void replace(StrategyMode mode, String resolution, List<EquityPoint> points) {
        Connection connection = db.get();
        try {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM account_equity_history WHERE mode = ? AND resolution = ?");
                 PreparedStatement insert = connection.prepareStatement("""
                         INSERT OR REPLACE INTO account_equity_history (mode, resolution, point_epoch, equity)
                         VALUES (?, ?, ?, ?)""")) {
                delete.setString(1, mode.name());
                delete.setString(2, resolution);
                delete.executeUpdate();
                for (EquityPoint point : points) {
                    insert.setString(1, mode.name());
                    insert.setString(2, resolution);
                    insert.setLong(3, point.time().getEpochSecond());
                    insert.setString(4, point.equity().toPlainString());
                    insert.addBatch();
                }
                insert.executeBatch();
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to save account equity history", ex);
        }
    }

    /** The series, oldest first. */
    public synchronized List<EquityPoint> find(StrategyMode mode, String resolution) {
        List<EquityPoint> points = new ArrayList<>();
        try (PreparedStatement ps = db.get().prepareStatement("""
                SELECT point_epoch, equity FROM account_equity_history
                WHERE mode = ? AND resolution = ? ORDER BY point_epoch""")) {
            ps.setString(1, mode.name());
            ps.setString(2, resolution);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    points.add(new EquityPoint(Instant.ofEpochSecond(rs.getLong(1)), new BigDecimal(rs.getString(2))));
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to load account equity history", ex);
        }
        return points;
    }
}
