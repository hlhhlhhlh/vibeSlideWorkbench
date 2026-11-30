package studio.slidebranch;

import com.sun.net.httpserver.HttpExchange;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import static studio.slidebranch.Database.number;

final class Accounts {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SESSION_SECONDS = 8 * 60 * 60;
    static final int MIN_PASSWORD_LENGTH = 15;
    private static final Pattern COMMON_PASSWORD = Pattern.compile(
            "(?:password|passw0rd|qwerty(?:uiop(?:asdfghjkl)?)?|letmein|admin|welcome|iloveyou)[0-9\\p{Punct}]*");
    private static final Pattern REPEATED_PASSWORD = Pattern.compile("(?s)(.{1,4})\\1+");
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final LoginThrottle loginThrottle = new LoginThrottle(Clock.systemUTC());
    private final Database db;
    private final Invitations invitations;

    record User(long id, String username, boolean workspaceAdmin) {}

    private record Session(User user, Instant expires) {}

    enum Access {
        OWNER, EDITOR, VIEWER;

        void require(Access minimum) {
            if (ordinal() > minimum.ordinal()) {
                throw new Problem(403, "你没有执行此项目操作的权限。");
            }
        }

        String nameForApi() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    Accounts(Database db, Invitations invitations) {
        this.db = db;
        this.invitations = invitations;
    }

    boolean enabled() throws SQLException {
        return !db.rows("SELECT 1 FROM users LIMIT 1").isEmpty();
    }

