package studio.slidebranch;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import static studio.slidebranch.Database.number;

final class ProjectHistory {
    private static final String LIVE_PAGES = """
            SELECT s.id AS source_slide_id, ROW_NUMBER() OVER (ORDER BY s.position) AS position,
                s.title,s.page_type,s.required_text,s.content,s.local_style,n.asset_id,s.selected_node_id AS node_id,
                s.edit_revision,s.layout_json,s.use_master
            FROM slides s LEFT JOIN image_nodes n ON n.id=s.selected_node_id
            WHERE s.deck_id=? AND s.deleted_at IS NULL ORDER BY s.position
            """;
    private static final String VERSION_DETAILS = """
            SELECT v.*, COALESCE(u.username,'本机使用者') AS author
            FROM deck_versions v LEFT JOIN users u ON u.id=v.created_by
            """;
    private static final List<String> PAGE_FIELDS =
            List.of("position", "title", "page_type", "required_text", "content", "local_style", "asset_id", "layout_json", "use_master");
    private static final List<String> REQUIREMENT_FIELDS = List.of("page_type", "required_text", "content", "local_style");

    private final Studio studio;
    private final Database db;
    private final Accounts accounts;
    private final TrashCleanup cleanup;
    private final ProjectActivity activity;

    private record Project(String title, String style, String master, Accounts.Access access) {}
    private record Target(Long versionId, String name, String title, String style, String masterLayout,
            List<Map<String, Object>> pages) {}
    private record PageChange(long slideId, String kind, String title, Integer before, Integer after, List<String> fields) {}
    private record Comparison(String target, boolean titleChanged, boolean styleChanged, boolean masterChanged,
            List<PageChange> changes) {}

    ProjectHistory(Studio studio, Accounts accounts, TrashCleanup cleanup, ProjectActivity activity) {
        this.studio = studio;
        db = studio.db;
        this.accounts = accounts;
        this.cleanup = cleanup;
        this.activity = activity;
    }

    List<Map<String, Object>> list(Accounts.User user, long deck) throws Exception {
        return db.transaction(() -> {
            requireProject(user, deck, Accounts.Access.VIEWER);
            return db.rows("""
                    SELECT v.id,v.name,v.created_at,COALESCE(u.username,'本机使用者') AS author,
                        (SELECT COUNT(*) FROM deck_version_slides s WHERE s.version_id=v.id) AS page_count
                    FROM deck_versions v LEFT JOIN users u ON u.id=v.created_by
                    WHERE v.deck_id=? ORDER BY v.id DESC
                    """, deck);
        });
    }

    long save(Accounts.User user, long deck, String name) throws Exception {
        return db.transaction(() -> {
            var project = requireProject(user, deck, Accounts.Access.EDITOR);
            long version = db.insert("""
                    INSERT INTO deck_versions(deck_id,name,deck_title,deck_style,created_by,master_layout_json)
                    VALUES(?,?,?,?,?,?)
                    """, deck, name, project.title(), project.style(), Accounts.id(user), project.master());
            db.execute("""
                    INSERT INTO deck_version_slides(version_id,source_slide_id,position,title,page_type,
                        required_text,content,local_style,asset_id,layout_json,use_master)
                    SELECT ?,p.source_slide_id,p.position,p.title,p.page_type,p.required_text,p.content,p.local_style,
                        p.asset_id,p.layout_json,p.use_master FROM (
                    """ + LIVE_PAGES + ") p", version, deck);
            activity.recordVersionSaved(user, deck, version, name);
            return version;
        });
    }

    Map<String, Object> detail(Accounts.User user, long deck, long id, Long compareWith) throws Exception {
        return db.transaction(() -> {
            var project = requireProject(user, deck, Accounts.Access.VIEWER);
            var saved = version(deck, id);
            var pages = snapshotPages(id);
            var target = compareWith == null
                    ? new Target(null, "当前稿", project.title(), project.style(), project.master(), db.rows(LIVE_PAGES, deck))
                    : comparisonTarget(deck, compareWith);
            return Map.of("version", saved, "pages", pages, "target", target,
                    "access", project.access().nameForApi(), "comparison", compare(saved, pages, target));
        });
    }

