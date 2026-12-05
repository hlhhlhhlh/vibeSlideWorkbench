package studio.slidebranch;

import java.sql.SQLException;
import static studio.slidebranch.Database.number;

final class ProjectActivity {
    enum Action {
        PAGE_ADDED, PAGE_DELETED, PAGE_RECOVERED, PAGE_RENAMED, PAGE_MOVED, REQUIREMENTS_CHANGED,
        IMAGE_ADOPTED, IMAGE_UNADOPTED, VERSION_SAVED, PAGE_RESTORED
    }

    record Version(long id, String name) {}

    private final Database db;

    ProjectActivity(Database db) {
        this.db = db;
    }

    Long authorId(Collaboration.Client user) throws SQLException {
        Long accountId = user.accountId();
        if (accountId == null) {
            return null;
        }
        db.execute("""
                INSERT INTO project_history_authors(name,account_id)
                SELECT email,id FROM cloud_accounts WHERE id=?
                ON CONFLICT(account_id) DO NOTHING
                """, accountId);
        return number(db.one("SELECT id FROM project_history_authors WHERE account_id=?", accountId), "id");
    }

    void recordPage(Collaboration.Client user, long slide, Action action, Version version) throws SQLException {
        Long versionId = null;
        String versionName = null;
        if (version != null) {
            versionId = version.id();
            versionName = version.name();
        }
        int inserted = db.execute("""
                INSERT INTO project_activity(deck_id,actor_id,action,slide_id,page_number,page_title,version_id,version_name)
                SELECT s.deck_id, ?, ?, s.id,
                    (SELECT COUNT(*) FROM slides p WHERE p.deck_id=s.deck_id AND p.deleted_at IS NULL
                        AND p.position<=s.position), s.title, ?, ?
                FROM slides s WHERE s.id=? AND s.deleted_at IS NULL
                """, authorId(user), action.name(), versionId, versionName, slide);
        if (inserted != 1) {
            throw new SQLException("Cannot record activity for a missing active page");
        }
    }

    void recordPage(Collaboration.Client user, long slide, Action action) throws SQLException {
        recordPage(user, slide, action, null);
    }

    void recordVersionSaved(Long author, long deck, long version, String name) throws SQLException {
        db.execute("""
                INSERT INTO project_activity(deck_id,actor_id,action,version_id,version_name) VALUES(?,?,?,?,?)
                """, deck, author, Action.VERSION_SAVED.name(), version, name);
    }
}
