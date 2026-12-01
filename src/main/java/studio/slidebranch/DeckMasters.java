package studio.slidebranch;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.sql.SQLException;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class DeckMasters {
    private final Studio studio;
    private final Database db;
    private final Accounts accounts;
    private final PageLayouts layouts;

    DeckMasters(Studio studio, Accounts accounts, PageLayouts layouts) {
        this.studio = studio;
        db = studio.db;
        this.accounts = accounts;
        this.layouts = layouts;
    }

    Map<String, Object> read(Accounts.User user, long deck) throws Exception {
        return db.transaction(() -> {
            var access = accounts.projectAccess(user, deck);
            var row = activeDeck(deck);
            return Map.of("layers", JsonParser.parseString(master(row)),
                    "edit_revision", number(row, "master_revision"), "access", access.nameForApi());
        });
    }

    long save(Accounts.User user, long deck, long expected, JsonElement input) throws Exception {
        String next = PageLayouts.normalize(input, true).toString();
        return db.transaction(() -> {
            var row = editableDeck(user, deck);
            long revision = number(row, "master_revision");
            if (revision != expected) throw new Problem(409, "项目母版已更新，请重新打开后再编辑。");
            String previous = master(row);
            if (next.equals(previous)) return revision;
            layouts.requireAvailableAssets(null, next, previous);
            db.execute("UPDATE decks SET master_layout_json=?,master_revision=master_revision+1 WHERE id=?", next, deck);
            return revision + 1;
        });
    }

    int enableAll(Accounts.User user, long deck) throws Exception {
        return db.transaction(() -> {
            editableDeck(user, deck);
            var pages = db.rows("""
                    SELECT s.id,s.layout_json,n.asset_id FROM slides s LEFT JOIN image_nodes n
                        ON n.id=s.selected_node_id AND n.deleted_at IS NULL AND n.cleared_at IS NULL
                    WHERE s.deck_id=? AND s.deleted_at IS NULL AND s.use_master=0
                    """, deck);
            for (var page : pages) {
                String content = (String) page.get("layout_json");
                if (content.equals("[]") && page.get("asset_id") instanceof Number asset) {
                    content = PageLayouts.adoptedBackground(asset.longValue());
                }
                db.execute("UPDATE slides SET layout_json=?,use_master=1 WHERE id=?", content, page.get("id"));
            }
            return pages.size();
        });
    }

    Map<String, Object> image(Accounts.User user, long deck, Long version, long asset) throws Exception {
        return db.transaction(() -> {
            accounts.projectAccess(user, deck).require(Accounts.Access.VIEWER);
            var live = activeDeck(deck);
            var row = version == null ? live : db.one(
                    "SELECT master_layout_json FROM deck_versions WHERE id=? AND deck_id=?", version, deck);
            return layouts.referencedImage(master(row), asset);
        });
    }

    record RenderTarget(long pageRevision, long masterRevision, long position) {}

    long adoptRender(Accounts.User user, long slide, RenderTarget target, byte[] image) throws Exception {
        return db.transaction(() -> {
            var page = studio.activeSlide(slide);
            long deck = number(page, "deck_id");
            var project = editableDeck(user, deck);
            requireCurrentTarget(page, project, target);
            long node = studio.upload(slide, null, image);
            studio.select(slide, node);
            return node;
        });
    }

    private void requireCurrentTarget(Map<String, Object> page, Map<String, Object> deck, RenderTarget target)
            throws SQLException {
        if (number(page, "use_master") == 0 || number(page, "edit_revision") != target.pageRevision()
                || number(deck, "master_revision") != target.masterRevision()
                || PageLayouts.currentPosition(db, page) != target.position()) {
            throw new Problem(409, "母版、页面内容或页序已变化，请重新批量生成。");
        }
    }

    private Map<String, Object> editableDeck(Accounts.User user, long deck) throws SQLException {
        accounts.projectAccess(user, deck).require(Accounts.Access.EDITOR);
        return activeDeck(deck);
    }

    private Map<String, Object> activeDeck(long deck) throws SQLException {
        return db.one("SELECT master_layout_json,master_revision FROM decks WHERE id=? AND deleted_at IS NULL", deck);
    }

    private static String master(Map<String, Object> row) {
        return (String) row.get("master_layout_json");
    }
}
