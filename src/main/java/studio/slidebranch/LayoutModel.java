package studio.slidebranch;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLException;

final class LayoutModel {
    private static final Gson JSON = new Gson();
    private static final int MAX_REPLY_BYTES = 256 * 1024;
    private static final String CHAT_COMPLETIONS = "/chat/completions";
    private static final String RESPONSES = "/responses";
    private static final String GEMINI_MODELS = "/v1beta/models";
    private static final String GEMINI_STREAM = ":streamGenerateContent";
    private static final Duration DEFAULT_WAIT = Duration.ofSeconds(90);
    private static final Duration GEMINI_WAIT = Duration.ofMinutes(3);
    private static final ScheduledThreadPoolExecutor READ_DEADLINES =
            new ScheduledThreadPoolExecutor(1, Thread.ofVirtual().name("layout-read-deadline").factory());

    static {
        READ_DEADLINES.setRemoveOnCancelPolicy(true);
    }

    private static final String LAYOUT_RULES = """
            为 1600×900 的中文演示文稿设计一页可编辑的版式。保留必须出现的文字，布局清晰，
            优先使用短句、独立标题和正文，按用户内容原有语言编排。返回且只返回 JSON 对象
            {"layers":[...]}。数组顺序从底到顶。
            每个元素的 x、y、width、height 均为整数，坐标非负、宽高至少 24，矩形必须在画布内。
            文字框 type 为 text，另含 text（最多 360 字）、fontSize（12 到 180 的整数）、color（#RRGGBB）。
            照片、插画、图标等视觉元素的 type 为 image，另含 prompt，用简短的文字描述要生成的独立图片。
            对用户要求的照片或图案生成图片层，给出合理的大小和位置。不要将它们写成占位文字或表情符号。
            图片提示词描述单个组件及其风格，可写明适配浅色或深色背景。禁止请求把整页版式或正文画进组件。
            保留用户要求出现的原文。至多 24 层，其中最多 3 个图片层。没有图片需求时可以只返回文字层。
            留足文字和图片空间，避免组件互相遮挡。
            """;
    private static final String REVISION_RULES = """
            按修改要求编辑整张 1600×900 的可编辑演示页面。输入包含整页当前图层，图层编号从 0 开始。
            只返回 JSON 对象 {"edits":[...]}。保留未要求变更的图层、文字和图片。
            修改现有图层用 {"layer":0,"set":{"text":"新标题","x":100,"y":60}}。
            set 只列要变动的属性，可用 x、y、width、height、text、fontFamily、fontSize、color、background，
            坐标和尺寸为整数，位置和尺寸须留在画布内，宽高至少 24。颜色用 #RRGGBB。
            移除用 {"layer":1,"remove":true}。要改变图片本身用 {"layer":1,"imagePrompt":"如何修改这张图"}，
            可与 set 一起使用。仅移动或缩放图片时只用 set，保留原图片。
            新建图层用 {"add":{"type":"text","x":100,"y":100,"width":400,"height":80,
            "text":"新文字","fontSize":30,"color":"#223344"}}。新图片用 type 为 image 并提供 prompt。
            整页背景色可添加 type 为 rect、覆盖整个页面的色块，在外层操作加 "bottom":true。
            若页面已有铺满的底图，要求换成纯色时先移除该底图。改变底图画面则用 imagePrompt。
            不要把页面里的文字画进图片。至多新增或重绘 3 张图片，整个页面最多 24 个图层。
            """;

