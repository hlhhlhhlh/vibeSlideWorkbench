package studio.slidebranch.cloud;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import studio.slidebranch.shared.CloudEndpoint;
import studio.slidebranch.shared.Environment;
import studio.slidebranch.Problem;

public final class CloudMain {
    private static final Gson JSON = new Gson();
    private static final String LOOPBACK = "127.0.0.1";

    private CloudMain() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        int port = Integer.parseInt(Environment.get("SLIDEBRANCH_CLOUD_PORT", "8090"));
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("SLIDEBRANCH_CLOUD_PORT 必须是有效的端口号。");
        }
        var endpoint = CloudEndpoint.fromEnvironment("SLIDEBRANCH_CLOUD_PUBLIC_URL", "http://" + LOOPBACK + ":" + port);
        URI origin = endpoint.origin();
        Path data = Files.createDirectories(Path.of(Environment.get("SLIDEBRANCH_CLOUD_DATA", "cloud-data"))
                .toAbsolutePath());
        String admin = configuredEmail("SLIDEBRANCH_CLOUD_ADMIN_EMAIL");
        String allowedEmailsPath = Environment.get("SLIDEBRANCH_CLOUD_ALLOWED_EMAILS_FILE", "");
        Path allowedEmailsFile = null;
        if (!allowedEmailsPath.isEmpty()) {
            allowedEmailsFile = Path.of(allowedEmailsPath);
            if (!Files.isRegularFile(allowedEmailsFile) || !Files.isReadable(allowedEmailsFile)) {
                throw new IllegalArgumentException("SLIDEBRANCH_CLOUD_ALLOWED_EMAILS_FILE 必须指向可读取的邮箱白名单文件。");
            }
        }
        var mail = new CloudMail(Environment.get("SLIDEBRANCH_SMTP_HOST", "smtp.qq.com"),
                Integer.parseInt(Environment.get("SLIDEBRANCH_SMTP_PORT", "465")),
                configuredEmail("SLIDEBRANCH_SMTP_USERNAME"), Environment.get("SLIDEBRANCH_SMTP_PASSWORD", ""));
        var stopping = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        try (var channel = FileChannel.open(data.resolve("instance.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = channel.tryLock()) {
            if (lock == null) {
                throw new IllegalStateException("此云端数据目录已有运行中的服务。");
            }
            try (var auth = new CloudAuth(admin, additionalEmails(), allowedEmailsFile,
                    mail, endpoint.availableOnNetwork());
                    var requests = Executors.newVirtualThreadPerTaskExecutor()) {
                var gallery = new CloudGallery(data, auth);
                var server = HttpServer.create(new InetSocketAddress(LOOPBACK, port), 32);
                server.setExecutor(requests);
                server.createContext("/", exchange -> handle(exchange, origin, auth, gallery));
                try {
                    server.start();
                    Runtime.getRuntime().addShutdownHook(new Thread(() -> awaitShutdown(stopping, stopped)));
                    System.out.println("SlideBranch Cloud " + origin + " (" + LOOPBACK + ":" + port + ")");
                    stopping.await();
                } finally {
                    server.stop(1);
                    requests.shutdownNow();
                }
            }
        } finally {
            stopped.countDown();
        }
    }

    private static void awaitShutdown(CountDownLatch stopping, CountDownLatch stopped) {
        stopping.countDown();
        try {
            stopped.await();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }

    private static String configuredEmail(String name) {
        String value = CloudAuth.normalizeEmail(Environment.get(name, ""));
        if (value == null) {
            throw new IllegalArgumentException(name + " 必须配置为有效的邮箱地址。");
        }
        return value;
    }

    private static Set<String> additionalEmails() {
        Set<String> emails = new HashSet<>();
        String value = Environment.get("SLIDEBRANCH_CLOUD_ALLOWED_EMAILS", "");
        if (value.isBlank()) {
            return emails;
        }
        for (String item : value.split(",", -1)) {
            String email = CloudAuth.normalizeEmail(item);
            if (email == null) {
                throw new IllegalArgumentException("SLIDEBRANCH_CLOUD_ALLOWED_EMAILS 必须包含有效的邮箱地址。");
            }
            emails.add(email);
        }
        return emails;
    }

    private static void handle(HttpExchange exchange, URI origin, CloudAuth auth, CloudGallery gallery) throws IOException {
        try {
            var headers = exchange.getResponseHeaders();
            headers.set("Content-Security-Policy", "default-src 'self'; form-action 'self'; "
                    + "object-src 'none'; frame-ancestors 'none'; base-uri 'none'");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Cache-Control", "no-store");
            if ("https".equalsIgnoreCase(origin.getScheme())) {
                headers.set("Strict-Transport-Security", "max-age=86400");
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("GET".equals(method) && path.equals("/api/health")) {
                boolean ready = auth.available();
                json(exchange, ready ? 200 : 503, Map.of("service", "slidebranch-cloud", "database", ready));
                return;
            }
            if (path.equals("/") || path.equals("/cloud-gallery.js") || path.equals("/cloud-gallery.css")
                    || path.equals("/api/gallery") || path.startsWith("/api/gallery/")) {
                gallery.handle(exchange, method, path);
                return;
            }
            if ("GET".equals(method) && path.equals("/cloud-auth.css")) {
                authAsset(exchange, "cloud-auth.css", "text/css; charset=utf-8");
                return;
            }
            if ("GET".equals(method) && path.equals("/authorize/form.js")) {
                authAsset(exchange, "cloud-auth.js", "text/javascript; charset=utf-8");
                return;
            }
            auth.handle(exchange, method, path);
        } catch (Problem failure) {
            json(exchange, failure.status(), Map.of("error", failure.getMessage()));
        } catch (IllegalArgumentException | JsonParseException failure) {
            json(exchange, 400, Map.of("error", "请求数据无效。"));
        } catch (Exception failure) {
            System.err.println("云端请求失败（" + failure.getClass().getSimpleName() + "）。");
            if (exchange.getResponseCode() == -1) {
                json(exchange, 500, Map.of("error", "服务器暂时无法处理此请求。"));
            }
        } finally {
            exchange.close();
        }
    }

    private static void authAsset(HttpExchange exchange, String name, String type) throws IOException {
        try (var file = CloudMain.class.getResourceAsStream("/cloud-gallery/" + name)) {
            if (file == null) {
                throw new IOException("Cloud authentication asset is missing");
            }
            send(exchange, 200, type, file.readAllBytes());
        }
    }

    static Map<String, String> parameters(String raw) {
        var parameters = new HashMap<String, String>();
        if (raw == null || raw.isEmpty()) {
            return parameters;
        }
        if (raw.length() > 4096) {
            throw new Problem(400, "查询参数过长。");
        }
        for (String entry : raw.split("&", -1)) {
            String[] pair = entry.split("=", 2);
            if (pair.length != 2) {
                throw new Problem(400, "查询参数无效。");
            }
            String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
            if (parameters.putIfAbsent(key, value) != null) {
                throw new Problem(400, "查询参数重复。");
            }
        }
        return parameters;
    }

    static JsonObject body(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !"application/json".equalsIgnoreCase(type.split(";", 2)[0].strip())) {
            throw new Problem(415, "请求必须使用 JSON 格式。");
        }
        var value = JsonParser.parseString(new String(read(exchange, 16 * 1024), StandardCharsets.UTF_8));
        if (!value.isJsonObject()) {
            throw new Problem(400, "请求数据无效。");
        }
        return value.getAsJsonObject();
    }

    static String field(JsonObject request, String name, int maxLength) {
        var value = request.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new Problem(400, "请求参数缺失或无效。");
        }
        String text = value.getAsString();
        if (text.isEmpty() || text.length() > maxLength) {
            throw new Problem(400, "请求参数长度无效。");
        }
        return text;
    }

    static byte[] read(HttpExchange exchange, int limit) throws IOException {
        String length = exchange.getRequestHeaders().getFirst("Content-Length");
        if (length != null && Long.parseLong(length) > limit) {
            throw new Problem(413, "请求内容超出大小限制。");
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(limit + 1);
        if (bytes.length > limit) {
            throw new Problem(413, "请求内容超出大小限制。");
        }
        return bytes;
    }

    static void json(HttpExchange exchange, int status, Object result) throws IOException {
        send(exchange, status, "application/json; charset=utf-8", JSON.toJson(result).getBytes(StandardCharsets.UTF_8));
    }

    static void send(HttpExchange exchange, int status, String type, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
