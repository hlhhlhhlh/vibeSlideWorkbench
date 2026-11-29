package studio.slidebranch;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class Invitations {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration LIFETIME = Duration.ofHours(24);
    private final Database db;

    Invitations(Database db) {
        this.db = db;
    }

    Map<String, Object> status(long deck) throws SQLException {
        var rows = db.rows("""
                SELECT token_hash,permission,expires_at FROM deck_invites WHERE deck_id=? AND expires_at>?
                """, deck, Instant.now().getEpochSecond());
        if (rows.isEmpty()) {
            return Map.of("active", false);
        }
        var row = rows.getFirst();
        return Map.of("active", true, "permission", row.get("permission"), "expires_at", row.get("expires_at"),
                "link_id", row.get("token_hash"));
    }

    Map<String, Object> issue(long deck, String permission, URI address) throws Exception {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiration = Instant.now().plus(LIFETIME).getEpochSecond();
        String tokenHash = hash(token);
        db.transaction(() -> {
            db.one("SELECT id FROM decks WHERE id=? AND deleted_at IS NULL", deck);
            db.execute("""
                    INSERT INTO deck_invites(deck_id,token_hash,permission,expires_at) VALUES(?,?,?,?)
                    ON CONFLICT(deck_id) DO UPDATE SET token_hash=excluded.token_hash,
                        permission=excluded.permission,expires_at=excluded.expires_at
                    """, deck, tokenHash, permission, expiration);
            return null;
        });
        return Map.of("url", address + "#/invite/" + token, "expires_at", expiration,
                "permission", permission, "link_id", tokenHash);
    }

    void revoke(long deck) throws SQLException {
        db.execute("DELETE FROM deck_invites WHERE deck_id=?", deck);
    }

    long accept(Accounts.User user, String token) throws Exception {
        if (user == null) {
            throw new Problem(401, "请先登录再接受邀请。");
        }
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            throw invalidLink();
        }
        return db.transaction(() -> {
            var rows = db.rows("""
                    SELECT d.id,d.owner_id,i.permission FROM deck_invites i
                    JOIN decks d ON d.id=i.deck_id
                    WHERE i.token_hash=? AND i.expires_at>? AND d.deleted_at IS NULL
                    """, hash(token), Instant.now().getEpochSecond());
            if (rows.isEmpty()) {
                throw invalidLink();
            }
            var row = rows.getFirst();
            long deck = number(row, "id");
            if (number(row, "owner_id") != user.id()) {
                db.execute("""
                        INSERT INTO deck_members(deck_id,user_id,permission) VALUES(?,?,?)
                        ON CONFLICT(deck_id,user_id) DO UPDATE SET permission=excluded.permission
                        WHERE deck_members.permission='viewer' AND excluded.permission='editor'
                        """, deck, user.id(), row.get("permission"));
            }
            return deck;
        });
    }

    private static Problem invalidLink() {
        return new Problem(404, "邀请链接无效、已过期或已撤销。");
    }

    private static String hash(String token) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.US_ASCII)));
    }
}
