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
                SELECT invite_token_hash AS token_hash,invite_permission AS permission,invite_expires_at AS expires_at
                FROM decks WHERE id=? AND invite_expires_at>?
                """, deck, Instant.now().getEpochSecond());
        if (rows.isEmpty()) {
            return Map.of("active", false);
        }
        var row = rows.getFirst();
        return Map.of("active", true, "permission", row.get("permission"), "expires_at", row.get("expires_at"),
                "link_id", row.get("token_hash"));
    }

    Map<String, Object> issue(Collaboration.Client client, long deck, String permission, URI address) throws Exception {
        long owner = client.requireAccount();
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiration = Instant.now().plus(LIFETIME).getEpochSecond();
        String tokenHash = hash(token);
        db.transaction(() -> {
            if (client.local()) {
                db.execute("UPDATE decks SET owner_id=? WHERE id=? AND owner_id IS NULL AND deleted_at IS NULL",
                        owner, deck);
            }
            db.one("SELECT id FROM decks WHERE id=? AND owner_id=? AND deleted_at IS NULL", deck, owner);
            db.execute("""
                    UPDATE decks SET invite_token_hash=?,invite_permission=?,invite_expires_at=? WHERE id=?
                    """, tokenHash, permission, expiration, deck);
            return null;
        });
        return Map.of("url", address + "#/invite/" + token, "expires_at", expiration,
                "permission", permission, "link_id", tokenHash);
    }

    void revoke(long deck) throws SQLException {
        db.execute("UPDATE decks SET invite_expires_at=0 WHERE id=?", deck);
    }

    long accept(long account, String token) throws Exception {
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            throw invalidLink();
        }
        return db.transaction(() -> {
            var rows = db.rows("""
                    SELECT id,owner_id,invite_permission AS permission FROM decks
                    WHERE invite_token_hash=? AND invite_expires_at>? AND deleted_at IS NULL
                    """, hash(token), Instant.now().getEpochSecond());
            if (rows.isEmpty()) {
                throw invalidLink();
            }
            var row = rows.getFirst();
            long deck = number(row, "id");
            if (number(row, "owner_id") != account) {
                db.execute("""
                        INSERT INTO deck_members(deck_id,user_id,permission) VALUES(?,?,?)
                        ON CONFLICT(deck_id,user_id) DO UPDATE SET permission=excluded.permission
                        WHERE deck_members.permission='viewer' AND excluded.permission='editor'
                        """, deck, account, row.get("permission"));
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
