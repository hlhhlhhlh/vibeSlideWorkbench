package studio.slidebranch.cloud;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import studio.slidebranch.Problem;

final class CloudAuth implements AutoCloseable {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int FLOW_SECONDS = 15 * 60;
    private static final int MAIL_SECONDS = 10 * 60;
    private static final int AUTHORIZATION_SECONDS = 60;
    private static final int SESSION_SECONDS = 8 * 60 * 60;
    private static final int MAX_FLOWS = 1024;
    private static final int MAX_AUTHORIZATIONS = 256;
    private static final int SEND_WINDOW_SECONDS = 60 * 60;
    private static final int CHECK_WINDOW_SECONDS = 15 * 60;
    private static final Pattern EMAIL = Pattern.compile(
            "[a-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}@[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
                    + "(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+");
    private static final Pattern URL_TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern OAUTH_STATE = Pattern.compile("[A-Za-z0-9_-]{22,128}");
    private static final Pattern VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");
    private static final String SEND_NOTICE = "如果这个邮箱可以登录，验证码会发送到你的邮箱。可以检查垃圾邮件夹。";

    private final Connection database;
    private final String adminEmail;
    private final Set<String> allowedEmails;
    private final Path allowedEmailsFile;
    private final Mail mail;
    private final boolean lanCallbacks;
    private final ExecutorService deliveries;
    private final SecretKeySpec codeKey = new SecretKeySpec(randomBytes(), "HmacSHA256");
    private final Map<String, Flow> flows = new HashMap<>();
    private final Map<String, Authorization> authorizations = new HashMap<>();
    private final Map<String, ArrayDeque<Long>> sendsByEmail = new HashMap<>();
    private final Map<String, ArrayDeque<Long>> checksByEmail = new HashMap<>();
    private final ArrayDeque<Long> totalSends = new ArrayDeque<>();
    private final ArrayDeque<Long> totalChecks = new ArrayDeque<>();

    record User(long id, String email, boolean admin) {}

    @FunctionalInterface
    interface Mail {
        void send(String recipient, String code) throws IOException;
    }

    private static final class Flow {
        final String redirect;
        final String state;
        final String challenge;
        final long expires;
        String email;
        byte[] codeHash;
        long codeExpires;
        int attempts;

        Flow(String redirect, String state, String challenge, long expires) {
            this.redirect = redirect;
            this.state = state;
            this.challenge = challenge;
            this.expires = expires;
        }
    }

    private record Authorization(User user, String redirect, String challenge, long expires) {}

    CloudAuth(String adminEmail, Set<String> allowedEmails, Path allowedEmailsFile, Mail mail,
            boolean lanCallbacks) throws SQLException {
        this.adminEmail = adminEmail;
        this.allowedEmails = Set.copyOf(allowedEmails);
        this.allowedEmailsFile = allowedEmailsFile;
        this.mail = mail;
        this.lanCallbacks = lanCallbacks;
        database = studio.slidebranch.shared.MySql.open();
        deliveries = Executors.newFixedThreadPool(2);
    }

    void handle(HttpExchange exchange, String method, String path) throws Exception {
        if (method.equals("POST") && path.equals("/api/admin")) {
            var reviewer = requireUser(exchange);
            if (!reviewer.admin()) throw new Problem(403, "仅管理员可以访问。");
            CloudMain.json(exchange, 200, Admin.handle(reviewer.id(), CloudMain.body(exchange)));
            return;
        }
        if (method.equals("GET") && path.equals("/authorize")) {
            String id = begin(CloudMain.parameters(exchange.getRequestURI().getRawQuery()));
            show(exchange, 200, id, null, "");
            return;
        }
        if (method.equals("POST") && path.equals("/authorize/code")) {
            var form = form(exchange);
            String id = form.get("flow");
            String email = normalizeEmail(form.get("email"));
            if (email == null) {
                flow(id, now());
                show(exchange, 400, id, null, "请填写有效的邮箱地址。");
                return;
            }
            requestCode(id, email);
            show(exchange, 200, id, email, SEND_NOTICE);
            return;
        }
        if (method.equals("POST") && path.equals("/authorize/verify")) {
            var form = form(exchange);
            String id = form.get("flow");
            String email = normalizeEmail(form.get("email"));
            String location;
            try {
                location = verify(id, email, form.get("code"));
            } catch (Problem failure) {
                if (failure.status() != 403) throw failure;
                showPage(exchange, 403, failure.getMessage(), "");
                return;
            }
            if (location == null) {
                show(exchange, 400, id, email, "验证码无效、已过期或尝试次数已用完。请检查后重试。");
                return;
            }
            String link = "<a class=\"return-link\" href=\"%s\" rel=\"noreferrer\">返回工作台</a>".formatted(escape(location));
            showPage(exchange, 200, "验证码已验证，请返回工作台完成登录。", link);
            return;
        }
        if (method.equals("POST") && path.equals("/api/oauth/token")) {
            CloudMain.json(exchange, 200, exchangeToken(CloudMain.body(exchange)));
            return;
        }
        if (method.equals("GET") && path.equals("/api/session")) {
            CloudMain.json(exchange, 200, Map.of("user", requireUser(exchange)));
            return;
        }
        if (method.equals("POST") && path.equals("/api/oauth/revoke")) {
            revoke(exchange);
            CloudMain.json(exchange, 200, Map.of("ok", true));
            return;
        }
        throw new Problem(404, "地址不存在。");
    }

