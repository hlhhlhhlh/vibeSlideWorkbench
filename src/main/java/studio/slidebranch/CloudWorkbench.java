package studio.slidebranch;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import studio.slidebranch.shared.CloudEndpoint;
import studio.slidebranch.shared.ImageFiles;

final class CloudWorkbench {
    private static final Gson JSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    private static final byte[] EMPTY_JSON = "{}".getBytes(StandardCharsets.UTF_8);
    private static final int LOGIN_SECONDS = 15 * 60;
    private static final int SESSION_CHECK_SECONDS = 30;
    private static final int SESSION_RETRY_SECONDS = 5;
    private static final int MAX_PENDING_LOGINS = 1024;
    private static final int MAX_JSON = 1024 * 1024;
    private static final String LOGIN_PATH = "/api/cloud/callback";

    private final CloudEndpoint endpoint;
    private final Collaboration collaboration;
    private final Map<String, PendingLogin> logins = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    private record PendingLogin(String state, String verifier, String redirectUri, Instant expires) {}

    private static final class Session {
        final String token;
        final long accountId;
        final Instant expires;
        volatile JsonObject user;
        Instant verifiedUntil;
        Instant retryAfter = Instant.MIN;

        Session(String token, JsonObject user, long accountId, Instant now, int seconds) {
            this.token = token;
            this.user = user;
            this.accountId = accountId;
            expires = now.plusSeconds(seconds);
            verifiedUntil = now.plusSeconds(SESSION_CHECK_SECONDS);
        }
    }

    private record Response(int status, String contentType, byte[] body) {}

    record Image(String contentType, byte[] body) {}

    CloudWorkbench(Collaboration collaboration) throws IOException {
        this.collaboration = collaboration;
        var config = new Properties();
        var file = Path.of("slidebranch-cloud.env");
        if (Files.exists(file)) {
            try (var input = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                config.load(input);
            }
        }
        endpoint = CloudEndpoint.fromEnvironment("SLIDEBRANCH_CLOUD_URL",
                config.getProperty("SLIDEBRANCH_CLOUD_ORIGIN", "").strip(),
                config.getProperty("SLIDEBRANCH_CLOUD_ALLOW_HTTP", "false").strip());
    }

    boolean configured() {
        return endpoint.origin() != null;
    }

    String health() {
        if (!configured()) return "unconfigured";
        try {
            var response = request("GET", "/api/health", null, null, null, 2048, 1800, 2500);
            if (response.status() == 404) return "unsupported";
            var result = parseJson(response);
            if (!"slidebranch-cloud".equals(result.get("service").getAsString())) return "unsupported";
            return response.status() == 200 && result.get("database").getAsBoolean() ? "online" : "degraded";
        } catch (RuntimeException unavailable) {
            return "offline";
        }
    }

    boolean hotspot() {
        return configured() && "127.0.0.1".equals(endpoint.origin().getHost())
                && "1".equals(System.getenv("SLIDEBRANCH_HOTSPOT"))
                && System.getenv("SLIDEBRANCH_HOTSPOT_ADDRESS") != null;
    }

    // Relay only the browser portion of the login flow. Never forward cookies or bearer tokens.
    boolean relayLogin(HttpExchange exchange) throws IOException {
        if (!hotspot()) return false;
        String path = exchange.getRequestURI().getRawPath();
        String method = exchange.getRequestMethod();
        String query = exchange.getRequestURI().getRawQuery();
        byte[] body = null;
        String type = "application/x-www-form-urlencoded";
        switch (method + " " + path) {
            case "GET /authorize" -> {
                if (query == null || query.length() > 2048) throw new Problem(400, "登录参数无效。");
                path += "?" + query;
            }
            case "GET /authorize/form.js", "GET /cloud-auth.css" -> {}
            case "POST /authorize/code", "POST /authorize/verify" -> {
                var headers = exchange.getRequestHeaders();
                if (!("http://" + headers.getFirst("Host")).equals(headers.getFirst("Origin"))) {
                    throw new Problem(403, "请从邀请链接打开登录页面。");
                }
                String formType = headers.getFirst("Content-Type");
                if (formType == null || !type.equalsIgnoreCase(formType.split(";", 2)[0].strip())) {
                    throw new Problem(415, "请使用登录表单。");
                }
                body = exchange.getRequestBody().readNBytes(4097);
                if (body.length > 4096) throw new Problem(413, "登录表单过大。");
            }
            default -> { return false; }
        }
        var response = request(method, path, null, type, body, 65536);
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", response.contentType());
        headers.set("Referrer-Policy", "same-origin");
        headers.set("Content-Security-Policy", "default-src 'self'; form-action 'self'; "
                + "object-src 'none'; frame-ancestors 'none'; base-uri 'none'");
        exchange.sendResponseHeaders(response.status(), response.body().length);
        exchange.getResponseBody().write(response.body());
        return true;
    }