    private Target comparisonTarget(long deck, long id) throws SQLException {
        var other = version(deck, id);
        return new Target(id, (String) other.get("name"), (String) other.get("deck_title"),
                (String) other.get("deck_style"), (String) other.get("master_layout_json"), snapshotPages(id));
    }

    Map<String, Object> image(Accounts.User user, long deck, long version, long page) throws Exception {
        return db.transaction(() -> {
            requireProject(user, deck, Accounts.Access.VIEWER);
            return db.one("""
                    SELECT a.storage_key,a.mime_type FROM deck_version_slides p
                    JOIN deck_versions v ON v.id=p.version_id JOIN assets a ON a.id=p.asset_id
                    WHERE v.deck_id=? AND v.id=? AND p.source_slide_id=? AND a.purged_at IS NULL
                    """, deck, version, page);
        });
    }

    long copy(Accounts.User user, long deck, long id, String title) throws Exception {
        return db.transaction(() -> {
            requireProject(user, deck, Accounts.Access.EDITOR);
            var saved = version(deck, id);
            long copy = studio.createDeck(title, (String) saved.get("deck_style"), Accounts.id(user));
            db.execute("UPDATE decks SET master_layout_json=? WHERE id=?", saved.get("master_layout_json"), copy);
            for (var page : snapshotPages(id)) {
                copyPage(copy, page);
            }
            return copy;
        });
    }

    boolean restorePage(Accounts.User user, long deck, long versionId, long slide, long expected) throws Exception {
        return db.transaction(() -> {
            requireProject(user, deck, Accounts.Access.EDITOR);
            var saved = version(deck, versionId);
            var source = db.one("SELECT * FROM deck_version_slides WHERE version_id=? AND source_slide_id=?",
                    versionId, slide);
            var current = currentPageForRestore(deck, slide, expected);
            boolean contentChanged = restorePageContent(slide, current, source);
            boolean imageChanged = !Objects.equals(current.get("asset_id"), source.get("asset_id"));
            if (imageChanged) {
                Long node = source.get("asset_id") instanceof Number asset ? restoredNode(slide, asset.longValue()) : null;
                studio.select(slide, node);
            }
            if (contentChanged || imageChanged) {
                activity.recordPage(user, slide, ProjectActivity.Action.PAGE_RESTORED,
                        new ProjectActivity.Version(versionId, (String) saved.get("name")));
            }
            return contentChanged || imageChanged;
        });
    }

    private Map<String, Object> currentPageForRestore(long deck, long slide, long expected) throws SQLException {
        var matches = db.rows("""
                SELECT s.*, n.asset_id FROM slides s LEFT JOIN image_nodes n ON n.id=s.selected_node_id
                WHERE s.id=? AND s.deck_id=? AND s.deleted_at IS NULL
                """, slide, deck);
        if (matches.isEmpty() || number(matches.getFirst(), "edit_revision") != expected) {
            throw new Problem(409, "当前页面已变化，请刷新对比后重新确认。");
        }
        return matches.getFirst();
    }

    private boolean restorePageContent(long slide, Map<String, Object> current, Map<String, Object> source)
            throws SQLException {
        boolean requirementsChanged = REQUIREMENT_FIELDS.stream()
                .anyMatch(field -> !Objects.equals(current.get(field), source.get(field)));
        boolean titleChanged = !Objects.equals(current.get("title"), source.get("title"));
        boolean layoutChanged = !Objects.equals(current.get("layout_json"), source.get("layout_json"))
                || !Objects.equals(current.get("use_master"), source.get("use_master"));
        if (!requirementsChanged && !titleChanged && !layoutChanged) return false;
        db.execute("""
                UPDATE slides SET title=?,page_type=?,required_text=?,content=?,local_style=?,layout_json=?,use_master=?,
                    requirements_revision=requirements_revision+? WHERE id=?
                """, source.get("title"), source.get("page_type"), source.get("required_text"), source.get("content"),
                source.get("local_style"), source.get("layout_json"), source.get("use_master"), requirementsChanged ? 1 : 0, slide);
        return true;
    }