    private synchronized String begin(Map<String, String> request) {
        String redirect = request.get("redirect_uri");
        String state = request.get("state");
        String challenge = request.get("code_challenge");
        if (!validRedirect(redirect) || !matches(OAUTH_STATE, state) || !matches(URL_TOKEN, challenge)
                || !"S256".equals(request.get("code_challenge_method"))) {
            throw new Problem(400, "登录参数无效。请从工作台重新登录。");
        }
        long time = now();
        flows.values().removeIf(flow -> flow.expires <= time);
        if (flows.size() >= MAX_FLOWS) {
            throw new Problem(429, "当前登录请求过多。请稍后重试。");
        }
        String id = token();
        flows.put(id, new Flow(redirect, state, challenge, time + FLOW_SECONDS));
        return id;
    }

    private synchronized void requestCode(String id, String email) {
        long time = now();
        Flow flow = flow(id, time);
        if (!isAllowed(email) || flow.attempts >= 5) {
            return;
        }
        if (!underLimit(totalSends, time, SEND_WINDOW_SECONDS, 60)) {
            return;
        }
        pruneExpired(sendsByEmail, time, SEND_WINDOW_SECONDS);
        ArrayDeque<Long> sends = sendsByEmail.computeIfAbsent(email, ignored -> new ArrayDeque<>());
        if (!underLimit(sends, time, SEND_WINDOW_SECONDS, 5)
                || (!sends.isEmpty() && sends.peekLast() > time - 60)) {
            return;
        }
        sends.addLast(time);
        totalSends.addLast(time);
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        byte[] hash = codeHash(id, code);
        flow.email = email;
        flow.codeHash = hash;
        flow.codeExpires = time + MAIL_SECONDS;
        deliveries.execute(() -> deliver(id, email, code, hash));
    }

    private void deliver(String id, String email, String code, byte[] hash) {
        try {
            mail.send(email, code);
            System.out.println("验证码邮件已交给 SMTP 服务。");
        } catch (IOException failure) {
            System.err.println("验证码邮件发送失败（" + failure.getClass().getSimpleName() + "）。");
            synchronized (this) {
                Flow active = flows.get(id);
                if (active != null && active.codeHash == hash) {
                    active.codeHash = null;
                }
            }
        }
    }

    private synchronized String verify(String id, String email, String code) throws SQLException {
        long time = now();
        Flow flow = flow(id, time);
        if (email == null || !email.equals(flow.email) || !isAllowed(email) || flow.codeHash == null || time >= flow.codeExpires
                || flow.attempts >= 5 || code == null || !code.matches("[0-9]{6}")) {
            return null;
        }
        if (!underLimit(totalChecks, time, 60, 120)) {
            return null;
        }
        pruneExpired(checksByEmail, time, CHECK_WINDOW_SECONDS);
        ArrayDeque<Long> checks = checksByEmail.computeIfAbsent(email, ignored -> new ArrayDeque<>());
        if (!underLimit(checks, time, CHECK_WINDOW_SECONDS, 12)) {
            return null;
        }
        flow.attempts++;
        checks.addLast(time);
        totalChecks.addLast(time);
        if (!MessageDigest.isEqual(flow.codeHash, codeHash(id, code))) {
            return null;
        }
        authorizations.values().removeIf(authorization -> authorization.expires <= time);
        if (authorizations.size() >= MAX_AUTHORIZATIONS) {
            throw new Problem(429, "当前登录请求过多。请稍后重试。");
        }
        flows.remove(id);
        User user = findOrCreateUser(email);
        String generated = token();
        authorizations.put(digest(generated), new Authorization(user, flow.redirect, flow.challenge,
                time + AUTHORIZATION_SECONDS));
        return flow.redirect + "?code=" + generated + "&state=" + flow.state;
    }

