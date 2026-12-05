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
    private final Collaboration collaboration;
    private final ProjectActivity activity;

    ProjectPages(Studio studio, Collaboration collaboration, ProjectActivity activity) {
        this.studio = studio;
        db = studio.db;
        this.collaboration = collaboration;
        this.activity = activity;
    }

    long add(Collaboration.Client user, long deck, String title, Long after) throws Exception {
        return db.transaction(() -> {
            requireEditor(user, deck);
            long slide = studio.addSlide(deck, title, after);
            activity.recordPage(user, slide, PAGE_ADDED);
            return slide;
        });
    }

    void rename(Collaboration.Client user, long slide, String title) throws Exception {
        db.transaction(() -> {
            var page = editablePage(user, slide);
            if (!title.equals(page.get("title"))) {
                db.execute("UPDATE slides SET title=? WHERE id=?", title, slide);
                activity.recordPage(user, slide, PAGE_RENAMED);
            }
            return null;
        });
    }

    void move(Collaboration.Client user, long slide, Long position, String direction) throws Exception {
        db.transaction(() -> {
            editablePage(user, slide);
            boolean moved;
            if (position == null) {
                moved = studio.move(slide, direction);
            } else {
                moved = studio.moveTo(slide, position);
            }
            if (moved) {
                activity.recordPage(user, slide, PAGE_MOVED);
            }
            return null;
        });
    }

    void select(Collaboration.Client user, long slide, Long node) throws Exception {
        db.transaction(() -> {
            var page = editablePage(user, slide);
            studio.select(slide, node);
            Long previous = null;
            if (page.get("selected_node_id") instanceof Number selected) {
                previous = selected.longValue();
            }
            if (!Objects.equals(previous, node)) {
                if (node == null) {
                    activity.recordPage(user, slide, IMAGE_UNADOPTED);
                } else {
                    activity.recordPage(user, slide, IMAGE_ADOPTED);
                }
            }
            return null;
        });
    }

    long saveRequirements(Collaboration.Client user, long slide, Long expected, String type,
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

    private Map<String, Object> editablePage(Collaboration.Client user, long slide) throws SQLException {
        var page = studio.activeSlide(slide);
        requireEditor(user, number(page, "deck_id"));
        return page;
    }

    private void requireEditor(Collaboration.Client user, long deck) throws SQLException {
        collaboration.projectAccess(user, deck).require(Collaboration.Access.EDITOR);
    }
}
