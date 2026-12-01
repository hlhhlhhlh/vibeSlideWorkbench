package studio.slidebranch;

import java.sql.SQLException;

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

    void recordPage(Accounts.User user, long slide, Action action, Version version) throws SQLException {
        int inserted = db.execute("""
                INSERT INTO project_activity(deck_id,actor_id,action,slide_id,page_number,page_title,version_id,version_name)
                SELECT s.deck_id, ?, ?, s.id,
                    (SELECT COUNT(*) FROM slides p WHERE p.deck_id=s.deck_id AND p.deleted_at IS NULL
                        AND p.position<=s.position), s.title, ?, ?
                FROM slides s WHERE s.id=? AND s.deleted_at IS NULL
                """, Accounts.id(user), action.name(), version == null ? null : version.id(),
                version == null ? null : version.name(), slide);
        if (inserted != 1) {
            throw new SQLException("Cannot record activity for a missing active page");
        }
    }

    void recordPage(Accounts.User user, long slide, Action action) throws SQLException {
        recordPage(user, slide, action, null);
    }

    void recordVersionSaved(Accounts.User user, long deck, long version, String name) throws SQLException {
        db.execute("""
                INSERT INTO project_activity(deck_id,actor_id,action,version_id,version_name) VALUES(?,?,?,?,?)
                """, deck, Accounts.id(user), Action.VERSION_SAVED.name(), version, name);
    }
}
