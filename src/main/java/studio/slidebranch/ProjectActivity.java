package studio.slidebranch;

import java.sql.SQLException;

final class ProjectActivity {
    enum Action {
        PAGE_ADDED, PAGE_DELETED, PAGE_RECOVERED, PAGE_RENAMED, PAGE_MOVED, REQUIREMENTS_CHANGED,
        IMAGE_ADOPTED, IMAGE_UNADOPTED, VERSION_SAVED, PAGE_RESTORED
    }

    private final Database db;

    ProjectActivity(Database db) {
        this.db = db;
    }

    void recordPage(Collaboration.Client user, long slide, Action action, Long version) throws SQLException {
        int inserted = db.execute("""
                INSERT INTO project_activity(actor_id,action,slide_id,page_number,page_title,version_id)
                SELECT ?, ?, s.id,
                    (SELECT COUNT(*) FROM slides p WHERE p.deck_id=s.deck_id AND p.deleted_at IS NULL
                        AND p.position<=s.position), s.title, ?
                FROM slides s WHERE s.id=? AND s.deleted_at IS NULL
                """, user.accountId(), action.name(), version, slide);
        if (inserted != 1) {
            throw new SQLException("Cannot record activity for a missing active page");
        }
    }

    void recordPage(Collaboration.Client user, long slide, Action action) throws SQLException {
        recordPage(user, slide, action, null);
    }

    void recordVersionSaved(Long author, long version) throws SQLException {
        db.execute("""
                INSERT INTO project_activity(actor_id,action,version_id) VALUES(?,?,?)
                """, author, Action.VERSION_SAVED.name(), version);
    }
}
