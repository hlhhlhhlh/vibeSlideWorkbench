package studio.slidebranch;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;

final class LayoutResponses {
    private LayoutResponses() {}

    static JsonObject completed(InputStream stream) throws IOException {
        return ModelEvents.read(stream, LayoutResponses::event);
    }

    private static JsonObject event(String data) {
        if ("[DONE]".equals(data)) {
            throw new Problem(502, "组件生成服务已结束，但没有返回完整结果。请重试。");
        }
        var event = JsonParser.parseString(data).getAsJsonObject();
        return switch (event.get("type").getAsString()) {
            case "response.completed" -> event.getAsJsonObject("response");
            case "response.failed", "error" -> throw generationFailed();
            case "response.incomplete" -> throw new Problem(502, "文本模型未完成生成，请缩短页面要求后重试。");
            default -> null;
        };
    }

    static String text(JsonObject response) {
        if (response.has("status") && !"completed".equals(response.get("status").getAsString())) {
            throw generationFailed();
        }
        var text = new StringBuilder();
        for (var item : response.getAsJsonArray("output")) {
            var output = item.getAsJsonObject();
            if (!"message".equals(output.get("type").getAsString())) continue;
            for (var part : output.getAsJsonArray("content")) {
                var content = part.getAsJsonObject();
                if ("output_text".equals(content.get("type").getAsString())) {
                    text.append(content.get("text").getAsString());
                }
            }
        }
        return text.toString();
    }

    private static Problem generationFailed() {
        return new Problem(502, "组件生成服务接收了请求，但模型生成失败。请查看该渠道的模型状态后重试。");
    }
}
