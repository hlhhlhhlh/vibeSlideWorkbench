package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import static studio.slidebranch.Database.number;

final class PageLayouts {
    static final String DEFAULT_FONT = "Microsoft YaHei";
    private static final Set<String> TEXT_FONTS = Set.of(
            DEFAULT_FONT, "SimSun", "KaiTi", "Arial", "Times New Roman");
    private static final int WIDTH = 1600;
    private static final int HEIGHT = 900;
    private static final int MIN_SIZE = 24;
    private static final int MAX_LAYERS = 24;
    private static final int MAX_TEXT = 360;
    private static final Set<String> SHAPES = Set.of("rect", "rounded", "ellipse", "triangle", "diamond", "line", "arrow");
    private static final Set<String> DIRECTIONS = Set.of("right", "left", "up", "down");

    private final Studio studio;
    private final Database db;
    private final Accounts accounts;

    PageLayouts(Studio studio, Accounts accounts) {
        this.studio = studio;
        db = studio.db;
        this.accounts = accounts;
    }

    Map<String, Object> read(Accounts.User user, long slide) throws Exception {
        return db.transaction(() -> {
            var page = studio.activeSlide(slide);
            var access = accounts.projectAccess(user, number(page, "deck_id"));
            return Map.of("layers", JsonParser.parseString(layout(page)), "edit_revision", number(page, "edit_revision"),
                    "master_layers", legacyMaster(page), "access", access.nameForApi(),
                    "position", currentPosition(db, page));
        });
    }

    JsonArray legacyMaster(Map<String, Object> page) throws SQLException {
        String saved = number(page, "use_master") == 0 ? "[]" : (String) db.one(
                "SELECT master_layout_json FROM decks WHERE id=?", page.get("deck_id")).get("master_layout_json");
        return JsonParser.parseString(saved).getAsJsonArray();
    }

    long save(Accounts.User user, long slide, long expectedRevision, JsonElement input) throws Exception {
        String next = normalize(input).toString();
        return db.transaction(() -> {
            var page = studio.activeSlide(slide);
            accounts.projectAccess(user, number(page, "deck_id")).require(Accounts.Access.EDITOR);
            long revision = number(page, "edit_revision");
            if (revision != expectedRevision) {
                throw new Problem(409, "这一页已在别处更新。可重新打开布局查看最新内容。");
            }
            String previous = layout(page);
            if (next.equals(previous)) return revision;
            requireAvailableAssets(slide, next, previous);
            db.execute("""
                    UPDATE slides SET layout_json=?, selected_node_id=CASE
                        WHEN ?='[]' OR EXISTS (
                            SELECT 1 FROM image_nodes n, json_each(?) layer
                            WHERE n.id=selected_node_id AND layer.value->>'type'='image'
                                AND layer.value->>'assetId'=n.asset_id
                        ) THEN selected_node_id ELSE NULL END
                    WHERE id=?
                    """, next, next, next, slide);
            return revision + 1;
        });
    }

    Map<String, Object> image(Accounts.User user, long slide, long asset) throws Exception {
        return db.transaction(() -> {
            var page = studio.activeSlide(slide);
            accounts.projectAccess(user, number(page, "deck_id")).require(Accounts.Access.VIEWER);
            return db.one("""
                    SELECT storage_key,mime_type FROM assets a WHERE a.id=? AND a.purged_at IS NULL AND (
                        EXISTS (SELECT 1 FROM json_each(?) layer WHERE layer.value->>'assetId'=a.id)
                        OR EXISTS (SELECT 1 FROM slide_layout_option_assets o WHERE o.slide_id=? AND o.asset_id=a.id)
                    )
                    """, asset, layout(page), slide);
        });
    }

    Map<String, Object> versionImage(Accounts.User user, long deck, long version, long slide, long asset)
            throws Exception {
        return db.transaction(() -> {
            accounts.projectAccess(user, deck).require(Accounts.Access.VIEWER);
            var page = db.one("""
                    SELECT p.layout_json FROM deck_version_slides p JOIN deck_versions v ON v.id=p.version_id
                    JOIN decks d ON d.id=v.deck_id WHERE d.id=? AND d.deleted_at IS NULL
                        AND p.version_id=? AND p.source_slide_id=?
                    """, deck, version, slide);
            return referencedImage(layout(page), asset);
        });
    }