    private User findOrCreateUser(String email) throws SQLException {
        try (var insert = database.prepareStatement("""
                INSERT INTO principals(name,state,registered_at,linked) VALUES(?,?,CURRENT_TIMESTAMP,FALSE) AS incoming
                ON DUPLICATE KEY UPDATE registered_at=COALESCE(principals.registered_at,CURRENT_TIMESTAMP),
                    state=IF(?=1,'approved',COALESCE(principals.state,incoming.state))
                """)) {
            insert.setString(1, email);
            insert.setString(2, adminEmail.equals(email) ? "approved" : "pending");
            insert.setBoolean(3, adminEmail.equals(email));
            insert.executeUpdate();
        }
        try (var lookup = database.prepareStatement("SELECT id,state FROM cloud_users WHERE email=?")) {
            lookup.setString(1, email);
            try (var row = lookup.executeQuery()) {
                if (!row.next()) {
                    throw new SQLException("Cloud account record was not created");
                }
                if (!"approved".equals(row.getString("state"))) {
                    throw new Problem(403, "pending".equals(row.getString("state"))
                            ? "注册已提交，等待管理员审核。通过后请重新登录。" : "注册未通过，请联系管理员。");
                }
                return new User(row.getLong(1), email, adminEmail.equals(email));
            }
        }
    }

    private synchronized Map<String, Object> exchangeToken(JsonObject request) throws SQLException {
        String code = CloudMain.field(request, "code", 43);
        String verifier = CloudMain.field(request, "code_verifier", 128);
        String redirect = CloudMain.field(request, "redirect_uri", 100);
        if (!matches(URL_TOKEN, code) || !matches(VERIFIER, verifier)) {
            throw new Problem(400, "授权参数无效。");
        }
        String key = digest(code);
        long time = now();
        Authorization authorization = authorizations.get(key);
        if (authorization == null || authorization.expires <= time || !isAllowed(authorization.user.email())
                || !authorization.redirect.equals(redirect)
                || !MessageDigest.isEqual(authorization.challenge.getBytes(StandardCharsets.US_ASCII),
                        digest(verifier).getBytes(StandardCharsets.US_ASCII))) {
            throw new Problem(401, "登录授权已失效。请重新登录。");
        }
        try (var delete = database.prepareStatement("DELETE FROM cloud_sessions WHERE expires_at<=?")) {
            delete.setLong(1, time);
            delete.executeUpdate();
        }
        String accessToken = token();
        try (var insert = database.prepareStatement("INSERT INTO cloud_sessions(token_hash,user_id,expires_at) VALUES(?,?,?)")) {
            insert.setString(1, digest(accessToken));
            insert.setLong(2, authorization.user.id());
            insert.setLong(3, time + SESSION_SECONDS);
            insert.executeUpdate();
        }
        authorizations.remove(key);
        return Map.of("access_token", accessToken, "expires_in", SESSION_SECONDS, "user", authorization.user);
    }

    synchronized boolean available() {
        try (var query = database.createStatement()) {
            query.setQueryTimeout(2);
            query.executeQuery("SELECT 1 FROM cloud_users, images, audit_log, cloud_sessions LIMIT 0").close();
            return true;
        } catch (SQLException failure) {
            return false;
        }
    }

