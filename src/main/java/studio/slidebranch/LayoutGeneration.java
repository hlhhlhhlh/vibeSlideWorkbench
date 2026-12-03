package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class LayoutGeneration {
    private static final Duration PICTURE_WAIT = Duration.ofMinutes(10);
    private final Studio studio;
    private final Accounts accounts;
    private final LayoutOptions options;
    private final LayoutModel model = new LayoutModel();

    LayoutGeneration(Studio studio, Accounts accounts, LayoutOptions options) {
        this.studio = studio;
        this.accounts = accounts;
        this.options = options;
    }

    Map<String, Object> generate(Accounts.User user, long slide, long expected) throws Exception {
        var input = studio.db.transaction(() -> input(user, slide, expected));
        var plan = model.generate(studio.settings.layoutModel(), input.prompt());
        var layers = renderPictures(user, slide, input.snapshot(), plan, null);
        return options.addGenerated(user, slide, expected, layers);
    }

    Map<String, Object> revise(Accounts.User user, long slide, long expected, String instruction) throws Exception {
        var input = studio.db.transaction(() -> revisionInput(user, slide, expected, instruction));
        var plan = model.revise(studio.settings.layoutModel(), input.prompt(), input.layers());
        var layers = renderPictures(user, slide, input.snapshot(), plan, expected);
        return options.addRevision(user, slide, expected, input.layers(), layers);
    }

    private JsonArray renderPictures(Accounts.User user, long slide, String snapshot, LayoutPlan plan, Long expected)
            throws Exception {
        if (plan.pictures().isEmpty()) return plan.layers();
        var jobs = studio.db.transaction(() -> {
            var page = studio.activeSlide(slide);
            requireEditor(user, page);
            if (expected != null && number(page, "edit_revision") != expected) {
                throw new Problem(409, "页面已在别处更新，请刷新后再修改。");
            }
            return studio.enqueueLayoutPictures(slide, snapshot, plan.pictures());
        });
        return plan.withAssets(awaitPictures(jobs));
    }

    private record Input(Map<String, Object> prompt, String snapshot) {}
    private record RevisionInput(Map<String, Object> prompt, String snapshot, JsonArray layers) {}

    private Input input(Accounts.User user, long slide, long expected) throws Exception {
        var page = currentPage(user, slide, expected);
        if (page.get("content").toString().isBlank() && page.get("required_text").toString().isBlank()) {
            throw new Problem(400, "先填写这页的内容或必含文字。");
        }
        return new Input(requirementsPrompt(page), Studio.snapshot(page));
    }

    private RevisionInput revisionInput(Accounts.User user, long slide, long expected, String instruction) throws Exception {
        var page = currentPage(user, slide, expected);
        var layers = revisionLayers(slide, page);
        var prompt = requirementsPrompt(page);
        prompt.put("instruction", instruction);
        prompt.put("current_layers", describeLayers(slide, layers));
        return new RevisionInput(prompt, Studio.snapshot(page), layers);
    }

    private JsonArray revisionLayers(long slide, Map<String, Object> page) throws SQLException {
        var layers = JsonParser.parseString((String) page.get("layout_json")).getAsJsonArray();
        if (!layers.isEmpty()) return layers;
        var pictures = studio.db.rows("""
                SELECT n.asset_id FROM slides s JOIN image_nodes n ON n.slide_id=s.id
                JOIN assets a ON a.id=n.asset_id AND a.purged_at IS NULL
                WHERE s.id=? AND n.deleted_at IS NULL AND n.cleared_at IS NULL
                ORDER BY (n.id=s.selected_node_id) IS TRUE DESC,n.id DESC LIMIT 1
                """, slide);
        if (pictures.isEmpty()) throw new Problem(409, "请先生成或上传页面，再修改整页。");
        layers.add(PageLayouts.fullPageImage(number(pictures.getFirst(), "asset_id"), true));
        return layers;
    }

    private JsonArray describeLayers(long slide, JsonArray layers) throws SQLException {
        var described = layers.deepCopy();
        for (int index = 0; index < described.size(); index++) {
            var layer = described.get(index).getAsJsonObject();
            layer.addProperty("layer", index);
            if ("image".equals(layer.get("type").getAsString())) describeImage(slide, layer);
        }
        return described;
    }

    private void describeImage(long slide, JsonObject layer) throws SQLException {
        long asset = layer.remove("assetId").getAsLong();
        var rows = studio.db.rows("""
                SELECT j.instruction FROM image_nodes n JOIN generation_jobs j ON j.id=n.job_id
                WHERE n.slide_id=? AND n.asset_id=? ORDER BY n.id DESC LIMIT 1
                """, slide, asset);
        if (!rows.isEmpty() && rows.getFirst().get("instruction") instanceof String text) {
            layer.addProperty("image_description", text.substring(0, Math.min(text.length(), 400)));
        }
    }

    private Map<String, Object> currentPage(Accounts.User user, long slide, long expected) throws Exception {
        var page = studio.requirements(slide, null);
        requireEditor(user, page);
        if (number(page, "edit_revision") != expected) throw new Problem(409, "页面已经更新，请刷新后再操作。");
        return page;
    }

    private static LinkedHashMap<String, Object> requirementsPrompt(Map<String, Object> page) {
        var prompt = new LinkedHashMap<String, Object>();
        for (String key : List.of("title", "page_type", "content", "required_text", "local_style")) {
            prompt.put(key, page.get(key));
        }
        prompt.put("project_style", page.get("style"));
        return prompt;
    }

    private void requireEditor(Accounts.User user, Map<String, Object> page) throws Exception {
        accounts.projectAccess(user, number(page, "deck_id")).require(Accounts.Access.EDITOR);
    }

    private List<Long> awaitPictures(List<Long> jobs) throws Exception {
        var ids = new JsonArray();
        jobs.forEach(ids::add);
        String input = ids.toString();
        long started = System.nanoTime();
        while (System.nanoTime() - started < PICTURE_WAIT.toNanos()) {
            var rows = studio.db.rows("""
                    SELECT j.status, j.error_message, n.asset_id FROM json_each(?) ids
                    JOIN generation_jobs j ON j.id=ids.value
                    LEFT JOIN image_nodes n ON n.job_id=j.id AND n.deleted_at IS NULL AND n.cleared_at IS NULL
                    ORDER BY ids.key
                    """, input);
            var assets = new ArrayList<Long>();
            for (var row : rows) {
                switch ((String) row.get("status")) {
                    case "failed" -> throw new Problem(502, "布局图片生成失败。" + row.get("error_message"));
                    case "succeeded" -> {
                        if (row.get("asset_id") == null) throw new Problem(409, "布局图片已被移除，请重新生成。");
                        assets.add(number(row, "asset_id"));
                    }
                }
            }
            if (assets.size() == jobs.size()) return assets;
            Thread.sleep(700);
        }
        throw new Problem(504, "等待布局图片超时。图片任务可能仍在运行，可以在本页的图片区查看进度。");
    }
}
