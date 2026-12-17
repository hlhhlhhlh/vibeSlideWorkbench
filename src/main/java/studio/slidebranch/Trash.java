package studio.slidebranch;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class Trash {
    static final int RETENTION_DAYS = 30;
    private static final String EDITABLE_DECKS = """
            WITH editable_decks AS (
                SELECT d.* FROM decks d WHERE d.purged_at IS NULL AND (
                    (? AND d.owner_id IS NULL) OR d.owner_id=? OR
                    (d.deleted_at IS NULL AND EXISTS (SELECT 1 FROM deck_members m
                        WHERE m.deck_id=d.id AND m.user_id=? AND m.permission='editor'))
                )
            )
            """;

    private final Studio studio;
    private final Database db;
    private final Collaboration collaboration;
    private final TrashCleanup cleanup;
    private final ProjectActivity activity;

    record Item(String kind, long id) {}

    private record PreviewScope(String title, String pageFilter) {}

    Trash(Studio studio, Collaboration collaboration, TrashCleanup cleanup, ProjectActivity activity) {
        this.studio = studio;
        db = studio.db;
        this.collaboration = collaboration;
        this.cleanup = cleanup;
        this.activity = activity;
    }

    Map<String, Object> list(Collaboration.Client user) throws Exception {
        return db.transaction(() -> {
            Long userId = user.accountId();
            var entries = db.rows(EDITABLE_DECKS + """
                    SELECT 'deck' AS kind, d.id, d.id AS deck_id, d.title, NULL AS project_title,
                        NULL AS slide_title, d.deleted_at, UNIX_TIMESTAMP(d.purge_after) AS expires_at,
                        NULL AS image_count,
                        (SELECT COUNT(*) FROM slides s WHERE s.deck_id=d.id AND s.deleted_at IS NULL) AS page_count,
                        NULL AS slide_id
                    FROM editable_decks d WHERE d.deleted_at IS NOT NULL
                    UNION ALL
                    SELECT 'slide', s.id, d.id, COALESCE(NULLIF(s.title,''), CONCAT('第 ',s.position,' 页')),
                        d.title, NULL, s.deleted_at,
                        UNIX_TIMESTAMP(s.purge_after), (SELECT COUNT(*) FROM image_node_details n
                            WHERE n.slide_id=s.id AND n.deleted_at IS NULL AND n.cleared_at IS NULL), NULL, s.id
                    FROM slides s JOIN editable_decks d ON d.id=s.deck_id
                    WHERE d.deleted_at IS NULL AND s.deleted_at IS NOT NULL AND s.purged_at IS NULL
                    UNION ALL
                    SELECT 'candidate', n.id, d.id, NULL, d.title,
                        COALESCE(NULLIF(s.title,''), CONCAT('第 ',s.position,' 页')), n.deleted_at,
                        UNIX_TIMESTAMP(n.purge_after), NULL, NULL, n.slide_id
                    FROM image_node_details n JOIN slides s ON s.id=n.slide_id JOIN editable_decks d ON d.id=s.deck_id
                    WHERE d.deleted_at IS NULL AND s.deleted_at IS NULL
                        AND n.deleted_at IS NOT NULL AND n.cleared_at IS NULL
                    ORDER BY deleted_at DESC, id DESC
                    """, user.local(), userId, userId);
            return Map.of("retention_days", RETENTION_DAYS, "items", entries);
        });
    }

    List<Map<String, Object>> destinations(Collaboration.Client user) throws SQLException {
        Long userId = user.accountId();
        return db.rows(EDITABLE_DECKS + """
                SELECT d.id AS deck_id,d.title AS project_title,s.id,
                    COALESCE(NULLIF(s.title,''),CONCAT('第 ',s.position,' 页')) AS title
                FROM editable_decks d JOIN slides s ON s.deck_id=d.id
                WHERE d.deleted_at IS NULL AND s.deleted_at IS NULL
                ORDER BY d.title,d.id,s.position
                """, user.local(), userId, userId);
    }

    Map<String, Object> contents(Collaboration.Client user, String kind, long id) throws Exception {
        return db.transaction(() -> {
            var scope = previewScope(user, kind, id);
            var pages = db.rows("""
                    SELECT s.id, s.title, s.position, s.page_type, s.required_text, s.content,
                        s.local_style, s.selected_node_id FROM slide_details s WHERE %s ORDER BY s.position
                    """.formatted(scope.pageFilter()), id);
            var images = db.rows("""
                    SELECT n.id,n.slide_id FROM image_node_details n JOIN slides s ON s.id=n.slide_id
                    JOIN assets a ON a.id=n.asset_id WHERE %s
                        AND n.deleted_at IS NULL AND n.cleared_at IS NULL AND a.purged_at IS NULL
                    ORDER BY n.id DESC
                    """.formatted(scope.pageFilter()), id);
            var imagesByPage = new HashMap<Long, List<Map<String, Object>>>();
            for (var image : images) {
                imagesByPage.computeIfAbsent(number(image, "slide_id"), ignored -> new ArrayList<>()).add(image);
            }
            for (var page : pages) {
                page.put("images", imagesByPage.getOrDefault(number(page, "id"), List.of()));
            }
            return Map.of("title", scope.title(), "pages", pages);
        });
    }

    Map<String, Object> contentAsset(Collaboration.Client user, String kind, long id, long node) throws Exception {
        return db.transaction(() -> {
            var scope = previewScope(user, kind, id);
            return db.one("""
                    SELECT a.storage_key,a.mime_type,n.asset_id,n.slide_id,s.selected_node_id
                    FROM image_node_details n JOIN slides s ON s.id=n.slide_id
                    JOIN assets a ON a.id=n.asset_id WHERE %s AND n.id=?
                        AND n.deleted_at IS NULL AND n.cleared_at IS NULL AND a.purged_at IS NULL
                    """.formatted(scope.pageFilter()), id, node);
        });
    }

    private PreviewScope previewScope(Collaboration.Client user, String kind, long id) throws SQLException {
        if (kind.equals("deck")) {
            var deck = db.one("SELECT title FROM decks WHERE id=? AND deleted_at IS NOT NULL AND purged_at IS NULL", id);
            collaboration.projectAccess(user, id).require(Collaboration.Access.OWNER);
            return new PreviewScope((String) deck.get("title"), "s.deck_id=? AND s.deleted_at IS NULL");
        }
        if (kind.equals("slide")) {
            var page = trashedSlide(id);
            collaboration.projectAccess(user, number(page, "deck_id")).require(Collaboration.Access.EDITOR);
            return new PreviewScope((String) page.get("title"), "s.id=?");
        }
        throw new Problem(400, "未知的回收站类型。");
    }

    void deleteDeck(Collaboration.Client user, long deck) throws Exception {
        db.transaction(() -> {
            collaboration.projectAccess(user, deck).require(Collaboration.Access.OWNER);
            if (db.execute("""
                    UPDATE decks SET deleted_at=CURRENT_TIMESTAMP, purge_after=DATE_ADD(CURRENT_TIMESTAMP,INTERVAL ? DAY)
                    WHERE id=? AND deleted_at IS NULL
                    """, RETENTION_DAYS, deck) == 0) {
                throw new Problem(404, "演示稿不存在。");
            }
            return null;
        });
    }

    void deleteSlide(Collaboration.Client user, long slide) throws Exception {
        db.transaction(() -> {
            var page = studio.activeSlide(slide);
            collaboration.projectAccess(user, number(page, "deck_id")).require(Collaboration.Access.EDITOR);
            activity.recordPage(user, slide, ProjectActivity.Action.PAGE_DELETED);
            db.execute("""
                    UPDATE slides SET deleted_at=CURRENT_TIMESTAMP, purge_after=DATE_ADD(CURRENT_TIMESTAMP,INTERVAL ? DAY) WHERE id=?
                    """, RETENTION_DAYS, slide);
            return null;
        });
    }

    void deleteCandidate(Collaboration.Client user, long node) throws Exception {
        db.transaction(() -> {
            var candidate = db.one("""
                    SELECT n.slide_id, n.deleted_at FROM image_node_details n
                    WHERE n.id=? AND n.cleared_at IS NULL
                    """, node);
            var page = studio.activeSlide(number(candidate, "slide_id"));
            collaboration.projectAccess(user, number(page, "deck_id")).require(Collaboration.Access.EDITOR);
            if (candidate.get("deleted_at") == null) {
                if (page.get("selected_node_id") instanceof Number selected && selected.longValue() == node) {
                    throw new Problem(409, "请先取消采用或换图。");
                }
                db.execute("""
                        UPDATE image_nodes SET deleted_at=CURRENT_TIMESTAMP, purge_after=DATE_ADD(CURRENT_TIMESTAMP,INTERVAL ? DAY) WHERE id=?
                        """, RETENTION_DAYS, node);
            }
            return null;
        });
    }

    int discardCandidates(Collaboration.Client user, long deck) throws Exception {
        return db.transaction(() -> {
            collaboration.projectAccess(user, deck).require(Collaboration.Access.EDITOR);
            db.one("SELECT id FROM decks WHERE id=? AND deleted_at IS NULL", deck);
            return db.execute("""
                    UPDATE image_nodes AS n SET deleted_at=CURRENT_TIMESTAMP, purge_after=DATE_ADD(CURRENT_TIMESTAMP,INTERVAL ? DAY)
                    WHERE n.deleted_at IS NULL AND n.cleared_at IS NULL
                        AND EXISTS (SELECT 1 FROM image_node_details i JOIN slides s ON s.id=i.slide_id
                            WHERE i.id=n.id AND s.deck_id=? AND s.deleted_at IS NULL AND s.selected_node_id<>n.id)
                    """, RETENTION_DAYS, deck);
        });
    }

    void restore(Collaboration.Client user, String kind, long id) throws Exception {
        restoreBatch(user, List.of(new Item(kind, id)));
    }

    int restoreBatch(Collaboration.Client user, List<Item> items) throws Exception {
        return db.transaction(() -> {
            for (var item : items) {
                switch (item.kind()) {
                    case "deck" -> restoreDeck(user, item.id());
                    case "slide" -> restoreSlide(user, item.id());
                    case "candidate" -> restoreCandidate(user, item.id());
                    default -> throw new Problem(400, "未知的回收站类型。");
                }
            }
            return items.size();
        });
    }

    int deleteBatch(Collaboration.Client user, List<Item> items) throws Exception {
        return db.transaction(() -> {
            for (var item : items) {
                if (item.kind().equals("candidate")) {
                    candidateAsset(user, item.id());
                } else {
                    previewScope(user, item.kind(), item.id());
                }
                cleanup.expireSelected(item);
            }
            cleanup.finalizePurges();
            return items.size();
        });
    }

    long restoreImageTo(Collaboration.Client user, Item root, long node, long targetSlide) throws Exception {
        return db.transaction(() -> {
            var source = candidateInScope(user, root, node);
            var target = studio.activeSlide(targetSlide);
            collaboration.projectAccess(user, number(target, "deck_id")).require(Collaboration.Access.EDITOR);
            if (number(source, "slide_id") == targetSlide) {
                restoreCandidate(node);
                return node;
            }
            // A node belongs to its original page and may still be referenced by its export or job history.
            cleanup.clearCandidate(node);
            return studio.addRestoredImage(targetSlide, number(source, "asset_id"));
        });
    }

    void deleteImageInScope(Collaboration.Client user, Item root, long node) throws Exception {
        db.transaction(() -> {
            candidateInScope(user, root, node);
            cleanup.clearCandidate(node);
            cleanup.finalizePurges();
            return null;
        });
    }

    private Map<String, Object> candidateInScope(Collaboration.Client user, Item root, long node) throws Exception {
        if (root.kind().equals("candidate")) {
            if (root.id() != node) {
                throw new Problem(404, "回收站中找不到此候选图。");
            }
            return candidateAsset(user, node);
        }
        var asset = contentAsset(user, root.kind(), root.id(), node);
        if (asset.get("selected_node_id") instanceof Number chosen && chosen.longValue() == node) {
            throw new Problem(409, "采用图随原页面保留，请恢复页面后再调整。");
        }
        return asset;
    }

    private void restoreDeck(Collaboration.Client user, long deck) throws SQLException {
        collaboration.projectAccess(user, deck).require(Collaboration.Access.OWNER);
        if (db.execute("""
                UPDATE decks SET deleted_at=NULL, purge_after=NULL
                WHERE id=? AND deleted_at IS NOT NULL AND purged_at IS NULL
                """, deck) == 0) {
            throw new Problem(404, "回收站中找不到此项目。");
        }
    }

    private void restoreSlide(Collaboration.Client user, long slide) throws SQLException {
        var page = trashedSlide(slide);
        long deck = number(page, "deck_id");
        collaboration.projectAccess(user, deck).require(Collaboration.Access.EDITOR);
        db.execute("""
                UPDATE slides SET deleted_at=NULL, purge_after=NULL, position=(
                    SELECT next_pos FROM (SELECT COALESCE(MAX(position),0)+1 AS next_pos FROM slides WHERE deck_id=? AND deleted_at IS NULL) active)
                WHERE id=?
                """, deck, slide);
        activity.recordPage(user, slide, ProjectActivity.Action.PAGE_RECOVERED);
    }

    private Map<String, Object> trashedSlide(long slide) throws SQLException {
        return db.one("""
                SELECT s.deck_id, COALESCE(NULLIF(s.title,''),CONCAT('第 ',s.position,' 页')) AS title
                FROM slides s JOIN decks d ON d.id=s.deck_id
                WHERE s.id=? AND s.deleted_at IS NOT NULL AND s.purged_at IS NULL AND d.deleted_at IS NULL
                """, slide);
    }

    private void restoreCandidate(Collaboration.Client user, long node) throws Exception {
        candidateAsset(user, node);
        restoreCandidate(node);
    }

    private void restoreCandidate(long node) throws SQLException {
        db.execute("UPDATE image_nodes SET deleted_at=NULL, purge_after=NULL WHERE id=?", node);
    }

    Map<String, Object> candidateAsset(Collaboration.Client user, long node) throws Exception {
        return db.transaction(() -> {
            var candidate = db.one("""
                    SELECT a.storage_key, a.mime_type, n.asset_id, n.slide_id, s.deck_id FROM image_node_details n
                    JOIN assets a ON a.id=n.asset_id JOIN slides s ON s.id=n.slide_id
                    JOIN decks d ON d.id=s.deck_id
                    WHERE n.id=? AND n.deleted_at IS NOT NULL AND n.cleared_at IS NULL AND a.purged_at IS NULL
                        AND s.deleted_at IS NULL AND d.deleted_at IS NULL
                    """, node);
            collaboration.projectAccess(user, number(candidate, "deck_id")).require(Collaboration.Access.EDITOR);
            return candidate;
        });
    }

}
