package studio.slidebranch;

import java.util.LinkedHashMap;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class LayoutGeneration {
    private final Studio studio;
    private final Accounts accounts;
    private final PageLayouts layouts;
    private final LayoutModel model = new LayoutModel();

    LayoutGeneration(Studio studio, Accounts accounts, PageLayouts layouts) {
        this.studio = studio;
        this.accounts = accounts;
        this.layouts = layouts;
    }

    long generate(Accounts.User user, long slide, long expected, boolean replace) throws Exception {
        var prompt = studio.db.transaction(() -> input(user, slide, expected, replace));
        var result = model.generate(studio.settings.layoutModel(), prompt);
        return layouts.save(user, slide, expected, result, null);
    }

    private Map<String, Object> input(Accounts.User user, long slide, long expected, boolean replace) throws Exception {
        var page = studio.activeSlide(slide);
        long deck = number(page, "deck_id");
        accounts.projectAccess(user, deck).require(Accounts.Access.EDITOR);
        if (number(page, "edit_revision") != expected) {
            throw new Problem(409, "页面已经更新，请刷新后再生成。");
        }
        if (!replace && !"[]".equals(page.get("layout_json"))) {
            throw new Problem(409, "这页已有布局，请确认后再重新生成。");
        }
        if (page.get("content").toString().isBlank() && page.get("required_text").toString().isBlank()) {
            throw new Problem(400, "先填写这页的内容或必含文字。");
        }
        var prompt = new LinkedHashMap<String, Object>();
        for (String key : java.util.List.of("title", "page_type", "content", "required_text", "local_style")) {
            prompt.put(key, page.get(key));
        }
        prompt.put("project_style", studio.db.one("SELECT style FROM decks WHERE id=?", deck).get("style"));
        return prompt;
    }
}
