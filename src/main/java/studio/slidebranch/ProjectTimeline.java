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
    private final Collaboration collaboration;

    record Cursor(String time, long source, long id) {
        static Cursor parse(String value) {
            if (value.isEmpty()) {
                return null;
            }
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
                throw new Problem(400, "保存人无效。");
            }
            String start = null;
            if (!from.isEmpty()) {
                start = timestamp(from);
            }
            String end = null;
            if (!until.isEmpty()) {
                end = timestamp(until);
            }
            if (start != null && end != null && start.compareTo(end) >= 0) {
                throw new Problem(400, "开始日期必须早于结束日期。");
            }
            Long author = null;
            if (!editor.isEmpty()) {
                author = Long.valueOf(editor);
            }
            return new Filter(author, start, end, Cursor.parse(before));
        }
    }

    record Feed(List<Map<String, Object>> entries, List<Map<String, Object>> editors, String nextBefore) {}

    ProjectTimeline(Database db, Collaboration collaboration) {
        this.db = db;
        this.collaboration = collaboration;
    }

    Feed list(Collaboration.Client user, long deck, Filter filter) throws Exception {
        return db.transaction(() -> {
            collaboration.projectAccess(user, deck).require(Collaboration.Access.VIEWER);
            db.one("SELECT id FROM decks WHERE id=? AND deleted_at IS NULL", deck);
            var rows = timeline(deck, filter);
            var entries = rows.subList(0, Math.min(rows.size(), PAGE_SIZE));
            String next = null;
            if (rows.size() > PAGE_SIZE) {
                next = cursorFor(entries.getLast()).encode();
            }
            return new Feed(entries, editors(deck), next);
        });
    }

    private List<Map<String, Object>> timeline(long deck, Filter filter) throws SQLException {
        var cursor = filter.before();
        String cursorTime = null;
        Long cursorSource = null;
        Long cursorId = null;
        if (cursor != null) {
            cursorTime = cursor.time();
            cursorSource = cursor.source();
            cursorId = cursor.id();
        }
        return db.rows("""
                WITH filters(editor, start_time, end_time, cursor_time, cursor_source, cursor_id) AS (VALUES (?,?,?,?,?,?))
                SELECT v.id, 0 AS source, v.created_by AS actor_id, 'VERSION_SAVED' AS action,
                    NULL AS page_number, NULL AS page_title, v.id AS version_id, v.name AS version_name, v.created_at,
                    COALESCE(u.name,'本机使用者') AS actor,
                    (SELECT COUNT(*) FROM deck_version_slides p WHERE p.version_id=v.id) AS page_count
                FROM deck_versions v LEFT JOIN project_history_authors u ON u.id=v.created_by CROSS JOIN filters f
                WHERE v.deck_id=? AND (f.editor IS NULL OR COALESCE(v.created_by,0)=f.editor)
                    AND (f.start_time IS NULL OR v.created_at>=f.start_time)
                    AND (f.end_time IS NULL OR v.created_at<f.end_time)
                    AND (f.cursor_time IS NULL OR (v.created_at,0,v.id)<(f.cursor_time,f.cursor_source,f.cursor_id))
                ORDER BY v.created_at DESC,v.id DESC LIMIT ?
                """, filter.editor(), filter.from(), filter.until(), cursorTime, cursorSource, cursorId, deck, PAGE_SIZE + 1);
    }

    private List<Map<String, Object>> editors(long deck) throws SQLException {
        return db.rows("""
                SELECT DISTINCT COALESCE(v.created_by,0) AS id, COALESCE(u.name,'本机使用者') AS name
                FROM deck_versions v LEFT JOIN project_history_authors u ON u.id=v.created_by
                WHERE v.deck_id=? ORDER BY name,id
                """, deck);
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
