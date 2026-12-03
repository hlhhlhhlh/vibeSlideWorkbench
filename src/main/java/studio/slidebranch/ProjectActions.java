package studio.slidebranch;

import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class ProjectActions {
    private final Studio studio;
    private final Database db;

    ProjectActions(Studio studio) {
        this.studio = studio;
        db = studio.db;
    }

    long importDeck(JsonObject input, Long owner) throws Exception {
        String title = text(input, "title", "", 100);
        String style = text(input, "style", "", 4000);
        if (title.isBlank() || !input.has("slides") || !input.get("slides").isJsonArray()
                || input.getAsJsonArray("slides").isEmpty()) {
            throw new Problem(400, "请提供 title 和非空的 slides 数组。");
        }
        return db.transaction(() -> {
            long deck = studio.createDeck(title, style, owner);
            int position = 0;
            for (var entry : input.getAsJsonArray("slides")) {
                position++;
                if (!entry.isJsonObject()) {
                    throw new Problem(400, "第 " + position + " 页须为对象。");
                }
                var page = entry.getAsJsonObject();
                try {
                    String type = text(page, "page_type", "内容", 20);
                    if (!List.of("封面", "内容", "章节", "总结").contains(type)) {
                        throw new Problem(400, "page_type 无效。");
                    }
                    db.insert("""
                            INSERT INTO slides(deck_id,position,title,page_type,required_text,content,local_style)
                            VALUES(?,?,?,?,?,?,?)
                            """, deck, position, text(page, "title", "", 100), type,
                            text(page, "required_text", "", 4000), text(page, "content", "", 4000),
                            text(page, "local_style", "", 4000));
                } catch (Problem error) {
                    throw new Problem(400, "第 " + position + " 页 " + error.getMessage());
                }
            }
            return deck;
        });
    }

    private static String text(JsonObject object, String name, String fallback, int limit) {
        if (!object.has(name)) {
            return fallback;
        }
        var value = object.get(name);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().length() > limit) {
            throw new Problem(400, name + " 须为不超过 " + limit + " 字符的文本。");
        }
        return value.getAsString().strip();
    }

    List<Long> generate(long slide, Long revision, Long parent, String instruction, int count, Long layoutRevision)
            throws Exception {
        if (layoutRevision != null && count != 1) throw new Problem(400, "生成多张修改图后，请选择一张应用到布局。");
        return db.transaction(() -> {
            var jobs = new ArrayList<Long>();
            for (int index = 0; index < count; index++) {
                jobs.add(studio.enqueue(slide, revision, parent, instruction, layoutRevision));
            }
            return jobs;
        });
    }

    List<Long> generateDeck(long deck, int count) throws Exception {
        return db.transaction(() -> {
            db.one("SELECT id FROM decks WHERE id=? AND deleted_at IS NULL", deck);
            var pages = db.rows("SELECT id FROM slides WHERE deck_id=? AND deleted_at IS NULL ORDER BY position", deck);
            if (pages.isEmpty()) {
                throw new Problem(409, "请先添加页面。");
            }
            var jobs = new ArrayList<Long>();
            for (var page : pages) {
                jobs.addAll(generate(number(page, "id"), null, null, "", count, null));
            }
            return jobs;
        });
    }

    Map<String, Object> storage(long deck) throws Exception {
        return db.transaction(() -> {
            long imageBytes = 0;
            for (var asset : db.rows("""
                    SELECT a.storage_key FROM assets a JOIN (
                        SELECT n.asset_id FROM image_nodes n JOIN slides s ON s.id=n.slide_id WHERE s.deck_id=?
                            AND (n.cleared_at IS NULL OR EXISTS (SELECT 1 FROM export_items i WHERE i.node_id=n.id))
                        UNION
                        SELECT s.asset_id FROM deck_version_slides s JOIN deck_versions v ON v.id=s.version_id
                        WHERE v.deck_id=? AND s.asset_id IS NOT NULL
                        UNION
                        SELECT layer.value->>'assetId' FROM slides s, json_each(s.layout_json) layer
                        WHERE s.deck_id=? AND s.purged_at IS NULL AND layer.value->>'type'='image'
                        UNION
                        SELECT asset_id FROM slide_layout_option_assets WHERE deck_id=?
                        UNION
                        SELECT layer.value->>'assetId' FROM deck_versions v JOIN deck_version_slides p ON p.version_id=v.id,
                            json_each(p.layout_json) layer WHERE v.deck_id=? AND layer.value->>'type'='image'
                        UNION
                        SELECT layer.value->>'assetId' FROM decks d, json_each(d.master_layout_json) layer
                        WHERE d.id=? AND layer.value->>'type'='image'
                        UNION
                        SELECT layer.value->>'assetId' FROM deck_versions v, json_each(v.master_layout_json) layer
                        WHERE v.deck_id=? AND layer.value->>'type'='image'
                    ) used ON used.asset_id=a.id WHERE a.purged_at IS NULL
                    """, deck, deck, deck, deck, deck, deck, deck)) {
                var path = studio.assets.resolve((String) asset.get("storage_key"));
                if (Files.isRegularFile(path)) {
                    imageBytes += Files.size(path);
                }
            }
            long exportBytes = 0;
            for (var export : db.rows("SELECT id,format FROM exports WHERE deck_id=?", deck)) {
                var path = studio.exportFile(number(export, "id"), (String) export.get("format"));
                if (Files.isRegularFile(path)) {
                    exportBytes += Files.size(path);
                }
            }
            return Map.of("image_bytes", imageBytes, "export_bytes", exportBytes, "total_bytes", imageBytes + exportBytes);
        });
    }

}
