package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class LayoutRevision {
    private static final Set<String> GEOMETRY = Set.of("x", "y", "width", "height");
    private static final Set<String> TEXT = Set.of("text", "fontSize", "fontFamily", "color");

    private record Layer(JsonObject data, String prompt, Long reference) {}

    private LayoutRevision() {}

    static LayoutPlan parse(JsonArray current, JsonElement input) {
        if (input == null || !input.isJsonArray() || input.getAsJsonArray().size() > 48) throw invalid();
        var originals = new ArrayList<Layer>();
        for (var layer : current) originals.add(new Layer(layer.getAsJsonObject().deepCopy(), null, null));
        var changed = new HashSet<Integer>();
        var bottom = new ArrayList<Layer>();
        var top = new ArrayList<Layer>();
        for (var value : input.getAsJsonArray()) {
            if (!value.isJsonObject()) throw invalid();
            var edit = value.getAsJsonObject();
            if (edit.has("add")) {
                if (!Set.of("add", "bottom").containsAll(edit.keySet())) throw invalid();
                (flag(edit, "bottom") ? bottom : top).add(add(edit.get("add")));
            } else {
                update(originals, changed, edit);
            }
        }
        originals.removeIf(layer -> layer == null);
        bottom.addAll(originals);
        bottom.addAll(top);
        return plan(bottom);
    }

    private static void update(List<Layer> originals, Set<Integer> changed, JsonObject edit) {
        var number = edit.get("layer");
        if (!Set.of("layer", "set", "imagePrompt", "remove").containsAll(edit.keySet())
                || number == null || !number.isJsonPrimitive() || !number.getAsString().matches("[0-9]{1,2}")) throw invalid();
        int index = number.getAsInt();
        if (index >= originals.size() || !changed.add(index)) throw invalid();
        if (flag(edit, "remove")) {
            if (edit.has("set") || edit.has("imagePrompt")) throw invalid();
            originals.set(index, null);
            return;
        }
        var layer = originals.get(index).data();
        String type = layer.get("type").getAsString();
        if (edit.has("set")) patch(layer, type, edit.get("set"));
        if (edit.has("imagePrompt")) {
            if (!type.equals("image")) throw invalid();
            originals.set(index, new Layer(layer, LayoutPlan.picturePrompt(edit.get("imagePrompt")),
                    layer.get("assetId").getAsLong()));
        }
    }

    private static void patch(JsonObject layer, String type, JsonElement changes) {
        if (!changes.isJsonObject()) throw invalid();
        var allowed = switch (type) {
            case "text" -> TEXT;
            case "image" -> Set.of("background");
            case "rect", "shape" -> Set.of("color");
            default -> throw invalid();
        };
        boolean moved = false;
        for (var entry : changes.getAsJsonObject().entrySet()) {
            String key = entry.getKey();
            var value = entry.getValue();
            if (!GEOMETRY.contains(key) && !allowed.contains(key)) throw invalid();
            if (value.equals(layer.get(key))) continue;
            if (key.equals("text")) layer.remove("runs");
            moved |= GEOMETRY.contains(key);
            layer.add(key, value);
        }
        if (moved && type.equals("image") && !changes.getAsJsonObject().has("background")) layer.remove("background");
    }

    private static Layer add(JsonElement value) {
        if (!value.isJsonObject()) throw invalid();
        var layer = value.getAsJsonObject().deepCopy();
        var type = layer.get("type");
        if (type == null || !type.isJsonPrimitive() || !type.getAsJsonPrimitive().isString()) throw invalid();
        return switch (type.getAsString()) {
            case "text", "rect" -> new Layer(layer, null, null);
            case "image" -> {
                layer.addProperty("assetId", 1);
                yield new Layer(layer, LayoutPlan.picturePrompt(layer.remove("prompt")), null);
            }
            default -> throw invalid();
        };
    }

    private static LayoutPlan plan(List<Layer> elements) {
        var layers = new JsonArray();
        var pictures = new ArrayList<LayoutPlan.Picture>();
        for (var element : elements) {
            if (element.prompt() != null) {
                if (pictures.size() >= LayoutPlan.MAX_PICTURES) throw invalid();
                pictures.add(new LayoutPlan.Picture(layers.size(), element.prompt(), element.reference()));
            }
            layers.add(element.data());
        }
        return new LayoutPlan(LayoutPlan.validate(layers), List.copyOf(pictures));
    }

    private static boolean flag(JsonObject object, String name) {
        var value = object.get(name);
        if (value == null) return false;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw invalid();
        return value.getAsBoolean();
    }

    private static Problem invalid() {
        return new Problem(502, "文本模型没有返回有效的整页修改，请调整提示词后重试。");
    }
}
