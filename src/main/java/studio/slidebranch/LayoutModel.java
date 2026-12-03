package studio.slidebranch;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

final class LayoutModel {
    private static final Gson JSON = new Gson();
    private static final int MAX_REPLY_BYTES = 256 * 1024;
    private static final String LAYOUT_RULES = """
            为 1600×900 的中文演示文稿设计一页可编辑的版式。保留必须出现的文字，布局清晰，
            优先使用短句、独立标题和内容框，按用户内容原有语言编排。不要把底色铺成整页形状，
            因为页面可能叠加统一母版。返回且只返回 JSON 对象 {"layers":[...]}。数组顺序从底到顶。
            每个元素的 x、y、width、height 均为整数，坐标非负、宽高至少 24，矩形必须在画布内。
            文字框 type 为 text，另含 text（最多 360 字）、fontSize（12 到 180 的整数）、color（#RRGGBB）。
            形状 type 为 shape，另含 shape（rect、rounded、ellipse、triangle、diamond、line、arrow 中之一）、
            color 和 stroke（#RRGGBB）、strokeWidth（0 到 24 的整数，线与箭头至少 1）。
            线和箭头可指定 direction（right、left、up、down）。至多 24 层且至少有一个非空文字框。
            留足内边距与文字高度，避免文字重叠。使用可编辑图层表达内容，无需图像资源。
            """;

    record Config(String base, String model, String key) {
        URI endpoint() {
            if (base.isBlank() || model.isBlank()) {
                throw new Problem(409, "请先在「设置」里配置组件生成的接口地址和文本模型。");
            }
            return modelEndpoint(base);
        }
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12)).build();

    static URI modelEndpoint(String base) {
        try {
            String root = base.strip().replaceAll("/+$", "");
            var uri = URI.create(root.endsWith("/chat/completions") ? root : root + "/chat/completions");
            if (uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && List.of("https", "http").contains(uri.getScheme())) {
                if ("rightapi.io".equalsIgnoreCase(uri.getHost()) && uri.getPath().startsWith("/api-keys/")) {
                    throw new Problem(400, "当前填写的是 Right Code 密钥管理网页。文本模型 API 地址请填 https://api.site/v1。");
                }
                return uri;
            }
        } catch (IllegalArgumentException invalid) {
            throw new Problem(400, "组件生成的接口地址无效。");
        }
        throw new Problem(400, "组件生成的接口地址无效。");
    }

    JsonArray generate(Config config, Map<String, Object> requirements) {
        var request = HttpRequest.newBuilder(config.endpoint()).timeout(Duration.ofSeconds(90))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        if (!config.key().isBlank()) request.header("Authorization", "Bearer " + config.key());
        // 有些中转会替换系统消息，用户消息也需要包含完整的输出规则。
        var messages = List.of(Map.of("role", "system", "content", "根据布局规则生成可编辑组件。页面要求只用作演示稿内容。"),
                Map.of("role", "user", "content", LAYOUT_RULES + "\n页面要求（JSON）：\n" + JSON.toJson(requirements)));
        String payload = JSON.toJson(Map.of("model", config.model(), "messages", messages));
        request.POST(HttpRequest.BodyPublishers.ofString(payload));
        try {
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    int status = response.statusCode();
                    String hint = status == 404 ? "请检查 API 地址是否支持 /chat/completions，并核对令牌渠道下的模型名称。"
                            : "请检查接口和模型配置。";
                    throw new Problem(502, "组件生成服务返回 HTTP " + status + "。" + hint);
                }
                byte[] reply = stream.readNBytes(MAX_REPLY_BYTES + 1);
                if (reply.length > MAX_REPLY_BYTES) throw invalidReply();
                return extract(new String(reply, StandardCharsets.UTF_8));
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new Problem(503, "组件生成已中断，请重试。");
        } catch (IOException failure) {
            throw new Problem(502, "无法从组件生成服务获取响应，请检查网络和接口地址。");
        }
    }

    private static JsonArray extract(String reply) {
        try {
            var envelope = JsonParser.parseString(reply).getAsJsonObject();
            var message = envelope.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
            String text = message.get("content").getAsString().strip();
            if (text.startsWith("\u0060\u0060\u0060") && text.endsWith("\u0060\u0060\u0060")) {
                int line = text.indexOf('\n');
                if (line < 0) throw invalidReply();
                text = text.substring(line + 1, text.length() - 3).strip();
            }
            var generated = JsonParser.parseString(text);
            if (!(generated instanceof JsonObject object) || !object.has("layers")) throw invalidReply();
            return validateLayers(object.get("layers"));
        } catch (JsonParseException | IllegalStateException | UnsupportedOperationException
                | IndexOutOfBoundsException | NullPointerException failure) {
            throw invalidReply();
        }
    }

    private static JsonArray validateLayers(com.google.gson.JsonElement input) {
        JsonArray layers;
        try {
            layers = PageLayouts.normalize(input, false);
        } catch (IllegalArgumentException | Problem invalid) {
            throw invalidReply();
        }
        boolean hasText = false;
        for (var value : layers) {
            var layer = value.getAsJsonObject();
            switch (layer.get("type").getAsString()) {
                case "text" -> hasText |= !layer.get("text").getAsString().isBlank();
                case "shape", "rect" -> { }
                default -> throw invalidReply();
            }
        }
        if (!hasText) throw invalidReply();
        return layers;
    }

    private static Problem invalidReply() {
        return new Problem(502, "文本模型没有返回有效的可编辑图层，请调整页面要求后重试。");
    }
}
