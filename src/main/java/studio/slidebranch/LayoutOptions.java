package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import static studio.slidebranch.Database.number;

final class LayoutOptions {
    private final Studio studio;
    private final Accounts accounts;
    private final PageLayouts layouts;

    LayoutOptions(Studio studio, Accounts accounts, PageLayouts layouts) {
        this.studio = studio;
        this.accounts = accounts;
        this.layouts = layouts;
    }

    Map<String, Object> read(Accounts.User user, long slide) throws Exception {
        return studio.db.transaction(() -> {
            var page = studio.activeSlide(slide);
            var access = accounts.projectAccess(user, number(page, "deck_id"));
            var current = JsonParser.parseString((String) page.get("layout_json"));
            var stored = options(page);
            var visible = new ArrayList<Map<String, Object>>();
            for (int index = stored.size() - 1; index >= 0; index--) {
                var option = stored.get(index).getAsJsonObject();
                visible.add(Map.of("id", option.get("id"), "layers", option.get("layers"),
                        "sequence", index + 1, "source", option.get("source"),
                        "created_at", option.get("created_at"),
                        "current", current.equals(option.get("layers"))));
            }
            return Map.of("options", visible, "access", access.nameForApi(),
                    "position", PageLayouts.currentPosition(studio.db, page),
                    "master_layers", layouts.legacyMaster(page),
                    "edit_revision", number(page, "edit_revision"));
        });
    }

    Map<String, Object> addGenerated(Accounts.User user, long slide, long expected, JsonArray result) throws Exception {
        return studio.db.transaction(() -> {
            var page = editableSlide(user, slide);
            long revision = number(page, "edit_revision");
            boolean applied = revision == expected && "[]".equals(page.get("layout_json"));
            layouts.requireAvailableAssets(slide, result.toString(), (String) page.get("layout_json"));
            String option = append(slide, result, "generated");
            if (applied) revision = layouts.save(user, slide, revision, result);
            return Map.of("id", option, "applied", applied, "edit_revision", revision);
        });
    }

    Map<String, Object> addRevision(Accounts.User user, long slide, long expected, JsonArray original, JsonArray result)
            throws Exception {
        if (result.equals(original)) throw new Problem(422, "模型没有改动这页，请说明希望修改的内容。");
        return studio.db.transaction(() -> {
            var page = editableSlide(user, slide);
            long revision = number(page, "edit_revision");
            String previous = (String) page.get("layout_json");
            layouts.requireAvailableAssets(slide, result.toString(), previous);
            boolean applied = revision == expected;
            if (applied) remember(slide, original, options(page));
            String option = append(slide, result, "revised");
            if (applied) revision = layouts.save(user, slide, revision, result);
            return Map.of("id", option, "applied", applied, "edit_revision", revision);
        });
    }

    long apply(Accounts.User user, long slide, long expected, String id) throws Exception {
        return studio.db.transaction(() -> {
            var page = editableSlide(user, slide);
            long revision = number(page, "edit_revision");
            if (revision != expected) throw new Problem(409, "页面已在别处更新，请重新打开布局方案后再应用。");
            var stored = options(page);
            var selected = stored.asList().stream().map(value -> value.getAsJsonObject())
                    .filter(option -> id.equals(option.get("id").getAsString()))
                    .findFirst().orElseThrow(() -> new Problem(404, "找不到这个布局方案。"));
            var current = JsonParser.parseString((String) page.get("layout_json")).getAsJsonArray();
            var next = selected.getAsJsonArray("layers");
            if (current.equals(next)) return revision;
            remember(slide, current, stored);
            return layouts.save(user, slide, revision, next);
        });
    }

    void adopt(Map<String, Object> page, Long candidate, Long expected) throws Exception {
        long slide = number(page, "id");
        long revision = number(page, "edit_revision");
        if (expected != null && expected != revision) throw new Problem(409, "页面已更新，请刷新后再采用图片。");
        var current = JsonParser.parseString((String) page.get("layout_json")).getAsJsonArray();
        if (candidate == null || current.isEmpty()) {
            studio.select(slide, candidate);
            return;
        }
        long asset = number(studio.db.one("""
                SELECT n.asset_id FROM image_nodes n JOIN assets a ON a.id=n.asset_id
                WHERE n.id=? AND n.slide_id=? AND n.deleted_at IS NULL AND n.cleared_at IS NULL AND a.purged_at IS NULL
                """, candidate, slide), "asset_id");
        var next = adoptedLayout(slide, revision, candidate, asset, current);
        if (!current.equals(next)) remember(slide, current, options(page));
        studio.db.execute("UPDATE slides SET layout_json=?,selected_node_id=? WHERE id=?",
                next.toString(), candidate, slide);
    }

    private JsonArray adoptedLayout(long slide, long revision, long candidate, long asset, JsonArray current)
            throws SQLException {
        Long source = studio.layoutImageEdits.sourceAsset(slide, revision, candidate);
        if (source == null) {
            var images = current.asList().stream().map(value -> value.getAsJsonObject())
                    .filter(layer -> "image".equals(layer.get("type").getAsString()))
                    .map(layer -> layer.get("assetId").getAsLong()).distinct().toList();
            if (images.size() == 1) source = images.getFirst();
        }
        if (source != null) return source == asset ? current : LayoutImageEdits.replace(current, source, asset);
        var wholePage = new JsonArray();
        wholePage.add(PageLayouts.fullPageImage(asset, true));
        return wholePage;
    }

    private void remember(long slide, JsonArray current, JsonArray stored) throws SQLException {
        if (!current.isEmpty() && stored.asList().stream()
                .noneMatch(value -> current.equals(value.getAsJsonObject().get("layers")))) {
            append(slide, current, "previous");
        }
    }

    private String append(long slide, JsonArray layers, String source) throws SQLException {
        String id = UUID.randomUUID().toString();
        var option = new JsonObject();
        option.addProperty("id", id);
        option.addProperty("source", source);
        option.addProperty("created_at", Instant.now().toString());
        option.add("layers", layers);
        studio.db.execute("""
                UPDATE slides SET layout_options_json=json_insert(layout_options_json, '$[#]', json(?)) WHERE id=?
                """, option.toString(), slide);
        return id;
    }

    private Map<String, Object> editableSlide(Accounts.User user, long slide) throws SQLException {
        var page = studio.activeSlide(slide);
        accounts.projectAccess(user, number(page, "deck_id")).require(Accounts.Access.EDITOR);
        return page;
    }

    private static JsonArray options(Map<String, Object> page) {
        return JsonParser.parseString((String) page.get("layout_options_json")).getAsJsonArray();
    }
}
