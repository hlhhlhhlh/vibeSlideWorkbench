package studio.slidebranch;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class Database implements AutoCloseable {
    private final Connection connection;

    Database() throws SQLException {
        connection = studio.slidebranch.shared.MySql.open();
    }

    synchronized boolean available() {
        try {
            return connection.isValid(2);
        } catch (SQLException failure) {
            return false;
        }
    }

    interface Transaction<T> {
        T run() throws Exception;
    }

    synchronized <T> T transaction(Transaction<T> work) throws Exception {
        if (!connection.getAutoCommit()) {
            return work.run();
        }
        connection.setAutoCommit(false);
        try {
            T result = work.run();
            connection.commit();
            return result;
        } catch (Exception failure) {
            connection.rollback();
            throw failure;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    synchronized List<Map<String, Object>> rows(String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            try (var result = statement.executeQuery()) {
                var metadata = result.getMetaData();
                List<Map<String, Object>> rows = new ArrayList<>();
                while (result.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int index = 1; index <= metadata.getColumnCount(); index++) {
                        Object value = metadata.getColumnType(index) == java.sql.Types.TIMESTAMP
                                ? result.getString(index) : result.getObject(index);
                        row.put(metadata.getColumnLabel(index), value);
                    }
                    rows.add(row);
                }
                return rows;
            }
        }
    }

    Map<String, Object> one(String sql, Object... values) throws SQLException {
        var rows = rows(sql, values);
        if (rows.isEmpty()) {
            throw new Problem(404, "记录不存在");
        }
        return rows.getFirst();
    }

    synchronized int execute(String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            return statement.executeUpdate();
        }
    }

    synchronized long insert(String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bind(statement, values);
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
                throw new SQLException("Insert did not return an ID");
            }
        }
    }

    static long number(Map<String, Object> row, String field) {
        return ((Number) row.get(field)).longValue();
    }

    private static void bind(java.sql.PreparedStatement statement, Object[] values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            statement.setObject(index + 1, values[index]);
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        connection.close();
    }
}
