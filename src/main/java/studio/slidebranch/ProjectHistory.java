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
                s.edit_revision
            FROM slides s LEFT JOIN image_nodes n ON n.id=s.selected_node_id
            WHERE s.deck_id=? AND s.deleted_at IS NULL ORDER BY s.position
            """;
    private static final String VERSION_DETAILS = """
            SELECT v.*, COALESCE(u.name,'本机使用者') AS author
            FROM deck_versions v LEFT JOIN project_history_authors u ON u.id=v.created_by
            """;
    private static final List<String> PAGE_FIELDS =
            List.of("position", "title", "page_type", "required_text", "content", "local_style", "asset_id");
    private static final List<String> REQUIREMENT_FIELDS = List.of("page_type", "required_text", "content", "local_style");

    private final Studio studio;
    private final Database db;
    private final Collaboration collaboration;
    private final TrashCleanup cleanup;
    private final ProjectActivity activity;

    private record Project(String title, String style, Collaboration.Access access) {}
    private record Target(Long versionId, String name, String title, String style, List<Map<String, Object>> pages) {}
    private record PageChange(long slideId, String kind, String title, Integer before, Integer after, List<String> fields) {}
    private record Comparison(String target, boolean titleChanged, boolean styleChanged, List<PageChange> changes) {}

    ProjectHistory(Studio studio, Collaboration collaboration, TrashCleanup cleanup, ProjectActivity activity) {
        this.studio = studio;
        db = studio.db;
        this.collaboration = collaboration;
        this.cleanup = cleanup;
        this.activity = activity;
    }

    List<Map<String, Object>> list(Collaboration.Client user, long deck) throws Exception {
        return db.transaction(() -> {
            requireProject(user, deck, Collaboration.Access.VIEWER);
            return db.rows("""
                    SELECT v.id,v.name,v.created_at,COALESCE(u.name,'本机使用者') AS author,
                        (SELECT COUNT(*) FROM deck_version_slides s WHERE s.version_id=v.id) AS page_count
                    FROM deck_versions v LEFT JOIN project_history_authors u ON u.id=v.created_by
                    WHERE v.deck_id=? ORDER BY v.id DESC
                    """, deck);
        });
    }

    long save(Collaboration.Client user, long deck, String name) throws Exception {
        return db.transaction(() -> {
            var project = requireProject(user, deck, Collaboration.Access.EDITOR);
            Long author = activity.authorId(user);
            long version = db.insert("""
                    INSERT INTO deck_versions(deck_id,name,deck_title,deck_style,created_by) VALUES(?,?,?,?,?)
                    """, deck, name, project.title(), project.style(), author);
            db.execute("""
                    INSERT INTO deck_version_slides(version_id,source_slide_id,position,title,page_type,
                        required_text,content,local_style,asset_id)
                    SELECT ?,p.source_slide_id,p.position,p.title,p.page_type,p.required_text,p.content,p.local_style,p.asset_id FROM (
                    """ + LIVE_PAGES + ") p", version, deck);
            activity.recordVersionSaved(author, deck, version, name);
            return version;
        });
    }

    Map<String, Object> detail(Collaboration.Client user, long deck, long id, Long compareWith) throws Exception {
        return db.transaction(() -> {
            var project = requireProject(user, deck, Collaboration.Access.VIEWER);
            var saved = version(deck, id);
            var pages = snapshotPages(id);
            Target target;
            if (compareWith == null) {
                target = new Target(null, "当前稿", project.title(), project.style(), db.rows(LIVE_PAGES, deck));
            } else {
                target = comparisonTarget(deck, compareWith);
            }
            return Map.of("version", saved, "pages", pages, "target", target,
                    "access", project.access().nameForApi(), "comparison", compare(saved, pages, target));
        });
    }

    private Target comparisonTarget(long deck, long id) throws SQLException {
        var other = version(deck, id);
        return new Target(id, (String) other.get("name"), (String) other.get("deck_title"),
                (String) other.get("deck_style"), snapshotPages(id));
    }

    Map<String, Object> image(Collaboration.Client user, long deck, long version, long page) throws Exception {
        return db.transaction(() -> {
            requireProject(user, deck, Collaboration.Access.VIEWER);
            return db.one("""
                    SELECT a.storage_key,a.mime_type FROM deck_version_slides p
                    JOIN deck_versions v ON v.id=p.version_id JOIN assets a ON a.id=p.asset_id
                    WHERE v.deck_id=? AND v.id=? AND p.source_slide_id=? AND a.purged_at IS NULL
                    """, deck, version, page);
        });
    }

    long copy(Collaboration.Client user, long deck, long id, String title) throws Exception {
        return db.transaction(() -> {
            requireProject(user, deck, Collaboration.Access.EDITOR);
            var saved = version(deck, id);
            long copy = studio.createDeck(title, (String) saved.get("deck_style"), user.newProjectOwner());
            for (var page : snapshotPages(id)) {
                copyPage(copy, page);
            }
            return copy;
        });
    }

    boolean restorePage(Collaboration.Client user, long deck, long versionId, long slide, long expected) throws Exception {
        return db.transaction(() -> {
            requireProject(user, deck, Collaboration.Access.EDITOR);
            var saved = version(deck, versionId);
            var source = db.one("SELECT * FROM deck_version_slides WHERE version_id=? AND source_slide_id=?",
                    versionId, slide);
            var current = currentPageForRestore(deck, slide, expected);
            boolean textChanged = restorePageText(slide, current, source);
            boolean imageChanged = !Objects.equals(current.get("asset_id"), source.get("asset_id"));
            if (imageChanged) {
                Long node = null;
                if (source.get("asset_id") instanceof Number asset) {
                    node = restoredNode(slide, asset.longValue());
                }
                studio.select(slide, node);
            }
            if (textChanged || imageChanged) {
                activity.recordPage(user, slide, ProjectActivity.Action.PAGE_RESTORED,
                        new ProjectActivity.Version(versionId, (String) saved.get("name")));
            }
            return textChanged || imageChanged;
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

    private boolean restorePageText(long slide, Map<String, Object> current, Map<String, Object> source)
            throws SQLException {
        boolean requirementsChanged = REQUIREMENT_FIELDS.stream()
                .anyMatch(field -> !Objects.equals(current.get(field), source.get(field)));
        if (!requirementsChanged && Objects.equals(current.get("title"), source.get("title"))) {
            return false;
        }
        int revisionIncrement = 0;
        if (requirementsChanged) {
            revisionIncrement = 1;
        }
        db.execute("""
                UPDATE slides SET title=?,page_type=?,required_text=?,content=?,local_style=?,
                    requirements_revision=requirements_revision+? WHERE id=?
                """, source.get("title"), source.get("page_type"), source.get("required_text"), source.get("content"),
                source.get("local_style"), revisionIncrement, slide);
        return true;
    }

    private long restoredNode(long slide, long asset) throws SQLException {
        db.one("SELECT id FROM assets WHERE id=? AND purged_at IS NULL", asset);
        var candidates = db.rows("""
                SELECT id FROM image_nodes WHERE slide_id=? AND asset_id=?
                    AND deleted_at IS NULL AND cleared_at IS NULL ORDER BY id DESC LIMIT 1
                """, slide, asset);
        if (candidates.isEmpty()) {
            return studio.addRestoredImage(slide, asset);
        }
        return number(candidates.getFirst(), "id");
    }

    void delete(Collaboration.Client user, long deck, long id) throws Exception {
        db.transaction(() -> {
            requireProject(user, deck, Collaboration.Access.OWNER);
            if (db.execute("DELETE FROM deck_versions WHERE deck_id=? AND id=?", deck, id) == 0) {
                throw new Problem(404, "找不到这个项目版本。");
            }
            cleanup.markUnreferencedImages();
            return null;
        });
    }

    private Project requireProject(Collaboration.Client user, long deck, Collaboration.Access minimum)
            throws SQLException {
        var access = collaboration.projectAccess(user, deck);
        access.require(minimum);
        var project = db.one("SELECT title,style FROM decks WHERE id=? AND deleted_at IS NULL", deck);
        return new Project((String) project.get("title"), (String) project.get("style"), access);
    }

    private Map<String, Object> version(long deck, long id) throws SQLException {
        return db.one(VERSION_DETAILS + " WHERE v.deck_id=? AND v.id=?", deck, id);
    }

    private List<Map<String, Object>> snapshotPages(long id) throws SQLException {
        return db.rows("""
                SELECT source_slide_id,position,title,page_type,required_text,content,local_style,asset_id
                FROM deck_version_slides WHERE version_id=? ORDER BY position
                """, id);
    }

    private void copyPage(long deck, Map<String, Object> page) throws Exception {
        long id = db.insert("""
                INSERT INTO slides(deck_id,position,title,page_type,required_text,content,local_style)
                VALUES(?,?,?,?,?,?,?)
                """, deck, page.get("position"), page.get("title"), page.get("page_type"),
                page.get("required_text"), page.get("content"), page.get("local_style"));
        if (page.get("asset_id") instanceof Number asset) {
            studio.select(id, studio.addRestoredImage(id, asset.longValue()));
        }
    }

    private static Comparison compare(Map<String, Object> saved, List<Map<String, Object>> before, Target target) {
        var oldPages = new LinkedHashMap<Long, Map<String, Object>>();
        before.forEach(page -> oldPages.put(number(page, "source_slide_id"), page));
        var changes = new ArrayList<PageChange>();
        for (var page : target.pages()) {
            long slide = number(page, "source_slide_id");
            var previous = oldPages.remove(slide);
            int position = position(page);
            if (previous == null) {
                changes.add(new PageChange(slide, "added", (String) page.get("title"), null, position, List.of()));
            } else {
                var fields = PAGE_FIELDS.stream().filter(key -> !Objects.equals(previous.get(key), page.get(key))).toList();
                if (!fields.isEmpty()) {
                    changes.add(new PageChange(slide, "changed", (String) page.get("title"), position(previous), position, fields));
                }
            }
        }
        oldPages.forEach((slide, page) -> changes.add(
                new PageChange(slide, "removed", (String) page.get("title"), position(page), null, List.of())));
        return new Comparison(target.name(), !Objects.equals(saved.get("deck_title"), target.title()),
                !Objects.equals(saved.get("deck_style"), target.style()), changes);
    }

    private static int position(Map<String, Object> page) {
        return Math.toIntExact(number(page, "position"));
    }
}
