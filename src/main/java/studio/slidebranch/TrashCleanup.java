package studio.slidebranch;

import java.io.IOException;
import java.nio.file.Files;
import java.sql.SQLException;
import static studio.slidebranch.Database.number;

final class TrashCleanup {
    private static final String MARK_UNREFERENCED_ASSETS = """
            UPDATE assets AS a SET purged_at=CURRENT_TIMESTAMP, file_deleted_at=NULL
            WHERE a.purged_at IS NULL
                AND NOT EXISTS (SELECT 1 FROM image_node_details n WHERE n.asset_id=a.id AND n.cleared_at IS NULL)
                AND NOT EXISTS (SELECT 1 FROM library_items l WHERE l.asset_id=a.id AND l.deleted_at IS NULL)
                AND NOT EXISTS (SELECT 1 FROM image_node_details n JOIN export_items i ON i.node_id=n.id
                    WHERE n.asset_id=a.id)
                AND NOT EXISTS (SELECT 1 FROM deck_version_slides v WHERE v.asset_id=a.id)
                AND NOT EXISTS (SELECT 1 FROM image_node_details n JOIN generation_job_details j ON j.source_node_id=n.id
                    WHERE n.asset_id=a.id AND j.status IN ('queued','running'))
            """;

    private final Studio studio;
    private final Database db;

    TrashCleanup(Studio studio) {
        this.studio = studio;
        db = studio.db;
    }

    // Commit the removal decisions before touching the filesystem so a restart can retry them.
    void sweep() throws Exception {
        db.transaction(() -> {
            expireDecks(null);
            expireSlides(null);
            expireCandidates();
            finalizePurges();
            return null;
        });
        removePendingFiles();
    }

    void deleteLibraryItem(long item) throws Exception {
        long asset = db.transaction(() -> {
            var rows = db.rows("""
                    SELECT asset_id FROM library_items WHERE id=? AND deleted_at IS NULL
                    """, item);
            if (rows.isEmpty()) {
                throw new Problem(404, "素材不存在。");
            }
            long id = number(rows.getFirst(), "asset_id");
            db.execute("UPDATE library_items SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", item);
            db.execute(MARK_UNREFERENCED_ASSETS + " AND a.id=?", id);
            return id;
        });
        removeImageFile(asset);
    }

    void expireSelected(Trash.Item item) throws SQLException {
        if (item.kind().equals("candidate")) {
            clearCandidate(item.id());
            return;
        }
        int changed = switch (item.kind()) {
            case "deck" -> expireDecks(item.id());
            case "slide" -> expireSlides(item.id());
            default -> throw new Problem(400, "未知的回收站类型。");
        };
        if (changed == 0) {
            throw new Problem(409, "所选记录还有未完成的任务，请稍后再永久删除。");
        }
    }

    void clearCandidate(long node) throws SQLException {
        if (db.execute("""
                UPDATE image_nodes AS n SET cleared_at=CURRENT_TIMESTAMP
                WHERE n.id=? AND n.cleared_at IS NULL
                    AND NOT EXISTS (SELECT 1 FROM generation_job_details j
                        WHERE j.source_node_id=n.id AND j.status IN ('queued','running'))
                """, node) == 0) {
            throw new Problem(409, "这张图片还有未完成的任务，请稍后再操作。");
        }
    }

    void finalizePurges() throws SQLException {
        db.execute("""
                UPDATE slides AS s SET purged_at=CURRENT_TIMESTAMP, deleted_at=COALESCE(s.deleted_at,CURRENT_TIMESTAMP)
                WHERE s.purged_at IS NULL AND EXISTS (SELECT 1 FROM decks d WHERE d.id=s.deck_id AND d.purged_at IS NOT NULL)
                """);
        db.execute("""
                UPDATE image_nodes AS n SET cleared_at=CURRENT_TIMESTAMP
                WHERE n.cleared_at IS NULL AND EXISTS (
                    SELECT 1 FROM image_node_details i JOIN slides s ON s.id=i.slide_id
                    WHERE i.id=n.id AND s.purged_at IS NOT NULL)
                """);
        db.execute("""
                DELETE FROM export_items WHERE export_id IN (
                    SELECT e.id FROM exports e JOIN decks d ON d.id=e.deck_id WHERE d.purged_at IS NOT NULL)
                """);
        db.execute("""
                DELETE FROM project_activity WHERE id IN (
                    SELECT a.id FROM project_activity_details a JOIN decks d ON d.id=a.deck_id
                    WHERE d.purged_at IS NOT NULL)
                """);
        db.execute("DELETE FROM deck_versions WHERE deck_id IN (SELECT id FROM decks WHERE purged_at IS NOT NULL)");
        markUnreferencedImages();
    }