    boolean supportsLanLogin() {
        return hotspot() || endpoint.availableOnNetwork();
    }

    Map<String, Object> status(HttpExchange exchange) {
        var result = new LinkedHashMap<String, Object>();
        result.put("configured", configured());
        result.put("login_available", canSignIn(exchange));
        result.put("local", localConnection(exchange));
        result.put("lan_login_available", supportsLanLogin());
        var session = current(exchange);
        if (session == null) {
            result.put("user", null);
        } else {
            result.put("user", session.user);
        }
        return result;
    }

    synchronized String beginLogin(HttpExchange exchange) {
        requireLoginOrigin(exchange);
        Instant now = Instant.now();
        logins.values().removeIf(login -> !login.expires().isAfter(now));
        String previous = cookie(exchange, "login");
        if (previous != null) {
            logins.remove(previous);
        }
        if (logins.size() >= MAX_PENDING_LOGINS) {
            throw new Problem(429, "当前登录请求过多。请稍后重试。");
        }
        String browserKey = randomToken();
        String redirectUri = callback(exchange);
        var login = new PendingLogin(randomToken(), randomToken(), redirectUri, now.plusSeconds(LOGIN_SECONDS));
        logins.put(browserKey, login);
        setCookie(exchange, "login", browserKey, "/api/cloud", "Lax", LOGIN_SECONDS);
        URI loginOrigin = hotspot() && !localConnection(exchange) ? URI.create(redirectUri) : endpoint.origin();
        return loginOrigin.resolve("/authorize?redirect_uri=" + encode(redirectUri) + "&state=" + login.state()
                + "&code_challenge=" + challenge(login.verifier()) + "&code_challenge_method=S256").toString();
    }

    void completeLogin(HttpExchange exchange, String state, String code) throws SQLException {
        requireLoginOrigin(exchange);
        String browserKey = cookie(exchange, "login");
        if (browserKey == null || !code.matches("[A-Za-z0-9_-]{32,128}")) {
            throw expiredLogin();
        }
        var login = logins.get(browserKey);
        if (login == null || !login.expires().isAfter(Instant.now()) || !login.state().equals(state)
                || !login.redirectUri().equals(callback(exchange))
                || !logins.remove(browserKey, login)) {
            throw expiredLogin();
        }
        setCookie(exchange, "login", "", "/api/cloud", "Lax", 0);

        byte[] body = JSON.toJson(Map.of("code", code, "code_verifier", login.verifier(),
                "redirect_uri", login.redirectUri())).getBytes(StandardCharsets.UTF_8);
        var result = json(request("POST", "/api/oauth/token", null, "application/json", body, MAX_JSON));
        String accessToken;
        int seconds;
        JsonObject user;
        try {
            accessToken = result.get("access_token").getAsString();
            seconds = result.get("expires_in").getAsInt();
            user = result.getAsJsonObject("user");
            if (!accessToken.matches("[A-Za-z0-9_-]{32,512}") || seconds < 1 || seconds > 24 * 60 * 60
                    || !user.get("email").getAsJsonPrimitive().isString()
                    || !user.get("admin").getAsJsonPrimitive().isBoolean()) {
                throw new IllegalStateException();
            }
        } catch (RuntimeException invalid) {
            throw invalidResponse();
        }
        String email = user.get("email").getAsString();
        if (email.isBlank() || email.length() > 254 || !email.contains("@")) {
            throw invalidResponse();
        }
        long accountId = collaboration.identify(email);
        Instant now = Instant.now();
        sessions.values().removeIf(session -> !session.expires.isAfter(now));
        removeSession(exchange);
        String browserSession = randomToken();
        sessions.put(browserSession, new Session(accessToken, user, accountId, now, seconds));
        setCookie(exchange, "workspace", browserSession, "/", "Strict", seconds);
    }

    boolean logout(HttpExchange exchange) {
        requireLoginOrigin(exchange);
        String pending = cookie(exchange, "login");
        if (pending != null) {
            logins.remove(pending);
            setCookie(exchange, "login", "", "/api/cloud", "Lax", 0);
        }
        var session = removeSession(exchange);
        setCookie(exchange, "workspace", "", "/", "Strict", 0);
        if (session != null) {
            try {
                requireSuccess(request("POST", "/api/oauth/revoke", session, "application/json", EMPTY_JSON, MAX_JSON));
            } catch (Problem unavailable) {
                return false;
            }
        }
        return true;
    }