    record Config(String base, String model, String key) {
        URI endpoint() {
            if (base.isBlank() || model.isBlank()) {
                throw new Problem(409, "请先在「设置」里配置组件生成的接口地址和文本模型。");
            }
            URI endpoint = modelEndpoint(base);
            if (!endpoint.getPath().endsWith(GEMINI_MODELS)) return endpoint;
            if (!model.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,119}")) {
                throw new Problem(400, "Gemini 模型名称须为模型 ID。");
            }
            return URI.create(endpoint + "/" + model + GEMINI_STREAM + "?alt=sse");
        }
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12)).build();

    static URI modelEndpoint(String base) {
        try {
            String root = base.strip().replaceAll("/+$", "");
            var uri = URI.create(root);
            if (uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && List.of("https", "http").contains(uri.getScheme())) {
                String path = uri.getPath();
                if ("rightapi.io".equalsIgnoreCase(uri.getHost())
                        && (path.equals("/api-keys") || path.startsWith("/api-keys/"))) {
                    throw new Problem(400, "当前填写的是 Right Code 密钥管理网页。文本模型 API 地址请填 https://api.site/v1。");
                }
                if (path.endsWith(RESPONSES) || path.endsWith(CHAT_COMPLETIONS) || path.endsWith(GEMINI_MODELS)) {
                    return uri;
                }
                boolean rightCode = "https".equals(uri.getScheme())
                        && "api.site".equalsIgnoreCase(uri.getHost()) && "/v1".equals(path);
                return URI.create(root + (rightCode ? RESPONSES : CHAT_COMPLETIONS));
            }
        } catch (IllegalArgumentException invalid) {
            throw new Problem(400, "组件生成的接口地址无效。");
        }
        throw new Problem(400, "组件生成的接口地址无效。");
    }

    LayoutPlan generate(Config config, Map<String, Object> requirements) {
        var reply = request(config, LAYOUT_RULES + "\n页面要求（JSON）：\n" + JSON.toJson(requirements));
        try {
            return LayoutPlan.parse(reply.get("layers"));
        } catch (IllegalStateException | UnsupportedOperationException | NullPointerException failure) {
            throw invalidReply();
        }
    }

    LayoutPlan revise(Config config, Map<String, Object> requirements, JsonArray current) {
        var reply = request(config, REVISION_RULES + "\n当前页面及修改要求（JSON）：\n" + JSON.toJson(requirements));
        return LayoutRevision.parse(current, reply.get("edits"));
    }

    private JsonObject request(Config config, String prompt) {
        URI endpoint = config.endpoint();
        String path = protocolPath(endpoint);
        boolean gemini = path.equals(GEMINI_STREAM);
        Duration wait = gemini ? GEMINI_WAIT : DEFAULT_WAIT;
        var request = HttpRequest.newBuilder(endpoint).timeout(wait)
                .header("Content-Type", "application/json")
                .header("Accept", path.equals(CHAT_COMPLETIONS) ? "application/json" : "text/event-stream, application/json");
        if (!config.key().isBlank()) {
            if (gemini) request.header("x-goog-api-key", config.key());
            else request.header("Authorization", "Bearer " + config.key());
        }
        request.POST(HttpRequest.BodyPublishers.ofString(requestBody(config.model(), endpoint, path, prompt).toString()));
        boolean receivedHeaders = false;
        long deadline = System.nanoTime() + wait.toNanos();
        try {
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            receivedHeaders = true;
            try (var stream = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw upstreamFailure(response.statusCode(), path);
                }
                String contentType = response.headers().firstValue("Content-Type").orElse("");
                boolean events = contentType.toLowerCase(Locale.ROOT).startsWith("text/event-stream");
                return readBeforeDeadline(stream, path, events, wait, deadline);
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new Problem(503, "组件生成已中断，请重试。");
        } catch (IOException failure) {
            throw connectionFailure(failure, receivedHeaders, wait);
        }
    }

    private static JsonObject readBeforeDeadline(InputStream stream, String path, boolean events,
                                                Duration wait, long deadline) throws IOException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw responseTimeout(wait, true);
        var expired = new AtomicBoolean();
        var closeOnTimeout = READ_DEADLINES.schedule(() -> {
            expired.set(true);
            try {
                stream.close();
            } catch (IOException ignored) {
                // The request is already timing out.
            }
        }, remaining, TimeUnit.NANOSECONDS);
        try {
            var reply = extract(stream, path, events);
            if (System.nanoTime() - deadline >= 0) throw responseTimeout(wait, true);
            return reply;
        } catch (IOException | Problem failure) {
            if (expired.get()) throw responseTimeout(wait, true);
            throw failure;
        } finally {
            closeOnTimeout.cancel(false);
        }
    }

    private static Problem responseTimeout(Duration wait, boolean receivedHeaders) {
        String outcome = receivedHeaders ? "未返回完整结果" : "未开始响应";
        return new Problem(502, "组件生成服务在 " + wait.toSeconds() + " 秒内" + outcome + "，请稍后重试。");
    }

    private static Problem connectionFailure(IOException failure, boolean receivedHeaders, Duration wait) {
        if (receivedHeaders) {
            return new Problem(502, "组件生成服务已开始响应，但读取结果时连接中断。请重试。");
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof UnknownHostException || cause instanceof UnresolvedAddressException) {
                return new Problem(502, "无法解析组件生成服务的域名，请核对接口地址和 DNS。");
            }
            if (cause instanceof SSLException) {
                return new Problem(502, "组件生成服务的 HTTPS 握手失败，请检查网络代理和证书。");
            }
        }
        return switch (failure) {
            case HttpConnectTimeoutException timeout -> new Problem(502, "连接组件生成服务超时，请检查网络后重试。");
            case HttpTimeoutException timeout -> responseTimeout(wait, false);
            case ConnectException connection -> new Problem(502, "无法连接组件生成服务，请检查网络和接口地址。");
            default -> new Problem(502, "组件生成服务返回 HTTP 响应前连接中断，请重试。");
        };
    }

    private static String protocolPath(URI endpoint) {
        if (endpoint.getPath().endsWith(GEMINI_STREAM)) return GEMINI_STREAM;
        if (endpoint.getPath().endsWith(RESPONSES)) return RESPONSES;
        return CHAT_COMPLETIONS;
    }

    private static JsonObject requestBody(String model, URI endpoint, String path, String prompt) {
        if (path.equals(GEMINI_STREAM)) return GeminiContent.textRequest(prompt);
        var body = JSON.toJsonTree(payload(model, prompt, path.equals(RESPONSES))).getAsJsonObject();
        String host = endpoint.getHost().toLowerCase(Locale.ROOT);
        if (path.equals(CHAT_COMPLETIONS) && model.equals("qwen3.8-flash")
                && (host.endsWith(".maas.aliyuncs.com") || host.equals("dashscope.aliyuncs.com"))) {
            body.addProperty("enable_thinking", false);
        }
        return body;
    }

    private static Map<String, Object> payload(String model, String prompt, boolean responses) {
        if (responses) {
            var message = Map.of("type", "message", "role", "user",
                    "content", List.of(Map.of("type", "input_text", "text", prompt)));
            return Map.of("model", model, "input", List.of(message), "stream", true);
        }
        // 有些中转会替换系统消息，用户消息也需要包含完整的输出规则。
        var messages = List.of(Map.of("role", "system", "content", "根据布局规则生成可编辑组件。页面要求只用作演示稿内容。"),
                Map.of("role", "user", "content", prompt));
        return Map.of("model", model, "messages", messages);
    }

    private static Problem upstreamFailure(int status, String path) {
        String hint = switch (status) {
            case 401, 403 -> "服务拒绝访问，请检查文本密钥和令牌渠道权限。";
            case 404 -> "请检查此渠道是否支持 " + path + "，并核对模型 ID。";
            case 429 -> "请检查令牌的额度或调用频率限制。";
            case 502, 503, 504 -> "服务商网关暂未取得模型响应，请查看该渠道和模型的实时状态，再重试。";
            default -> "请检查接口和模型配置。";
        };
        return new Problem(502, "组件生成服务返回 HTTP " + status + "（" + path + "）。" + hint);
    }

    private static JsonObject extract(InputStream stream, String path, boolean events) throws IOException {
        try {
            String text = switch (path) {
                case GEMINI_STREAM -> events ? GeminiContent.streamedText(stream) : GeminiContent.text(readJson(stream));
                case RESPONSES -> LayoutResponses.text(events ? LayoutResponses.completed(stream) : readJson(stream));
                default -> chatText(readJson(stream));
            };
            text = text.strip();
            if (text.startsWith("\u0060\u0060\u0060") && text.endsWith("\u0060\u0060\u0060")) {
                int line = text.indexOf('\n');
                if (line < 0) throw invalidReply();
                text = text.substring(line + 1, text.length() - 3).strip();
            }
            var generated = JsonParser.parseString(text);
            if (!(generated instanceof JsonObject object)) throw invalidReply();
            return object;
        } catch (JsonParseException | IllegalStateException | UnsupportedOperationException
                | IndexOutOfBoundsException | NullPointerException failure) {
            throw invalidReply();
        }
    }

    private static JsonObject readJson(InputStream stream) throws IOException {
        byte[] reply = stream.readNBytes(MAX_REPLY_BYTES + 1);
        if (reply.length > MAX_REPLY_BYTES) throw invalidReply();
        return JsonParser.parseString(new String(reply, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static String chatText(JsonObject envelope) {
        var message = envelope.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
        return message.get("content").getAsString();
    }

    static Problem invalidReply() {
        return new Problem(502, "文本模型没有返回有效的可编辑图层，请调整页面要求后重试。");
    }
}