    Map<String, Object> legacyMasterImage(Accounts.User user, long deck, Long version, long asset) throws Exception {
        return db.transaction(() -> {
            accounts.projectAccess(user, deck).require(Accounts.Access.VIEWER);
            var live = db.one("SELECT master_layout_json FROM decks WHERE id=? AND deleted_at IS NULL", deck);
            var row = version == null ? live : db.one(
                    "SELECT master_layout_json FROM deck_versions WHERE id=? AND deck_id=?", version, deck);
            return referencedImage((String) row.get("master_layout_json"), asset);
        });
    }

    private Map<String, Object> referencedImage(String layout, long asset) throws SQLException {
        return db.one("""
                SELECT storage_key,mime_type FROM assets a WHERE a.id=? AND a.purged_at IS NULL
                    AND EXISTS (SELECT 1 FROM json_each(?) layer WHERE layer.value->>'assetId'=a.id)
                """, asset, layout);
    }

    void requireAvailableAssets(long slide, String next, String previous) throws SQLException {
        if (!db.rows("""
                SELECT 1 FROM json_each(?) layer WHERE layer.value->>'type'='image' AND NOT EXISTS (
                    SELECT 1 FROM assets a WHERE a.id=layer.value->>'assetId' AND a.purged_at IS NULL AND (
                        EXISTS (SELECT 1 FROM json_each(?) old WHERE old.value->>'assetId'=a.id)
                        OR EXISTS (SELECT 1 FROM slide_layout_option_assets o WHERE o.slide_id=? AND o.asset_id=a.id)
                        OR EXISTS (SELECT 1 FROM image_nodes n WHERE n.slide_id=? AND n.asset_id=a.id
                            AND n.deleted_at IS NULL AND n.cleared_at IS NULL)
                        OR EXISTS (SELECT 1 FROM library_items l WHERE l.asset_id=a.id AND l.deleted_at IS NULL)
                    )) LIMIT 1
                """, next, previous, slide, slide).isEmpty()) {
            throw new Problem(409, "布局中的图片已不可用，请重新选择图片。");
        }
    }

    private static String layout(Map<String, Object> row) {
        return (String) row.get("layout_json");
    }

    static JsonArray normalize(JsonElement input) {
        if (input == null || !input.isJsonArray() || input.getAsJsonArray().size() > MAX_LAYERS) {
            throw new Problem(400, "每页最多可放 24 个布局元素。");
        }
        var layers = new JsonArray();
        for (var layer : input.getAsJsonArray()) {
            if (!layer.isJsonObject()) throw invalidLayer();
            var normalized = normalizeLayer(layer.getAsJsonObject());
            if (normalized.has("background") && !layers.isEmpty()) {
                throw new Problem(400, "底图只可放在最底层。");
            }
            layers.add(normalized);
        }
        return layers;
    }

    private static JsonObject normalizeLayer(JsonObject source) {
        String type = text(source, "type", 5);
        var result = new JsonObject();
        result.addProperty("type", type);
        long x = integer(source, "x", 0, WIDTH - MIN_SIZE);
        long y = integer(source, "y", 0, HEIGHT - MIN_SIZE);
        result.addProperty("x", x);
        result.addProperty("y", y);
        result.addProperty("width", integer(source, "width", MIN_SIZE, WIDTH - x));
        result.addProperty("height", integer(source, "height", MIN_SIZE, HEIGHT - y));
        switch (type) {
            case "image" -> {
                result.addProperty("assetId", integer(source, "assetId", 1, Long.MAX_VALUE));
                if (background(source)) {
                    if (x != 0 || y != 0 || result.get("width").getAsInt() != WIDTH
                            || result.get("height").getAsInt() != HEIGHT) {
                        throw new Problem(400, "底图须铺满整个页面。");
                    }
                    result.addProperty("background", true);
                }
            }
            case "text" -> normalizeText(source, result);
            case "rect" -> result.addProperty("color", color(source));
            case "shape" -> shape(source, result);
            default -> throw invalidLayer();
        }
        return result;
    }

