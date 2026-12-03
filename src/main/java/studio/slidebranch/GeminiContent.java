package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;

final class GeminiContent {
    private GeminiContent() {}

    static JsonObject textRequest(String prompt) {
        var request = new JsonObject();
        var user = new JsonObject();
        user.addProperty("role", "user");
        var part = new JsonObject();
        part.addProperty("text", prompt);
        var parts = new JsonArray();
        parts.add(part);
        user.add("parts", parts);
        var contents = new JsonArray();
        contents.add(user);
        request.add("contents", contents);
        return request;
    }

    static String streamedText(InputStream stream) throws IOException {
        var reply = new StringBuilder();
        return ModelEvents.read(stream, event -> {
            if ("[DONE]".equals(event)) {
                throw new Problem(502, "Gemini 提前结束响应，请重试。");
            }
            var result = JsonParser.parseString(event).getAsJsonObject();
            var candidate = candidate(result);
            if (candidate == null) return null;
            appendText(reply, candidate);
            return finishedText(reply, candidate);
        });
    }

    static String text(JsonObject result) {
        var candidate = candidate(result);
        if (candidate == null) throw noContent();
        var value = new StringBuilder();
        appendText(value, candidate);
        String finished = finishedText(value, candidate);
        return finished == null ? value.toString() : finished;
    }

    private static JsonObject candidate(JsonObject response) {
        if (response.has("error") || (response.has("promptFeedback")
                && response.getAsJsonObject("promptFeedback").has("blockReason"))) throw noContent();
        var candidates = response.getAsJsonArray("candidates");
        return candidates == null || candidates.isEmpty() ? null : candidates.get(0).getAsJsonObject();
    }

    private static void appendText(StringBuilder output, JsonObject candidate) {
        var content = candidate.getAsJsonObject("content");
        if (content == null || !content.has("parts")) return;
        for (var item : content.getAsJsonArray("parts")) {
            var part = item.getAsJsonObject();
            if (part.has("text") && !(part.has("thought") && part.get("thought").getAsBoolean())) {
                output.append(part.get("text").getAsString());
            }
        }
    }

    private static String finishedText(StringBuilder reply, JsonObject candidate) {
        if (!candidate.has("finishReason")) return null;
        String reason = candidate.get("finishReason").getAsString();
        if (!"STOP".equals(reason)) throw noContent();
        return reply.toString();
    }

    private static Problem noContent() {
        return new Problem(502, "Gemini 未返回完整内容，请查看模型状态或缩短页面要求后重试。");
    }
}
