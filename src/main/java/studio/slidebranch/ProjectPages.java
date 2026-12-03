package studio.slidebranch;

import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;
import static studio.slidebranch.Database.number;
import static studio.slidebranch.ProjectActivity.Action.IMAGE_ADOPTED;
import static studio.slidebranch.ProjectActivity.Action.IMAGE_UNADOPTED;
import static studio.slidebranch.ProjectActivity.Action.PAGE_ADDED;
import static studio.slidebranch.ProjectActivity.Action.PAGE_MOVED;
import static studio.slidebranch.ProjectActivity.Action.PAGE_RENAMED;
import static studio.slidebranch.ProjectActivity.Action.REQUIREMENTS_CHANGED;

final class ProjectPages {
    private final Studio studio;
    private final Database db;
    private final Accounts accounts;
    private final ProjectActivity activity;
    private final LayoutOptions layoutOptions;

    ProjectPages(Studio studio, Accounts accounts, ProjectActivity activity, LayoutOptions layoutOptions) {
        this.studio = studio;
        db = studio.db;
        this.accounts = accounts;
        this.activity = activity;
        this.layoutOptions = layoutOptions;
    }

    long add(Accounts.User user, long deck, String title, Long after) throws Exception {
        return db.transaction(() -> {
            requireEditor(user, deck);
            long slide = studio.addSlide(deck, title, after);
            activity.recordPage(user, slide, PAGE_ADDED);
            return slide;
        });
    }

    void rename(Accounts.User user, long slide, String title) throws Exception {
        db.transaction(() -> {
            var page = editablePage(user, slide);
            if (!title.equals(page.get("title"))) {
                db.execute("UPDATE slides SET title=? WHERE id=?", title, slide);
                activity.recordPage(user, slide, PAGE_RENAMED);
            }
            return null;
        });
    }

    void move(Accounts.User user, long slide, Long position, String direction) throws Exception {
        db.transaction(() -> {
            editablePage(user, slide);
            boolean moved = position == null ? studio.move(slide, direction) : studio.moveTo(slide, position);
            if (moved) activity.recordPage(user, slide, PAGE_MOVED);
            return null;
        });
    }

    void select(Accounts.User user, long slide, Long node, Long expected) throws Exception {
        db.transaction(() -> {
            var page = editablePage(user, slide);
            layoutOptions.adopt(page, node, expected);
            Object previous = page.get("selected_node_id");
            Long selected = previous == null ? null : ((Number) previous).longValue();
            if (!Objects.equals(selected, node)) {
                activity.recordPage(user, slide, node == null ? IMAGE_UNADOPTED : IMAGE_ADOPTED);
            }
            return null;
        });
    }

    long saveRequirements(Accounts.User user, long slide, Long expected, String type,
            String text, String content, String style) throws Exception {
        return db.transaction(() -> {
            var page = editablePage(user, slide);
            long revision = studio.saveRequirements(slide, expected, type, text, content, style);
            if (revision != number(page, "requirements_revision")) {
                activity.recordPage(user, slide, REQUIREMENTS_CHANGED);
            }
            return revision;
        });
    }

    private Map<String, Object> editablePage(Accounts.User user, long slide) throws SQLException {
        var page = studio.activeSlide(slide);
        requireEditor(user, number(page, "deck_id"));
        return page;
    }

    private void requireEditor(Accounts.User user, long deck) throws SQLException {
        accounts.projectAccess(user, deck).require(Accounts.Access.EDITOR);
    }
}