    User register(String username, String password) throws Exception {
        String name = username.toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9_]{3,32}")) {
            throw new Problem(400, "用户名须为 3–32 位字母、数字或下划线。");
        }
        validateNewPassword(name, password);
        byte[] salt = random(16);
        String hash = encode(salt) + ":" + encode(derive(password, salt));
        return db.transaction(() -> {
            if (!db.rows("SELECT id FROM users WHERE username=?", name).isEmpty()) {
                throw new Problem(409, "用户名已存在。");
            }
            boolean first = !enabled();
            long id = db.insert("INSERT INTO users(username,password_hash,workspace_admin) VALUES(?,?,?)",
                    name, hash, first ? 1 : 0);
            if (first) {
                db.execute("UPDATE decks SET owner_id=? WHERE owner_id IS NULL", id);
            }
            return new User(id, name, first);
        });
    }

    private static void validateNewPassword(String username, String password) {
        if (password.codePointCount(0, password.length()) < MIN_PASSWORD_LENGTH || password.length() > 128) {
            throw new Problem(400, "注册密码须至少有 " + MIN_PASSWORD_LENGTH + " 个字符，且不超过 128。");
        }
        String normalized = password.strip().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.equals(username)
                || COMMON_PASSWORD.matcher(normalized).matches()
                || REPEATED_PASSWORD.matcher(normalized).matches()
                || "123456789012345678901234567890".contains(normalized)
                || "abcdefghijklmnopqrstuvwxyz".contains(normalized)) {
            throw new Problem(400, "密码太容易猜到。请换用一组较长、彼此无关的词，或使用随机生成的密码。");
        }
    }

    User login(HttpExchange exchange, String username, String password) throws Exception {
        var attempt = loginThrottle.begin(exchange, username.toLowerCase(Locale.ROOT));
        var result = LoginThrottle.Result.ABORTED;
        try {
            var user = verifyCredentials(username, password);
            if (user == null) {
                result = LoginThrottle.Result.FAILED;
                throw new Problem(401, "用户名或密码错误。");
            }
            result = LoginThrottle.Result.SUCCEEDED;
            return user;
        } finally {
            loginThrottle.finish(attempt, result);
        }
    }

    private User verifyCredentials(String username, String password) throws SQLException, GeneralSecurityException {
        var results = db.rows("SELECT * FROM users WHERE username=?", username);
        var row = results.isEmpty() ? Map.<String, Object>of() : results.getFirst();
        String stored = (String) row.get("password_hash");
        byte[] salt = new byte[16];
        byte[] expected = new byte[32];
        if (stored != null) {
            var parts = stored.split(":", 2);
            salt = Base64.getUrlDecoder().decode(parts[0]);
            expected = Base64.getUrlDecoder().decode(parts[1]);
        }
        if (!MessageDigest.isEqual(expected, derive(password, salt)) || stored == null) {
            return null;
        }
        return new User(number(row, "id"), (String) row.get("username"), number(row, "workspace_admin") == 1);
    }

    User current(HttpExchange exchange) {
        String token = sessionToken(exchange);
        var session = token == null ? null : sessions.get(token);
        if (session == null) {
            return null;
        }
        if (!session.expires().isAfter(Instant.now())) {
            sessions.remove(token, session);
            return null;
        }
        return session.user();
    }

    User requireSessionIfEnabled(HttpExchange exchange) throws SQLException {
        var user = current(exchange);
        if (user == null && enabled()) {
            throw new Problem(401, "请先登录。");
        }
        return user;
    }

    void startSession(HttpExchange exchange, User user) {
        revokeSession(exchange);
        Instant now = Instant.now();
        sessions.values().removeIf(session -> !session.expires().isAfter(now));
        String token = encode(random(32));
        sessions.put(token, new Session(user, now.plusSeconds(SESSION_SECONDS)));
        setCookie(exchange, token, SESSION_SECONDS);
    }

    void endSession(HttpExchange exchange) {
        revokeSession(exchange);
        setCookie(exchange, "", 0);
    }

    Access projectAccess(User user, long deck) throws SQLException {
        Long userId = id(user);
        var row = db.one("""
                SELECT d.owner_id,m.permission FROM decks d LEFT JOIN deck_members m
                ON m.deck_id=d.id AND m.user_id=? WHERE d.id=?
                AND (? IS NOT NULL OR NOT EXISTS (SELECT 1 FROM users))
                """, userId, deck, userId);
        if (userId == null || userId.equals(ownerId(row))) {
            return Access.OWNER;
        }
        String permission = (String) row.get("permission");
        if (permission == null) {
            throw new Problem(404, "演示稿不存在。");
        }
        return Access.valueOf(permission.toUpperCase(Locale.ROOT));
    }

    List<Map<String, Object>> members(long deck) throws SQLException {
        return db.rows("""
                SELECT u.username,m.permission FROM deck_members m JOIN users u ON u.id=m.user_id
                WHERE m.deck_id=? ORDER BY u.username
                """, deck);
    }

    void changeMember(User actor, long deck, String username, String permission) throws Exception {
        if (actor == null) {
            throw new Problem(403, "请先注册账号以启用共享。");
        }
        if (!List.of("editor", "viewer", "remove").contains(permission)) {
            throw new Problem(400, "请选择有效的项目权限。");
        }
        db.transaction(() -> {
            projectAccess(actor, deck).require(Access.OWNER);
            var project = db.one("SELECT owner_id FROM decks WHERE id=? AND deleted_at IS NULL", deck);
            Long member = number(db.one("SELECT id FROM users WHERE username=?", username), "id");
            if (member.equals(ownerId(project))) {
                throw new Problem(409, "项目所有者已有管理权限。");
            }
            if (permission.equals("remove")) {
                if (db.execute("DELETE FROM deck_members WHERE deck_id=? AND user_id=?", deck, member) > 0) {
                    invitations.revoke(deck);
                }
            } else {
                if (permission.equals("viewer") && !db.rows("""
                        SELECT 1 FROM deck_members WHERE deck_id=? AND user_id=? AND permission='editor'
                        """, deck, member).isEmpty()) {
                    invitations.revoke(deck);
                }
                db.execute("""
                        INSERT INTO deck_members(deck_id,user_id,permission) VALUES(?,?,?)
                        ON CONFLICT(deck_id,user_id) DO UPDATE SET permission=excluded.permission
                        """, deck, member, permission);
            }
            return null;
        });
    }

    static Long id(User user) {
        return user == null ? null : user.id();
    }

    private static Long ownerId(Map<String, Object> row) {
        var owner = (Number) row.get("owner_id");
        return owner == null ? null : owner.longValue();
    }

    private void revokeSession(HttpExchange exchange) {
        String token = sessionToken(exchange);
        if (token != null) {
            sessions.remove(token);
        }
    }

    private static String cookieName(HttpExchange exchange) {
        return "slidebranch_account_" + exchange.getLocalAddress().getPort();
    }

    private static void setCookie(HttpExchange exchange, String token, int seconds) {
        exchange.getResponseHeaders().set("Set-Cookie", cookieName(exchange) + "=" + token
                + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + seconds);
    }

    private static String sessionToken(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Cookie");
        if (header != null) {
            String prefix = cookieName(exchange) + "=";
            for (String cookie : header.split(";")) {
                String item = cookie.strip();
                if (item.startsWith(prefix)) {
                    return item.substring(prefix.length());
                }
            }
        }
        return null;
    }

    private static byte[] derive(String password, byte[] salt) throws GeneralSecurityException {
        var spec = new PBEKeySpec(password.toCharArray(), salt, 600_000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] random(int length) {
        byte[] value = new byte[length];
        RANDOM.nextBytes(value);
        return value;
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
