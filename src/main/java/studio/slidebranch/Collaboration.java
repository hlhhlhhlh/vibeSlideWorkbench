package studio.slidebranch;

import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class Collaboration {
    private final Database db;
    private final Invitations invitations;

    record Client(Long accountId, boolean local) {
        long requireAccount() {
            if (accountId == null) {
                throw new Problem(401, "请先登录云端账号。");
            }
            return accountId;
        }

        Long newProjectOwner() {
            if (local) {
                return null;
            }
            return requireAccount();
        }
    }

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

    Collaboration(Database db, Invitations invitations) {
        this.db = db;
        this.invitations = invitations;
    }

    long identify(String email) throws SQLException {
        db.execute("""
                INSERT INTO workbench_identities(name,kind) VALUES(?,'cloud')
                ON CONFLICT(name COLLATE NOCASE) WHERE kind='cloud' DO NOTHING
                """, email);
        return number(db.one("SELECT id FROM workbench_identities WHERE kind='cloud' AND name=? COLLATE NOCASE", email), "id");
    }

    Access projectAccess(Client client, long deck) throws SQLException {
        var row = db.one("""
                SELECT d.owner_id,m.permission FROM decks d LEFT JOIN deck_members m
                ON m.deck_id=d.id AND m.user_id=? WHERE d.id=?
                """, client.accountId(), deck);
        var owner = (Number) row.get("owner_id");
        if (owner == null && client.local()) {
            return Access.OWNER;
        }
        if (owner != null && client.accountId() == null) {
            throw new Problem(401, "请登录云端账号后打开共享项目。");
        }
        if (owner != null && Long.valueOf(owner.longValue()).equals(client.accountId())) {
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
                SELECT a.name AS email,m.permission FROM deck_members m JOIN workbench_identities a ON a.id=m.user_id
                WHERE m.deck_id=? ORDER BY a.name COLLATE NOCASE
                """, deck);
    }

    void changeMember(Client actor, long deck, String email, String permission) throws Exception {
        long owner = actor.requireAccount();
        if (!List.of("editor", "viewer", "remove").contains(permission)) {
            throw new Problem(400, "请选择有效的项目权限。");
        }
        db.transaction(() -> {
            db.one("SELECT id FROM decks WHERE id=? AND owner_id=? AND deleted_at IS NULL", deck, owner);
            var matches = db.rows("SELECT id FROM workbench_identities WHERE kind='cloud' AND name=? COLLATE NOCASE", email);
            if (matches.isEmpty()) {
                throw new Problem(404, "此邮箱尚未登录过这个工作台，可以先发送邀请链接。");
            }
            long member = number(matches.getFirst(), "id");
            if (member == owner) {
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
}
