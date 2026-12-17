package studio.slidebranch.cloud;

import com.google.gson.JsonObject;
import java.sql.*;
import java.util.*;
import studio.slidebranch.Problem;
import studio.slidebranch.shared.MySql;

final class Admin {
    private static final int SIZE = 12;

    static Map<String,Object> handle(long reviewer, JsonObject input) throws SQLException {
        String tab = CloudMain.field(input, "tab", 10);
        String source = switch (tab) {
            case "user" -> "SELECT id,email AS label,created_at AS moment FROM cloud_users WHERE state='pending'";
            case "image" -> """
                    SELECT i.id,concat(i.name,' · ',u.email) AS label,i.created_at AS moment
                    FROM images i JOIN cloud_users u ON u.id=i.user_id WHERE i.state='pending'
                    """;
            case "log" -> """
                    SELECT l.id,concat(u.email,' · ',l.event_type,' #',l.target_id) AS label,l.happened_at AS moment
                    FROM audit_log l JOIN cloud_users u ON u.id=l.actor_id
                    """;
            default -> throw new Problem(400,"未知列表");
        };
        String search = input.has("search") ? CloudMain.field(input,"search",100) : "";
        int page;
        try {
            page = Integer.parseInt(CloudMain.field(input,"page",8));
            if (page < 1) throw new NumberFormatException();
        } catch (NumberFormatException error) {
            throw new Problem(400,"页码无效");
        }
        try (var db = MySql.open()) {
            if (input.has("decision")) {
                try (var call = db.prepareStatement("CALL review_submission(?,?,?,?)")) {
                    call.setLong(1, reviewer);
                    call.setString(2, tab);
                    call.setLong(3, Long.parseLong(CloudMain.field(input,"id",19)));
                    call.setString(4, CloudMain.field(input,"decision",8));
                    call.execute();
                } catch (NumberFormatException error) {
                    throw new Problem(400,"编号无效");
                } catch (SQLException error) {
                    if ("45000".equals(error.getSQLState())) throw new Problem(409,"审核对象或操作无效，请刷新。");
                    throw error;
                }
            }
            String filter = " FROM (" + source + ") entries WHERE instr(lower(label),lower(?))>0";
            long count;
            try (var query = db.prepareStatement("SELECT COUNT(*)" + filter)) {
                query.setString(1,search);
                try (var row = query.executeQuery()) {
                    row.next();
                    count = row.getLong(1);
                }
            }
            long pages = Math.max(1,(count+SIZE-1)/SIZE);
            var items = new ArrayList<Map<String,Object>>();
            try (var query = db.prepareStatement("SELECT *" + filter + " ORDER BY id DESC LIMIT ? OFFSET ?")) {
                query.setString(1,search);
                query.setInt(2,SIZE);
                query.setLong(3,(Math.min(page,pages)-1)*SIZE);
                try (var row = query.executeQuery()) {
                    while (row.next()) items.add(Map.of("id",row.getLong(1),"label",row.getString(2),"time",row.getString(3)));
                }
            }
            try (var query = db.createStatement(); var row = query.executeQuery("""
                    SELECT (SELECT COUNT(*) FROM cloud_users WHERE state='pending'),
                           (SELECT COUNT(*) FROM images WHERE state='pending'),
                           approval_rate(COUNT(IF(event_type IN ('user_approved','image_approved'),1,NULL)),
                           COUNT(IF(event_type IN ('user_approved','image_approved','user_rejected','image_rejected'),1,NULL)))
                    FROM audit_log
                    """)) {
                row.next();
                return Map.of("items",items,"pages",pages,"count",count,"users",row.getLong(1),
                        "images",row.getLong(2),"rate",row.getBigDecimal(3));
            }
        }
    }
}