    synchronized void removePendingFiles() throws Exception {
        removeImageFiles();
        removeExportFiles();
    }

    private int expireDecks(Long id) throws SQLException {
        return db.execute("""
                UPDATE decks AS d SET purged_at=CURRENT_TIMESTAMP
                WHERE d.deleted_at IS NOT NULL AND d.purged_at IS NULL
                    AND ((? IS NULL AND d.purge_after<=CURRENT_TIMESTAMP) OR d.id=?)
                    AND NOT EXISTS (SELECT 1 FROM exports e WHERE e.deck_id=d.id AND e.status IN ('queued','running'))
                    AND NOT EXISTS (SELECT 1 FROM generation_job_details j JOIN slides s ON s.id=j.slide_id
                        WHERE s.deck_id=d.id AND j.status IN ('queued','running'))
                """, id, id);
    }

    private int expireSlides(Long id) throws SQLException {
        return db.execute("""
                UPDATE slides AS s SET purged_at=CURRENT_TIMESTAMP
                WHERE s.deleted_at IS NOT NULL AND s.purged_at IS NULL
                    AND ((? IS NULL AND s.purge_after<=CURRENT_TIMESTAMP) OR s.id=?)
                    AND EXISTS (SELECT 1 FROM decks d WHERE d.id=s.deck_id AND d.deleted_at IS NULL)
                    AND NOT EXISTS (SELECT 1 FROM generation_job_details j
                        WHERE j.slide_id=s.id AND j.status IN ('queued','running'))
                """, id, id);
    }

    private void expireCandidates() throws SQLException {
        db.execute("""
                UPDATE image_nodes AS n SET cleared_at=CURRENT_TIMESTAMP
                WHERE n.deleted_at IS NOT NULL AND n.cleared_at IS NULL
                    AND n.purge_after<=CURRENT_TIMESTAMP
                    AND EXISTS (SELECT 1 FROM image_node_details i JOIN slides s ON s.id=i.slide_id
                        JOIN decks d ON d.id=s.deck_id WHERE i.id=n.id AND d.deleted_at IS NULL AND s.deleted_at IS NULL)
                    AND NOT EXISTS (SELECT 1 FROM generation_job_details j
                        WHERE j.source_node_id=n.id AND j.status IN ('queued','running'))
                """);
    }

    void markUnreferencedImages() throws SQLException {
        db.execute(MARK_UNREFERENCED_ASSETS + """
                AND EXISTS (SELECT 1 FROM image_node_details n WHERE n.asset_id=a.id AND n.cleared_at IS NOT NULL)
                """);
    }

    private void removeImageFiles() throws Exception {
        for (var row : db.rows("SELECT id FROM assets WHERE purged_at IS NOT NULL AND file_deleted_at IS NULL")) {
            removeImageFile(number(row, "id"));
        }
    }

    private void removeImageFile(long id) throws Exception {
        try {
            db.transaction(() -> {
                // Serialize the pending check and delete with re-uploads of the same hash.
                var pending = db.rows("""
                        SELECT storage_key FROM assets WHERE id=? AND purged_at IS NOT NULL AND file_deleted_at IS NULL
                        """, id);
                if (!pending.isEmpty()) {
                    String key = (String) pending.getFirst().get("storage_key");
                    if (!key.matches("[0-9a-f]{64}\\.(png|jpeg)")) {
                        throw new IOException("无效的图片存储文件名。");
                    }
                    Files.deleteIfExists(studio.assets.resolve(key));
                    db.execute("UPDATE assets SET file_deleted_at=CURRENT_TIMESTAMP WHERE id=?", id);
                }
                return null;
            });
        } catch (IOException failure) {
            System.err.println("回收图片 #" + id + " 失败，将重试。 " + failure.getMessage());
        }
    }

    private void removeExportFiles() throws Exception {
        var pending = db.rows("""
                SELECT e.id,e.format FROM exports e JOIN decks d ON d.id=e.deck_id
                WHERE d.purged_at IS NOT NULL AND e.file_deleted_at IS NULL
                """);
        for (var row : pending) {
            long id = number(row, "id");
            try {
                Files.deleteIfExists(studio.exportFile(id, (String) row.get("format")));
                db.execute("UPDATE exports SET file_deleted_at=CURRENT_TIMESTAMP WHERE id=?", id);
            } catch (IOException failure) {
                System.err.println("回收导出文件 #" + id + " 失败，将重试。 " + failure.getMessage());
            }
        }
    }
}