    synchronized User current(HttpExchange exchange) throws SQLException {
        String token = bearer(exchange);
        if (token == null) {
            return null;
        }
        try (var query = database.prepareStatement("""
                SELECT u.id,u.email FROM cloud_sessions s JOIN cloud_users u ON s.user_id=u.id
                WHERE u.state='approved' AND s.token_hash=? AND s.expires_at>?
                """)) {
            query.setString(1, digest(token));
            query.setLong(2, now());
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    return null;
                }
                String email = row.getString("email");
                if (!isAllowed(email)) {
                    return null;
                }
                return new User(row.getLong("id"), email, adminEmail.equals(email));
            }
        }
    }

    User requireUser(HttpExchange exchange) throws SQLException {
        User user = current(exchange);
        if (user == null) {
            throw new Problem(401, "请先登录云端账号。");
        }
        return user;
    }

    private synchronized void revoke(HttpExchange exchange) throws SQLException {
        String token = bearer(exchange);
        if (token != null) {
            try (var delete = database.prepareStatement("DELETE FROM cloud_sessions WHERE token_hash=?")) {
                delete.setString(1, digest(token));
                delete.executeUpdate();
            }
        }
    }

    private boolean isAllowed(String email) {
        if (adminEmail.equals(email)) return true;
        if (allowedEmailsFile == null) {
            return allowedEmails.contains(email);
        }
        try {
            for (String line : Files.readAllLines(allowedEmailsFile, StandardCharsets.UTF_8)) {
                String entry = line.strip();
                if (!entry.startsWith("#") && email.equals(normalizeEmail(entry))) {
                    return true;
                }
            }
        } catch (IOException unavailable) {
            return false;
        }
        return false;
    }

    private static String bearer(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = header.substring(7);
        if (matches(URL_TOKEN, token)) {
            return token;
        }
        return null;
    }

    private synchronized Flow flow(String id, long time) {
        Flow flow = flows.get(id);
        if (flow == null || flow.expires <= time) {
            throw new Problem(400, "登录页面已过期。请从工作台重新登录。");
        }
        return flow;
    }

    private static boolean underLimit(ArrayDeque<Long> times, long now, int window, int limit) {
        while (!times.isEmpty() && times.peekFirst() <= now - window) {
            times.removeFirst();
        }
        return times.size() < limit;
    }

    private static void pruneExpired(Map<String, ArrayDeque<Long>> byEmail, long now, int window) {
        byEmail.values().removeIf(times -> times.isEmpty() || times.getLast() <= now - window);
    }

    static String normalizeEmail(String value) {
        if (value == null || value.length() > 320) {
            return null;
        }
        String email = value.strip().toLowerCase(Locale.ROOT);
        if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
            return null;
        }
        return email;
    }

    private boolean validRedirect(String redirect) {
        if (redirect == null || !redirect.matches(
                "http://(?:[0-9]{1,3}\\.){3}[0-9]{1,3}:[1-9][0-9]{0,4}/api/cloud/callback")) {
            return false;
        }
        URI address = URI.create(redirect);
        String host = address.getHost();
        if (host == null || address.getPort() > 65_535) {
            return false;
        }
        if (host.equals("127.0.0.1")) {
            return true;
        }
        if (!lanCallbacks) {
            return false;
        }
        String[] octets = host.split("\\.");
        for (String octet : octets) {
            if (octet.length() > 1 && octet.startsWith("0")) {
                return false;
            }
        }
        int first = Integer.parseInt(octets[0]);
        int second = Integer.parseInt(octets[1]);
        return first == 10 || (first == 172 && second >= 16 && second <= 31) || (first == 192 && second == 168);
    }

    private static boolean matches(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches();
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String token() {
        return encode(randomBytes());
    }

    private static String digest(String value) {
        try {
            return encode(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private byte[] codeHash(String id, String code) {
        try {
            Mac mac = Mac.getInstance(codeKey.getAlgorithm());
            mac.init(codeKey);
            return mac.doFinal((id + code).getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static Map<String, String> form(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !"application/x-www-form-urlencoded".equalsIgnoreCase(type.split(";", 2)[0].strip())) {
            throw new Problem(415, "请使用登录页面提交表单。");
        }
        return CloudMain.parameters(new String(CloudMain.read(exchange, 4096), StandardCharsets.UTF_8));
    }

    private static void show(HttpExchange exchange, int status, String id, String email, String notice)
            throws IOException {
        String content;
        if (email == null) {
            content = """
                    <form action="/authorize/code" method="post">
                      <input type="hidden" name="flow" value="%s">
                      <label for="email">邮箱</label>
                      <input type="email" name="email" id="email" autocomplete="email" maxlength="254" required>
                      <button type="submit">发送验证码</button>
                    </form>
                    """.formatted(id);
        } else {
            content = """
                    <form action="/authorize/verify" method="post">
                      <input type="hidden" name="flow" value="%s">
                      <input type="hidden" name="email" value="%s">
                      <label for="code">6 位验证码</label>
                      <input type="text" name="code" id="code" inputmode="numeric" autocomplete="one-time-code"
                             maxlength="6" pattern="[0-9]{6}" required autofocus>
                      <button type="submit">登录</button>
                    </form>
                    <form action="/authorize/code" method="post">
                      <input type="hidden" name="flow" value="%s">
                      <input type="hidden" name="email" value="%s">
                      <button class="secondary" type="submit">60 秒后可重发验证码</button>
                    </form>
                    <script src="/authorize/form.js" defer></script>
                    """.formatted(id, escape(email), id, escape(email));
        }
        showPage(exchange, status, notice, content);
    }

    private static void showPage(HttpExchange exchange, int status, String notice, String content) throws IOException {
        String page = """
                <!doctype html>
                <html lang="zh-CN">
                  <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1">
                    <title>登录 SlideBranch</title>
                    <link rel="stylesheet" href="/cloud-auth.css">
                  </head>
                  <body>
                    <main>
                      <a href="/">SlideBranch</a>
                      <h1>登录</h1>
                      <p>登录后返回 SlideBranch 工作台。</p>
                      <p role="status">%s</p>
                      %s
                    </main>
                  </body>
                </html>
                """.formatted(notice, content);
        CloudMain.send(exchange, status, "text/html; charset=utf-8", page.getBytes(StandardCharsets.UTF_8));
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }

    @Override
    public synchronized void close() throws SQLException {
        deliveries.shutdownNow();
        database.close();
    }
}