    JsonObject admin(HttpExchange exchange, JsonObject input) {
        return json(request("POST", "/api/admin", requireSession(exchange), "application/json",
                input.toString().getBytes(StandardCharsets.UTF_8), MAX_JSON));
    }

    JsonObject gallery(HttpExchange exchange, String query, String before, String page) {
        String path = "/api/gallery?q=" + encode(query) + "&page=" + encode(page);
        if (!before.isEmpty()) {
            path += "&before=" + encode(before);
        }
        return json(request("GET", path, current(exchange), null, null, MAX_JSON));
    }

    JsonObject galleryItem(long id) {
        return json(request("GET", "/api/gallery/" + id, null, null, null, MAX_JSON));
    }

    Image galleryImage(HttpExchange exchange, long id, String variant) {
        var response = request("GET", "/api/gallery/" + id + variant, current(exchange), null, null, ImageFiles.MAX_BYTES);
        requireSuccess(response);
        if (!"image/png".equals(response.contentType()) && !"image/jpeg".equals(response.contentType())) {
            throw invalidResponse();
        }
        return new Image(response.contentType(), response.body());
    }

    JsonObject upload(HttpExchange exchange, String name, Iterable<String> tags, byte[] image) {
        StringBuilder query = new StringBuilder("/api/gallery/upload?name=").append(encode(name));
        for (String tag : tags) {
            query.append("&tag=").append(encode(tag));
        }
        var response = request("POST", query.toString(), requireSession(exchange), "application/octet-stream", image, MAX_JSON);
        return authenticatedJson(exchange, response);
    }

    JsonObject delete(HttpExchange exchange, long id) {
        var response = request("DELETE", "/api/gallery/" + id, requireSession(exchange), null, null, MAX_JSON);
        return authenticatedJson(exchange, response);
    }

    void ensureSignedIn(HttpExchange exchange) {
        requireSession(exchange);
    }

    private JsonObject authenticatedJson(HttpExchange exchange, Response response) {
        if (response.status() == 401) {
            removeSession(exchange);
            setCookie(exchange, "workspace", "", "/", "Strict", 0);
        }
        return json(response);
    }

    private Session requireSession(HttpExchange exchange) {
        var session = current(exchange);
        if (session == null) {
            throw new Problem(401, "请先登录云端账号。");
        }
        return session;
    }

    Collaboration.Client client(HttpExchange exchange) {
        boolean local = localConnection(exchange);
        try {
            var session = current(exchange);
            return new Collaboration.Client(session == null ? null : session.accountId, local);
        } catch (Problem failure) {
            if (local && failure.status() == 503) {
                return new Collaboration.Client(null, true);
            }
            throw failure;
        }
    }

    private Session current(HttpExchange exchange) {
        if (!canSignIn(exchange)) {
            return null;
        }
        String key = cookie(exchange, "workspace");
        if (key == null) {
            return null;
        }
        var session = sessions.get(key);
        if (session == null) {
            return null;
        }
        synchronized (session) {
            Instant now = Instant.now();
            if (sessions.get(key) != session) {
                return null;
            }
            if (!session.expires.isAfter(now)) {
                return discardSession(exchange, key, session);
            }
            if (session.verifiedUntil.isAfter(now)) {
                return session;
            }
            if (session.retryAfter.isAfter(now)) {
                throw sessionUnavailable();
            }
            try {
                var result = request("GET", "/api/session", session, null, null, MAX_JSON, 2500, 2500);
                if (result.status() == 401) {
                    return discardSession(exchange, key, session);
                }
                var user = json(result).get("user");
                if (user == null || !user.isJsonObject()
                        || !session.user.get("email").equals(user.getAsJsonObject().get("email"))) {
                    throw invalidResponse();
                }
                session.user = user.getAsJsonObject();
                session.verifiedUntil = now.plusSeconds(SESSION_CHECK_SECONDS);
            } catch (Problem unavailable) {
                session.retryAfter = Instant.now().plusSeconds(SESSION_RETRY_SECONDS);
                throw sessionUnavailable();
            }
            return sessions.get(key) == session ? session : null;
        }
    }

    private Session discardSession(HttpExchange exchange, String key, Session session) {
        if (sessions.remove(key, session)) {
            setCookie(exchange, "workspace", "", "/", "Strict", 0);
        }
        return null;
    }

    private static Problem sessionUnavailable() {
        return new Problem(503, "暂时无法确认云端账号状态，请稍后重试。");
    }

    private Session removeSession(HttpExchange exchange) {
        String key = cookie(exchange, "workspace");
        if (key == null) {
            return null;
        }
        return sessions.remove(key);
    }

