package studio.slidebranch.shared;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public final class MySql {
    private MySql() {}

    public static Connection open() throws SQLException {
        String url = Environment.get("SLIDEBRANCH_MYSQL_URL", "jdbc:mysql://127.0.0.1:3306/slidebranch");
        if (!url.startsWith("jdbc:mysql://")) throw new SQLException("Expected a MySQL JDBC URL");
        var connection = DriverManager.getConnection(url, Environment.get("SLIDEBRANCH_MYSQL_USER", "slidebranch"),
                System.getenv("SLIDEBRANCH_MYSQL_PASSWORD"));
        try (var statement = connection.createStatement()) {
            statement.execute("SET SESSION time_zone='+00:00', group_concat_max_len=1048576");
            return connection;
        } catch (SQLException error) {
            connection.close();
            throw error;
        }
    }
}
