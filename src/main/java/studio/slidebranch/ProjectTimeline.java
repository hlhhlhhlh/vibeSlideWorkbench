package studio.slidebranch;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class ProjectTimeline {
    private static final int PAGE_SIZE = 30;
    private final Database db;
    private final Accounts accounts;

    record Cursor(String time, long source, long id) {
        static Cursor parse(String value) {
            if (value.isEmpty()) return null;
            String[] parts = value.split("\\|", -1);
            if (parts.length != 3 || !parts[1].matches("[01]") || !parts[2].matches("[1-9][0-9]*")) {
                throw new Problem(400, "时间线的位置无效。");
            }
            return new Cursor(timestamp(parts[0]), Long.parseLong(parts[1]), Long.parseLong(parts[2]));
        }

        String encode() {
            return time + "|" + source + "|" + id;
        }
    }

    record Filter(Long editor, String from, String until, Cursor before) {
        static Filter parse(String editor, String from, String until, String before) {
            if (!editor.isEmpty() && !editor.matches("0|[1-9][0-9]*")) {
                throw new Problem(400, "编辑者无效。");
            }
            String start = from.isEmpty() ? null : timestamp(from);
            String end = until.isEmpty() ? null : timestamp(until);
            if (start != null && end != null && start.compareTo(end) >= 0) {
                throw new Problem(400, "开始日期必须早于结束日期。");
            }
            return new Filter(editor.isEmpty() ? null : Long.valueOf(editor), start, end, Cursor.parse(before));
        }
    }

    record Feed(List<Map<String, Object>> entries, List<Map<String, Object>> editors, String nextBefore) {}

    ProjectTimeline(Database db, Accounts accounts) {
        this.db = db;
        this.accounts = accounts;
    }

    Feed list(Accounts.User user, long deck, Filter filter) throws Exception {
        return db.transaction(() -> {
            accounts.projectAccess(user, deck).require(Accounts.Access.VIEWER);
            db.one("SELECT id FROM decks WHERE id=? AND deleted_at IS NULL", deck);
            var rows = timeline(deck, filter);
            var entries = rows.subList(0, Math.min(rows.size(), PAGE_SIZE));
            String next = rows.size() > PAGE_SIZE ? cursorFor(entries.getLast()).encode() : null;
            return new Feed(entries, editors(deck), next);
        });
    }

    private List<Map<String, Object>> timeline(long deck, Filter filter) throws SQLException {
        var cursor = filter.before();
        return db.rows("""
                WITH filters(editor, start_time, end_time, cursor_time, cursor_source, cursor_id) AS (VALUES (?,?,?,?,?,?)),
                events AS (
                    SELECT a.id, 1 AS source, a.actor_id, a.action, a.page_number, a.page_title, a.version_id,
                        a.version_name, a.created_at FROM project_activity a WHERE a.deck_id=?
                    UNION ALL
                    SELECT v.id, 0, v.created_by, 'VERSION_SAVED', NULL, NULL, v.id, v.name, v.created_at
                    FROM deck_versions v WHERE v.deck_id=? AND NOT EXISTS (
                        SELECT 1 FROM project_activity a WHERE a.version_id=v.id AND a.action='VERSION_SAVED')
                )
                SELECT e.*, COALESCE(u.username,'本机使用者') AS actor,
                    CASE WHEN e.action='VERSION_SAVED' AND e.version_id IS NOT NULL THEN (
                        SELECT COUNT(*) FROM deck_version_slides p WHERE p.version_id=e.version_id) END AS page_count
                FROM events e LEFT JOIN users u ON u.id=e.actor_id CROSS JOIN filters f
                WHERE (f.editor IS NULL OR COALESCE(e.actor_id,0)=f.editor)
                    AND (f.start_time IS NULL OR e.created_at>=f.start_time)
                    AND (f.end_time IS NULL OR e.created_at<f.end_time)
                    AND (f.cursor_time IS NULL OR (e.created_at,e.source,e.id)<(f.cursor_time,f.cursor_source,f.cursor_id))
                ORDER BY e.created_at DESC,e.source DESC,e.id DESC LIMIT ?
                """, filter.editor(), filter.from(), filter.until(), cursor == null ? null : cursor.time(),
                cursor == null ? null : cursor.source(), cursor == null ? null : cursor.id(), deck, deck, PAGE_SIZE + 1);
    }

    private List<Map<String, Object>> editors(long deck) throws SQLException {
        return db.rows("""
                WITH editors(id) AS (
                    SELECT actor_id FROM project_activity WHERE deck_id=?
                    UNION SELECT created_by FROM deck_versions WHERE deck_id=?
                )
                SELECT COALESCE(e.id,0) AS id, COALESCE(u.username,'本机使用者') AS name
                FROM editors e LEFT JOIN users u ON u.id=e.id ORDER BY name,id
                """, deck, deck);
    }

    private static Cursor cursorFor(Map<String, Object> entry) {
        return new Cursor((String) entry.get("created_at"), number(entry, "source"), number(entry, "id"));
    }

    private static String timestamp(String value) {
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}")) {
            throw new Problem(400, "时间无效。");
        }
        try {
            LocalDateTime.parse(value.replace(' ', 'T'));
            return value;
        } catch (DateTimeParseException invalid) {
            throw new Problem(400, "时间无效。");
        }
    }
}