    private static void normalizeText(JsonObject source, JsonObject result) {
        String content = text(source, "text", MAX_TEXT);
        result.addProperty("text", content);
        writeTextStyle(source, result);
        if (!source.has("runs")) return;
        var input = source.get("runs");
        if (!input.isJsonArray() || input.getAsJsonArray().size() > content.length()) throw invalidLayer();
        var runs = new JsonArray();
        int previousEnd = 0;
        for (var item : input.getAsJsonArray()) {
            if (!item.isJsonObject()) throw invalidLayer();
            var value = item.getAsJsonObject();
            int start = (int) integer(value, "start", previousEnd, content.length() - 1);
            int end = (int) integer(value, "end", start + 1, content.length());
            if (!characterBoundary(content, start) || !characterBoundary(content, end)) throw invalidLayer();
            var run = new JsonObject();
            run.addProperty("start", start);
            run.addProperty("end", end);
            writeTextStyle(value, run);
            if (!run.has("fontFamily") && result.has("fontFamily")) run.add("fontFamily", result.get("fontFamily"));
            runs.add(run);
            previousEnd = end;
        }
        if (!runs.isEmpty()) result.add("runs", runs);
    }

    private static boolean characterBoundary(String content, int offset) {
        return offset == 0 || offset == content.length()
                || !Character.isSurrogatePair(content.charAt(offset - 1), content.charAt(offset));
    }

    private static void writeTextStyle(JsonObject source, JsonObject target) {
        target.addProperty("fontSize", integer(source, "fontSize", 12, 180));
        target.addProperty("color", color(source));
        if (source.has("fontFamily")) {
            String font = text(source, "fontFamily", 32);
            if (!TEXT_FONTS.contains(font)) throw invalidLayer();
            target.addProperty("fontFamily", font);
        }
    }

    private static void shape(JsonObject source, JsonObject result) {
        String kind = text(source, "shape", 10);
        if (!SHAPES.contains(kind)) throw invalidLayer();
        result.addProperty("shape", kind);
        result.addProperty("color", color(source));
        result.addProperty("stroke", color(source, "stroke"));
        boolean linear = kind.equals("line") || kind.equals("arrow");
        result.addProperty("strokeWidth", integer(source, "strokeWidth", linear ? 1 : 0, 24));
        if (linear) {
            String direction = source.has("direction") ? text(source, "direction", 5) : "right";
            if (!DIRECTIONS.contains(direction)) throw invalidLayer();
            result.addProperty("direction", direction);
        }
    }

    static JsonObject fullPageImage(long asset, boolean cover) {
        var layer = new JsonObject();
        layer.addProperty("type", "image");
        layer.addProperty("x", 0);
        layer.addProperty("y", 0);
        layer.addProperty("width", WIDTH);
        layer.addProperty("height", HEIGHT);
        layer.addProperty("assetId", asset);
        if (cover) layer.addProperty("background", true);
        return layer;
    }

    static long currentPosition(Database db, Map<String, Object> page) throws SQLException {
        var rank = db.one("""
                SELECT COUNT(*) AS position FROM slides WHERE deck_id=? AND deleted_at IS NULL AND position<=?
                """, page.get("deck_id"), page.get("position"));
        return number(rank, "position");
    }

    private static boolean background(JsonObject source) {
        var value = source.get("background");
        if (value == null) return false;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw invalidLayer();
        return value.getAsBoolean();
    }

    private static String color(JsonObject source) {
        return color(source, "color");
    }

    private static String color(JsonObject source, String name) {
        String value = text(source, name, 7);
        if (!value.matches("#[0-9a-fA-F]{6}")) throw invalidLayer();
        return value.toLowerCase(java.util.Locale.ROOT);
    }

    private static long integer(JsonObject item, String name, long min, long max) {
        var value = item.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("[0-9]+")) throw invalidLayer();
        long number = Long.parseLong(value.getAsString());
        if (number < min || number > max) throw invalidLayer();
        return number;
    }

    private static String text(JsonObject item, String name, int max) {
        var value = item.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().length() > max) throw invalidLayer();
        return value.getAsString();
    }

    private static Problem invalidLayer() {
        return new Problem(400, "布局元素的数据无效，请检查内容或位置尺寸。");
    }
}
