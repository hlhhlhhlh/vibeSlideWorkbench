package studio.slidebranch;

import java.io.IOException;
import java.nio.file.Files;
import java.sql.SQLException;
import static studio.slidebranch.Database.number;

final class TrashCleanup {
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
                    AND NOT EXISTS (SELECT 1 FROM generation_jobs j
                        WHERE j.source_node_id=n.id AND j.status IN ('queued','running'))
                """, node) == 0) {
            throw new Problem(409, "这张图片还有未完成的任务，请稍后再操作。");
        }
    }

    void finalizePurges() throws SQLException {
        db.execute("""
                UPDATE slides AS s SET purged_at=CURRENT_TIMESTAMP, deleted_at=COALESCE(s.deleted_at,CURRENT_TIMESTAMP),
                    layout_options_json='[]'
                WHERE s.purged_at IS NULL AND EXISTS (SELECT 1 FROM decks d WHERE d.id=s.deck_id AND d.purged_at IS NOT NULL)
                """);
        db.execute("""
                UPDATE image_nodes AS n SET cleared_at=CURRENT_TIMESTAMP
                WHERE n.cleared_at IS NULL AND EXISTS (SELECT 1 FROM slides s WHERE s.id=n.slide_id AND s.purged_at IS NOT NULL)
                """);
        db.execute("""
                DELETE FROM export_items WHERE export_id IN (
                    SELECT e.id FROM exports e JOIN decks d ON d.id=e.deck_id WHERE d.purged_at IS NOT NULL)
                """);
        db.execute("DELETE FROM project_activity WHERE deck_id IN (SELECT id FROM decks WHERE purged_at IS NOT NULL)");
        db.execute("""
                UPDATE exports SET layout_snapshot_json=NULL
                WHERE layout_snapshot_json IS NOT NULL AND deck_id IN (SELECT id FROM decks WHERE purged_at IS NOT NULL)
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
                    AND NOT EXISTS (SELECT 1 FROM generation_jobs j JOIN slides s ON s.id=j.slide_id
                        WHERE s.deck_id=d.id AND j.status IN ('queued','running'))
                """, id, id);
    }

    private int expireSlides(Long id) throws SQLException {
        return db.execute("""
                UPDATE slides AS s SET purged_at=CURRENT_TIMESTAMP, layout_options_json='[]'
                WHERE s.deleted_at IS NOT NULL AND s.purged_at IS NULL
                    AND ((? IS NULL AND s.purge_after<=CURRENT_TIMESTAMP) OR s.id=?)
                    AND EXISTS (SELECT 1 FROM decks d WHERE d.id=s.deck_id AND d.deleted_at IS NULL)
                    AND NOT EXISTS (SELECT 1 FROM generation_jobs j
                        WHERE j.slide_id=s.id AND j.status IN ('queued','running'))
                """, id, id);
    }

    private void expireCandidates() throws SQLException {
        db.execute("""
                UPDATE image_nodes AS n SET cleared_at=CURRENT_TIMESTAMP
                WHERE n.deleted_at IS NOT NULL AND n.cleared_at IS NULL
                    AND n.purge_after<=CURRENT_TIMESTAMP
                    AND EXISTS (SELECT 1 FROM slides s JOIN decks d ON d.id=s.deck_id
                        WHERE s.id=n.slide_id AND d.deleted_at IS NULL AND s.deleted_at IS NULL)
                    AND NOT EXISTS (SELECT 1 FROM generation_jobs j
                        WHERE j.source_node_id=n.id AND j.status IN ('queued','running'))
                """);
    }

    void markUnreferencedImages() throws SQLException {
        db.execute("""
                UPDATE assets AS a SET purged_at=CURRENT_TIMESTAMP, file_deleted_at=NULL
                WHERE a.purged_at IS NULL
                    AND EXISTS (SELECT 1 FROM image_nodes n WHERE n.asset_id=a.id AND n.cleared_at IS NOT NULL)
                    AND NOT EXISTS (SELECT 1 FROM image_nodes n WHERE n.asset_id=a.id AND n.cleared_at IS NULL)
                    AND NOT EXISTS (SELECT 1 FROM library_items l WHERE l.asset_id=a.id AND l.deleted_at IS NULL)
                    AND NOT EXISTS (SELECT 1 FROM image_nodes n JOIN export_items i ON i.node_id=n.id
                        WHERE n.asset_id=a.id)
                    AND NOT EXISTS (SELECT 1 FROM deck_version_slides v WHERE v.asset_id=a.id)
                    AND NOT EXISTS (SELECT 1 FROM slides s, json_each(s.layout_json) layer
                        WHERE s.purged_at IS NULL AND layer.value->>'assetId'=a.id)
                    AND NOT EXISTS (SELECT 1 FROM slide_layout_option_assets o WHERE o.asset_id=a.id)
                    AND NOT EXISTS (SELECT 1 FROM deck_version_slides v, json_each(v.layout_json) layer
                        WHERE layer.value->>'assetId'=a.id)
                    AND NOT EXISTS (SELECT 1 FROM decks d, json_each(d.master_layout_json) layer
                        WHERE d.purged_at IS NULL AND layer.value->>'assetId'=a.id)
                    AND NOT EXISTS (SELECT 1 FROM deck_versions v, json_each(v.master_layout_json) layer
                        WHERE layer.value->>'assetId'=a.id)
                    AND NOT EXISTS (SELECT 1 FROM exports e, json_each(e.layout_snapshot_json) p, json_each(p.value) layer
                        WHERE e.status IN ('queued','running') AND layer.value->>'assetId'=a.id)
                    AND NOT EXISTS (SELECT 1 FROM image_nodes n JOIN generation_jobs j ON j.source_node_id=n.id
                        WHERE n.asset_id=a.id AND j.status IN ('queued','running'))
                """);
    }

    private void removeImageFiles() throws Exception {
        for (var row : db.rows("SELECT id FROM assets WHERE purged_at IS NOT NULL AND file_deleted_at IS NULL")) {
            long id = number(row, "id");
            try {
                db.transaction(() -> {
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