    private long restoredNode(long slide, long asset) throws SQLException {
        db.one("SELECT id FROM assets WHERE id=? AND purged_at IS NULL", asset);
        var candidates = db.rows("""
                SELECT id FROM image_nodes WHERE slide_id=? AND asset_id=?
                    AND deleted_at IS NULL AND cleared_at IS NULL ORDER BY id DESC LIMIT 1
                """, slide, asset);
        return candidates.isEmpty() ? studio.addRestoredImage(slide, asset) : number(candidates.getFirst(), "id");
    }

    void delete(Accounts.User user, long deck, long id) throws Exception {
        db.transaction(() -> {
            requireProject(user, deck, Accounts.Access.OWNER);
            if (db.execute("DELETE FROM deck_versions WHERE deck_id=? AND id=?", deck, id) == 0) {
                throw new Problem(404, "找不到这个项目版本。");
            }
            cleanup.markUnreferencedImages();
            return null;
        });
    }

    private Project requireProject(Accounts.User user, long deck, Accounts.Access minimum)
            throws SQLException {
        var access = accounts.projectAccess(user, deck);
        access.require(minimum);
        var project = db.one("SELECT title,style,master_layout_json FROM decks WHERE id=? AND deleted_at IS NULL", deck);
        return new Project((String) project.get("title"), (String) project.get("style"),
                (String) project.get("master_layout_json"), access);
    }

    private Map<String, Object> version(long deck, long id) throws SQLException {
        return db.one(VERSION_DETAILS + " WHERE v.deck_id=? AND v.id=?", deck, id);
    }

    private List<Map<String, Object>> snapshotPages(long id) throws SQLException {
        return db.rows("""
                SELECT source_slide_id,position,title,page_type,required_text,content,local_style,asset_id,layout_json,use_master
                FROM deck_version_slides WHERE version_id=? ORDER BY position
                """, id);
    }

    private void copyPage(long deck, Map<String, Object> page) throws Exception {
        long id = db.insert("""
                INSERT INTO slides(deck_id,position,title,page_type,required_text,content,local_style,layout_json,use_master)
                VALUES(?,?,?,?,?,?,?,?,?)
                """, deck, page.get("position"), page.get("title"), page.get("page_type"),
                page.get("required_text"), page.get("content"), page.get("local_style"), page.get("layout_json"), page.get("use_master"));
        if (page.get("asset_id") instanceof Number asset) {
            studio.select(id, studio.addRestoredImage(id, asset.longValue()));
        }
    }

    private static Comparison compare(Map<String, Object> saved, List<Map<String, Object>> before, Target target) {
        var oldPages = new LinkedHashMap<Long, Map<String, Object>>();
        before.forEach(page -> oldPages.put(number(page, "source_slide_id"), page));
        var changes = new ArrayList<PageChange>();
        boolean masterChanged = !Objects.equals(saved.get("master_layout_json"), target.masterLayout());
        for (var page : target.pages()) {
            long slide = number(page, "source_slide_id");
            var previous = oldPages.remove(slide);
            int position = position(page);
            if (previous == null) {
                changes.add(new PageChange(slide, "added", (String) page.get("title"), null, position, List.of()));
            } else {
                var fields = new ArrayList<>(PAGE_FIELDS.stream()
                        .filter(key -> !Objects.equals(previous.get(key), page.get(key))).toList());
                if (masterChanged && (number(previous, "use_master") == 1 || number(page, "use_master") == 1)) {
                    fields.add("master_layout_json");
                }
                if (!fields.isEmpty()) {
                    changes.add(new PageChange(slide, "changed", (String) page.get("title"), position(previous), position, fields));
                }
            }
        }
        oldPages.forEach((slide, page) -> changes.add(
                new PageChange(slide, "removed", (String) page.get("title"), position(page), null, List.of())));
        return new Comparison(target.name(), !Objects.equals(saved.get("deck_title"), target.title()),
                !Objects.equals(saved.get("deck_style"), target.style()), masterChanged, changes);
    }

    private static int position(Map<String, Object> page) {
        return Math.toIntExact(number(page, "position"));
    }
}
