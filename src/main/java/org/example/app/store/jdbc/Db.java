package org.example.app.store.jdbc;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The little JDBC helper all database stores use: one statement per call on a pooled connection, no framework.
 * An {@link SQLException} becomes a {@link StorageException}, so a database problem is a clear 500 and never a silent loss.
 */
public final class Db {
    @FunctionalInterface public interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface public interface Mapper<T> { T map(ResultSet rs) throws SQLException; }

    /** A database problem. */
    public static final class StorageException extends RuntimeException {
        public StorageException(String message, Throwable cause) { super(message, cause); }
    }

    private final DataSource dataSource;

    public Db(DataSource dataSource) { this.dataSource = dataSource; }

    public static final Binder NONE = ps -> { };

    public <T> List<T> query(String sql, Binder binder, Mapper<T> mapper) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                List<T> out = new ArrayList<>();
                while (rs.next()) out.add(mapper.map(rs));
                return out;
            }
        } catch (SQLException e) {
            throw new StorageException("Database query failed: " + e.getMessage(), e);
        }
    }

    public <T> Optional<T> queryOne(String sql, Binder binder, Mapper<T> mapper) {
        List<T> rows = query(sql, binder, mapper);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** @return the number of rows changed */
    public int update(String sql, Binder binder) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new StorageException("Database update failed: " + e.getMessage(), e);
        }
    }

    // ---- value conversion ----

    public static OffsetDateTime ts(Instant i) { return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC); }

    public static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    public static void setTs(PreparedStatement ps, int index, Instant i) throws SQLException {
        ps.setObject(index, ts(i), java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
    }

    public static void setInt(PreparedStatement ps, int index, Integer v) throws SQLException {
        if (v == null) ps.setNull(index, java.sql.Types.INTEGER); else ps.setInt(index, v);
    }

    public static void setBool(PreparedStatement ps, int index, Boolean v) throws SQLException {
        if (v == null) ps.setNull(index, java.sql.Types.BOOLEAN); else ps.setBoolean(index, v);
    }

    public static Integer getInt(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v;
    }

    public static Boolean getBool(ResultSet rs, String column) throws SQLException {
        boolean v = rs.getBoolean(column);
        return rs.wasNull() ? null : v;
    }
}
