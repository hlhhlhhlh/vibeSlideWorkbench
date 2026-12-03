package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.util.ArrayList;
import java.util.List;

record LayoutPlan(JsonArray layers, List<Picture> pictures) {
    static final int MAX_PICTURES = 3;

    record Picture(int index, String prompt, Long referenceAsset) {}

    static LayoutPlan parse(JsonElement input) {
        if (input == null || !input.isJsonArray()) throw LayoutModel.invalidReply();
        var planned = input.getAsJsonArray().deepCopy();
        var pictures = new ArrayList<Picture>();
        for (int index = 0; index < planned.size(); index++) {
            var layer = planned.get(index).getAsJsonObject();
            switch (layer.get("type").getAsString()) {
                case "text" -> {}
                case "image" -> {
                    if (pictures.size() >= MAX_PICTURES) throw LayoutModel.invalidReply();
                    pictures.add(new Picture(index, picturePrompt(layer.get("prompt")), null));
                    layer.remove("background");
                    // Validate the geometry before enqueueing. Job results replace this ID before saving.
                    layer.addProperty("assetId", 1);
                }
                default -> throw LayoutModel.invalidReply();
            }
        }
        JsonArray normalized = validate(planned);
        if (pictures.isEmpty() && normalized.asList().stream()
                .allMatch(layer -> layer.getAsJsonObject().get("text").getAsString().isBlank())) {
            throw LayoutModel.invalidReply();
        }
        return new LayoutPlan(normalized, List.copyOf(pictures));
    }

    static String picturePrompt(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw LayoutModel.invalidReply();
        }
        String prompt = value.getAsString().strip();
        if (prompt.isEmpty() || prompt.length() > 1200) throw LayoutModel.invalidReply();
        return prompt;
    }

    static JsonArray validate(JsonArray layers) {
        try {
            return PageLayouts.normalize(layers);
        } catch (IllegalArgumentException | Problem invalid) {
            throw LayoutModel.invalidReply();
        }
    }

    JsonArray withAssets(List<Long> assetIds) {
        var resolved = layers.deepCopy();
        for (int i = 0; i < pictures.size(); i++) {
            resolved.get(pictures.get(i).index()).getAsJsonObject().addProperty("assetId", assetIds.get(i));
        }
        return resolved;
    }
}
