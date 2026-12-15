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

    void rename(Collaboration.Client user, long slide, String title, Long expected) throws Exception {
        db.transaction(() -> {
            var page = editablePage(user, slide);
            long revision = expectedVersion(page, expected, "edit_revision");
            if (db.execute("UPDATE slides SET title=? WHERE id=? AND edit_revision=? AND deleted_at IS NULL",
                    title, slide, revision) != 1) {
                throw new Problem(409, "页面已更新，请关闭弹窗并核对最新标题后重试。");
            }
            if (!title.equals(page.get("title"))) {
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

    void select(Collaboration.Client user, long slide, Long node, Long expected) throws Exception {
        db.transaction(() -> {
            var page = editablePage(user, slide);
            studio.select(slide, node, expectedVersion(page, expected, "edit_revision"));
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
            long revision = studio.saveRequirements(slide, expectedVersion(page, expected, "requirements_revision"),
                    type, text, content, style);
            if (revision != number(page, "requirements_revision")) {
                activity.recordPage(user, slide, REQUIREMENTS_CHANGED);
            }
            return revision;
        });
    }

    private static long expectedVersion(Map<String, Object> page, Long expected, String field) {
        if (expected != null) return expected;
        // Older scripts can edit unshared projects on the host. Shared edits must carry the version seen.
        if (page.get("owner_id") != null) {
            throw new Problem(400, "编辑共享项目需要页面版本号，请刷新工作台。");
        }
        return number(page, field);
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
