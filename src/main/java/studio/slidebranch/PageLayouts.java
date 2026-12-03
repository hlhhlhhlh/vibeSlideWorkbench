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
            var deck = db.one("SELECT master_layout_json FROM decks WHERE id=?", page.get("deck_id"));
            var adopted = db.rows("SELECT id,asset_id FROM image_nodes WHERE id=? AND deleted_at IS NULL AND cleared_at IS NULL",
                    page.get("selected_node_id"));
            return Map.of("layers", JsonParser.parseString(layout(page)), "edit_revision", number(page, "edit_revision"),
                    "use_master", number(page, "use_master") == 1,
                    "master_layers", JsonParser.parseString((String) deck.get("master_layout_json")),
                    "adopted", adopted.isEmpty() ? Map.of() : adopted.getFirst(), "access", access.nameForApi(),
                    "position", currentPosition(db, page));
        });
    }

    long save(Accounts.User user, long slide, long expectedRevision, JsonElement input, Boolean useMaster) throws Exception {
        String next = normalize(input, false).toString();
        return db.transaction(() -> {
            var page = studio.activeSlide(slide);
            accounts.projectAccess(user, number(page, "deck_id")).require(Accounts.Access.EDITOR);
            long revision = number(page, "edit_revision");
            if (revision != expectedRevision) {
                throw new Problem(409, "这一页已在别处更新。可重新打开布局查看最新内容。");
            }
            String previous = layout(page);
            boolean enabled = number(page, "use_master") == 1;
            boolean nextEnabled = useMaster == null ? enabled : useMaster;
            if (next.equals(previous) && nextEnabled == enabled) return revision;
            requireAvailableAssets(slide, next, previous);
            db.execute("UPDATE slides SET layout_json=?,use_master=? WHERE id=?", next, nextEnabled ? 1 : 0, slide);
            return revision + 1;
        });
    }

    Map<String, Object> image(Accounts.User user, long slide, long asset) throws Exception {
        return db.transaction(() -> {
            var page = studio.activeSlide(slide);
            accounts.projectAccess(user, number(page, "deck_id")).require(Accounts.Access.VIEWER);
            return referencedImage(layout(page), asset);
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

    Map<String, Object> referencedImage(String layout, long asset) throws SQLException {
        return db.one("""
                SELECT storage_key,mime_type FROM assets a WHERE a.id=? AND a.purged_at IS NULL
                    AND EXISTS (SELECT 1 FROM json_each(?) layer WHERE layer.value->>'assetId'=a.id)
                """, asset, layout);
    }

    void requireAvailableAssets(Long slide, String next, String previous) throws SQLException {
        if (!db.rows("""
                SELECT 1 FROM json_each(?) layer WHERE layer.value->>'type'='image' AND NOT EXISTS (
                    SELECT 1 FROM assets a WHERE a.id=layer.value->>'assetId' AND a.purged_at IS NULL AND (
                        EXISTS (SELECT 1 FROM json_each(?) old WHERE old.value->>'assetId'=a.id)
                        OR EXISTS (SELECT 1 FROM image_nodes n WHERE n.slide_id=? AND n.asset_id=a.id
                            AND n.deleted_at IS NULL AND n.cleared_at IS NULL)
                        OR EXISTS (SELECT 1 FROM library_items l WHERE l.asset_id=a.id AND l.deleted_at IS NULL)
                    )) LIMIT 1
                """, next, previous, slide).isEmpty()) {
            throw new Problem(409, "布局中的图片已不可用，请重新选择图片。");
        }
    }

    private static String layout(Map<String, Object> row) {
        return (String) row.get("layout_json");
    }

    static JsonArray normalize(JsonElement input, boolean master) {
        if (input == null || !input.isJsonArray() || input.getAsJsonArray().size() > MAX_LAYERS) {
            throw new Problem(400, "每页最多可放 24 个布局元素。");
        }
        var layers = new JsonArray();
        for (var layer : input.getAsJsonArray()) {
            if (!layer.isJsonObject()) throw invalidLayer();
            var normalized = normalizeLayer(layer.getAsJsonObject());
            if (normalized.has("background") && master) throw new Problem(400, "母版图层叠加在页面上，请使用普通图片。");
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
            case "text" -> {
                result.addProperty("text", text(source, "text", MAX_TEXT));
                result.addProperty("fontSize", integer(source, "fontSize", 12, 180));
                result.addProperty("color", color(source));
            }
            case "rect" -> result.addProperty("color", color(source));
            case "shape" -> shape(source, result);
            default -> throw invalidLayer();
        }
        return result;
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

    static String adoptedBackground(long asset) {
        var layers = new JsonArray();
        layers.add(fullPageImage(asset, true));
        return layers.toString();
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
