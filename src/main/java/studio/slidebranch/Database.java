package studio.slidebranch;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class Database implements AutoCloseable {
    private static final int SCHEMA_VERSION = 14;
    private final Connection connection;

    Database(Path file) throws SQLException, IOException {
        connection = DriverManager.getConnection("jdbc:sqlite:" + file);
        try (var statement = connection.createStatement();
             var schema = Objects.requireNonNull(Database.class.getResourceAsStream("/schema.sql"))) {
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("PRAGMA busy_timeout = 5000");
            int version;
            try (var result = statement.executeQuery("PRAGMA user_version")) {
                version = result.getInt(1);
            }
            if (version > SCHEMA_VERSION) {
                throw new SQLException("Unsupported database version: " + version);
            }
            if (version < SCHEMA_VERSION) {
                upgradeSchema(statement, schema, version);
            }
        }
    }

    private void upgradeSchema(Statement statement, InputStream schema, int version) throws SQLException, IOException {
        // Rebuild mutually referencing tables in one transaction, then validate before committing.
        statement.execute("PRAGMA foreign_keys = OFF");
        connection.setAutoCommit(false);
        try {
            applyMigrations(statement, schema, version);
            try (var violations = statement.executeQuery("PRAGMA foreign_key_check")) {
                if (violations.next()) {
                    throw new SQLException("Migration produced invalid foreign keys in " + violations.getString(1));
                }
            }
            statement.execute("PRAGMA user_version=" + SCHEMA_VERSION);
            connection.commit();
        } catch (SQLException | IOException failure) {
            connection.rollback();
            throw failure;
        } finally {
            connection.setAutoCommit(true);
            statement.execute("PRAGMA foreign_keys = ON");
        }
    }

    private static void applyMigrations(Statement statement, InputStream schema, int version)
            throws SQLException, IOException {
        if (version == 0) {
            runScript(statement, schema);
            migrate(statement, "/boards.sql");
        }
        if (version < 2) {
            migrate(statement, "/page_versions.sql");
        }
        if (version < 3) {
            migrate(statement, "/deck_delete.sql");
        }
        if (version < 4) {
            migrate(statement, "/library_jobs.sql");
        }
        if (version < 5) {
            migrate(statement, "/project_actions.sql");
        }
        if (version < 8) {
            migrate(statement, "/trash.sql");
            // Existing trash receives a full recovery window when retention is first enabled.
            String deadline = "datetime('now', '" + Trash.RETENTION_MODIFIER + "')";
            statement.execute("UPDATE decks SET purge_after=" + deadline + " WHERE deleted_at IS NOT NULL");
            statement.execute("UPDATE slides SET purge_after=" + deadline + " WHERE deleted_at IS NOT NULL");
        }
        if (version < 12) {
            migrateToCloudAccounts(statement);
        }
        if (version < 13) {
            migrate(statement, "/normalize_projects.sql");
            migrate(statement, "/normalize_page_inputs.sql");
            migrate(statement, "/normalize_library_tags.sql");
        }
        if (version < 14) {
            migrate(statement, "/task_queues.sql");
        }
    }

    private static void migrateToCloudAccounts(Statement statement) throws SQLException, IOException {
        // The cloud and project history branches both shipped databases marked version 9.
        boolean versionsExist = tableExists(statement, "deck_versions");
        boolean activityExists = tableExists(statement, "project_activity");
        migrate(statement, "/project_history_authors.sql");
        if (tableExists(statement, "users")) {
            if (versionsExist) {
                migrate(statement, "/migrate_version_authors.sql");
            }
            if (activityExists) {
                migrate(statement, "/migrate_activity_authors.sql");
            }
            migrate(statement, "/remove_local_accounts.sql");
        }
        if (!tableExists(statement, "cloud_accounts")) {
            migrate(statement, "/collaboration.sql");
            migrate(statement, "/invitations.sql");
        }
        if (!versionsExist) {
            migrate(statement, "/project_history.sql");
        }
        if (!activityExists) {
            migrate(statement, "/project_activity.sql");
        }
    }

    private static boolean tableExists(Statement statement, String table) throws SQLException {
        try (var query = statement.getConnection().prepareStatement("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            query.setString(1, table);
            try (var result = query.executeQuery()) {
                return result.next();
            }
        }
    }

    private static void migrate(Statement statement, String resource) throws SQLException, IOException {
        try (var script = Objects.requireNonNull(Database.class.getResourceAsStream(resource))) {
            runScript(statement, script);
        }
    }

    private static void runScript(Statement statement, InputStream script) throws SQLException, IOException {
        String text = new String(script.readAllBytes(), StandardCharsets.UTF_8);
        for (String sql : text.split("\\R--\\R")) {
            statement.execute(sql);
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
                        row.put(metadata.getColumnLabel(index), result.getObject(index));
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
