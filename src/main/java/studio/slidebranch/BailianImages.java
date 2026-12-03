package studio.slidebranch;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;

final class BailianImages {
    static final String PROVIDER = "bailian";
    private static final String API_PATH = "/compatible-mode/v1";
    private static final int MAX_REFERENCE_BYTES = 10 * 1024 * 1024;
    private final HttpClient client;
    private final URI endpoint;
    private final String key;

    BailianImages(HttpClient client, String workspace, String key) {
        this.client = client;
        this.endpoint = imageEndpoint(workspace);
        this.key = key;
    }

    boolean configuredFor(String model) {
        return endpoint != null && (model.equals("qwen-image-3.0") || model.equals("qwen-image-3.0-pro"));
    }

    private static URI imageEndpoint(String workspace) {
        try {
            var uri = URI.create(workspace.strip().replaceAll("/+$", ""));
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || !host.toLowerCase(Locale.ROOT).matches("[a-z0-9-]+\\.[a-z0-9-]+\\.maas\\.aliyuncs\\.com")
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) {
                return null;
            }
            return switch (uri.getRawPath()) {
                case API_PATH, API_PATH + "/chat/completions", API_PATH + "/responses" ->
                        URI.create("https://" + host + API_PATH + "/images/generations");
                default -> null;
            };
        } catch (IllegalArgumentException failure) {
            return null;
        }
    }

    byte[] generate(String model, String size, String prompt, Path reference) throws IOException, InterruptedException {
        if (!configuredFor(model) || key.isBlank()) {
            throw new IOException("请在设置的「组件生成」中填写百炼工作空间 API 地址和密钥。");
        }
        var body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("prompt", prompt);
        body.addProperty("size", size);
        body.addProperty("n", 1);
        body.addProperty("response_format", "b64_json");
        if (reference != null) {
            body.addProperty("image", referenceData(reference));
        }
        var request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofMinutes(5))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        try {
            return Images.readBase64(client.send(request, HttpResponse.BodyHandlers.ofInputStream()), "百炼生图服务");
        } catch (HttpTimeoutException failure) {
            throw new IOException("等待百炼生图服务响应超时。", failure);
        }
    }

    private static String referenceData(Path reference) throws IOException {
        try (var input = Files.newInputStream(reference)) {
            byte[] bytes = input.readNBytes(MAX_REFERENCE_BYTES + 1);
            if (bytes.length > MAX_REFERENCE_BYTES) {
                throw new IOException("百炼生图的参考图片不能超过 10 MB。");
            }
            String mime = reference.getFileName().toString().endsWith(".png") ? "image/png" : "image/jpeg";
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        }
    }
}