    private Response request(String method, String path, Session session, String contentType, byte[] body, int limit) {
        return request(method, path, session, contentType, body, limit, 5000, 15000);
    }

    private Response request(String method, String path, Session session, String contentType, byte[] body, int limit,
            int connectTimeout, int readTimeout) {
        try {
            var connection = (HttpURLConnection) endpoint.origin().resolve(path).toURL().openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(connectTimeout);
                connection.setReadTimeout(readTimeout);
                connection.setRequestMethod(method);
                if (session != null) {
                    connection.setRequestProperty("Authorization", "Bearer " + session.token);
                }
                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", contentType);
                    connection.setFixedLengthStreamingMode(body.length);
                    try (var output = connection.getOutputStream()) {
                        output.write(body);
                    }
                }
                int status = connection.getResponseCode();
                InputStream input;
                if (status >= 400) {
                    input = connection.getErrorStream();
                } else {
                    input = connection.getInputStream();
                }
                byte[] bytes = new byte[0];
                if (input != null) {
                    try (input) {
                        bytes = input.readNBytes(limit + 1);
                    }
                }
                if (bytes.length > limit) {
                    throw invalidResponse();
                }
                return new Response(status, connection.getContentType(), bytes);
            } finally {
                connection.disconnect();
            }
        } catch (IOException unavailable) {
            throw new Problem(502, "暂时连不上云端服务，请稍后重试。");
        }
    }

    private static JsonObject json(Response response) {
        requireSuccess(response);
        return parseJson(response);
    }

    private static void requireSuccess(Response response) {
        if (response.status() < 200 || response.status() >= 300) {
            String contentType = response.contentType();
            if (response.status() >= 400 && response.status() < 500
                    && contentType != null && contentType.startsWith("application/json")) {
                var result = parseJson(response);
                var message = result.get("error");
                if (message != null && message.isJsonPrimitive() && message.getAsJsonPrimitive().isString()) {
                    throw new Problem(response.status(), message.getAsString());
                }
            }
            throw invalidResponse();
        }
    }

    private static JsonObject parseJson(Response response) {
        if (response.contentType() == null || !response.contentType().startsWith("application/json")) {
            throw invalidResponse();
        }
        try {
            return JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException invalid) {
            throw invalidResponse();
        }
    }

    private static Problem invalidResponse() {
        return new Problem(502, "云端服务返回了无效响应。");
    }

    private static Problem expiredLogin() {
        return new Problem(400, "云端登录链接已过期，请回到工作台重新登录。");
    }

    private void requireLoginOrigin(HttpExchange exchange) {
        if (!canSignIn(exchange)) {
            throw new Problem(403, "请使用工作台显示的访问地址。局域网邮箱登录需要可访问的云服务。");
        }
    }

    private boolean canSignIn(HttpExchange exchange) {
        if (!configured()) {
            return false;
        }
        var address = exchange.getLocalAddress().getAddress();
        if (!localConnection(exchange) && !(supportsLanLogin() && address.isSiteLocalAddress())) {
            return false;
        }
        String ip = address.getHostAddress();
        int port = exchange.getLocalAddress().getPort();
        String host = exchange.getRequestHeaders().getFirst("Host");
        return (ip + ":" + port).equals(host) || port == 80 && ip.equals(host);
    }

    private static boolean localConnection(HttpExchange exchange) {
        return exchange.getLocalAddress().getAddress().isLoopbackAddress()
                && exchange.getRemoteAddress().getAddress().isLoopbackAddress();
    }

    private static String callback(HttpExchange exchange) {
        var address = exchange.getLocalAddress();
        return "http://" + address.getAddress().getHostAddress() + ":" + address.getPort() + LOGIN_PATH;
    }

    private static String cookie(HttpExchange exchange, String scope) {
        String header = exchange.getRequestHeaders().getFirst("Cookie");
        if (header != null) {
            String prefix = cookieName(exchange, scope) + "=";
            for (String item : header.split(";")) {
                String cookie = item.strip();
                if (cookie.startsWith(prefix)) {
                    return cookie.substring(prefix.length());
                }
            }
        }
        return null;
    }

    private static void setCookie(HttpExchange exchange, String scope, String token, String path, String sameSite, int seconds) {
        exchange.getResponseHeaders().add("Set-Cookie", cookieName(exchange, scope) + "=" + token
                + "; Path=" + path + "; HttpOnly; SameSite=" + sameSite + "; Max-Age=" + seconds);
    }

    private static String cookieName(HttpExchange exchange, String scope) {
        return "slidebranch_cloud_" + scope + "_" + exchange.getLocalAddress().getPort();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            return BASE64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
