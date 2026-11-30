"use strict";

const historyDialog = $("history-dialog");
const historyList = $("history-list");
const historyStatus = $("history-status");
const historyEditor = $("history-editor");
const historyFrom = $("history-from");
const historyUntil = $("history-until");
const historyMore = $("history-more");
const historyDate = new Intl.DateTimeFormat("zh-CN", { dateStyle: "long" });
const historyTime = new Intl.DateTimeFormat("zh-CN", { timeStyle: "medium", hour12: false });
const historyActions = {
    PAGE_ADDED: "新增页面",
    PAGE_DELETED: "删除页面",
    PAGE_RECOVERED: "从回收站恢复页面",
    PAGE_RENAMED: "重命名页面",
    PAGE_MOVED: "调整页面顺序",
    REQUIREMENTS_CHANGED: "编辑页面要求",
    IMAGE_ADOPTED: "采用图片",
    IMAGE_UNADOPTED: "取消采用图片",
    VERSION_SAVED: "保存版本",
    PAGE_RESTORED: "从历史版本恢复页面"
};
let historyContext;

function versionPath(deck, version) {
    const collection = "/decks/" + deck + "/versions";
    return version === undefined ? collection : collection + "/" + version;
}

function openProjectHistory(deck) {
    const previous = historyContext?.deck === deck ? historyContext : null;
    const filters = previous?.filters ?? { editor: "", from: "", until: "" };
    const context = { deck, filters, request: 0, editors: previous?.editors ?? [] };
    historyContext = context;
    renderHistoryEditors(context.editors, filters.editor);
    historyFrom.value = filters.from;
    historyUntil.value = filters.until;
    historyDialog.showModal();
    void loadProjectTimeline(context);
}

function renderHistoryEditors(editors, selected) {
    const options = editors.map((editor) => new Option(editor.name, String(editor.id)));
    historyEditor.replaceChildren(new Option("全部编辑者", ""), ...options);
    historyEditor.value = options.some((option) => option.value === selected) ? selected : "";
}

function utcHistoryTime(day, nextDay = false) {
    const date = new Date(day + "T00:00:00");
    if (nextDay) date.setDate(date.getDate() + 1);
    return date.toISOString().slice(0, 19).replace("T", " ");
}

function historyQuery(filters, before) {
    const params = new URLSearchParams();
    if (filters.editor) params.set("editor", filters.editor);
    if (filters.from) params.set("from", utcHistoryTime(filters.from));
    if (filters.until) params.set("until", utcHistoryTime(filters.until, true));
    if (before) params.set("before", before);
    return params.size ? "?" + params : "";
}

async function loadProjectTimeline(context, append = false) {
    if (append && (context.loading || !context.before)) return;
    const request = ++context.request;
    context.loading = true;
    historyMore.disabled = true;
    if (!append) {
        context.before = null;
        context.day = null;
        historyList.replaceChildren();
        historyMore.hidden = true;
    }
    historyStatus.textContent = "正在加载版本和编辑记录…";
    try {
        const path = "/decks/" + context.deck + "/timeline" + historyQuery(context.filters, context.before);
        const { entries, editors, nextBefore } = await api(path);
        if (!currentTimelineRequest(context, request)) return;
        context.editors = editors;
        renderHistoryEditors(editors, historyEditor.value);
        for (const entry of entries) appendHistoryEvent(context, entry);
        context.before = nextBefore;
        historyMore.hidden = nextBefore === null;
        historyStatus.textContent = historyList.childElementCount ? "" : "没有符合条件的版本或编辑记录。";
    } catch (error) {
        if (currentTimelineRequest(context, request)) historyStatus.textContent = error.message;
    } finally {
        if (currentTimelineRequest(context, request)) {
            context.loading = false;
            historyMore.disabled = false;
        }
    }
}

function currentTimelineRequest(context, request) {
    return historyContext === context && context.request === request && historyDialog.open;
}

function appendHistoryEvent(context, entry) {
    const date = new Date(entry.created_at.replace(" ", "T") + "Z");
    const day = historyDate.format(date);
    if (context.day !== day) {
        const group = element("section", undefined, "history-day");
        context.day = day;
        context.events = element("ol", undefined, "history-events");
        group.append(element("h3", day), context.events);
        historyList.append(group);
    }
    const item = element("li");
    const saved = entry.action === "VERSION_SAVED" && entry.version_id !== null;
    item.append(saved ? historyVersionEntry(context.deck, entry, date) : historyActivityEntry(entry, date));
    context.events.append(item);
}

function historyVersionEntry(deck, entry, date) {
    const control = button(undefined, () => visitHistoryVersion(deck, entry.version_id, control), "history-event history-version");
    control.append(element("strong", entry.version_name),
        element("small", [entry.actor, historyTime.format(date), entry.page_count + " 页"].join(" · "), "muted"),
        element("small", "查看对比 ›", "history-entry-action"));
    return control;
}

function historyActivityEntry(entry, date) {
    const item = element("div", undefined, "history-event history-edit");
    const details = [entry.actor, historyTime.format(date)];
    if (entry.page_number !== null) {
        details.push("第 " + entry.page_number + " 页" + (entry.page_title ? "「" + entry.page_title + "」" : ""));
    }
    if (entry.version_name !== null) details.push("版本「" + entry.version_name + "」");
    if (entry.action === "VERSION_SAVED") details.push("版本已删除");
    item.append(element("strong", historyActions[entry.action] ?? "项目操作"),
        element("small", details.join(" · "), "muted"));
    return item;
}

async function flushHistoryEdits(deck) {
    if (state.deck !== deck || !state.data || !canEditProject()) return;
    if (state.pendingSaves > 0) await state.saving;
    if (state.textDirty) await saveText();
}

async function visitHistoryVersion(deck, version, control) {
    control.disabled = true;
    try {
        await flushHistoryEdits(deck);
        if (!historyDialog.open || !control.isConnected) return;
        historyDialog.close();
        location.hash = "#/deck/" + deck + "/compare/" + version;
    } catch (error) {
        toast(error.message);
    } finally {
        control.disabled = false;
    }
}

$("history-button").onclick = () => {
    if (state.data) openProjectHistory(state.deck);
};

$("history-filters").onsubmit = (event) => {
    event.preventDefault();
    const filters = { editor: historyEditor.value, from: historyFrom.value, until: historyUntil.value };
    if (filters.from && filters.until && filters.from > filters.until) {
        historyStatus.textContent = "结束日期应在开始日期当天或之后。";
        return;
    }
    historyContext.filters = filters;
    void loadProjectTimeline(historyContext);
};

$("history-clear").onclick = () => {
    $("history-filters").reset();
    $("history-filters").requestSubmit();
};

historyMore.onclick = () => void loadProjectTimeline(historyContext, true);

$("history-save").onclick = () => {
    if (!state.data || !canEditProject()) return;
    const deck = state.deck;
    askName("保存项目版本", "", async (name) => {
        await flushHistoryEdits(deck);
        await api(versionPath(deck), "POST", { name });
        $("name-dialog").addEventListener("close", () => toast("已保存版本「" + name.trim() + "」"), { once: true });
    });
};

function copyProjectVersion(deck, version) {
    const suggested = (version.deck_title + " · " + version.name).slice(0, 100);
    askName("从历史版本创建副本", suggested, async (title) => {
        const result = await api(versionPath(deck, version.id) + "/copy", "POST", { title });
        location.hash = "#/deck/" + result.id;
    });
}

async function deleteProjectVersion(deck, version, control) {
    if (!window.confirm("删除版本「" + version.name + "」？此操作无法撤销。")) return;
    control.disabled = true;
    try {
        await api(versionPath(deck, version.id), "DELETE");
        location.hash = "#/deck/" + deck;
    } catch (error) {
        toast(error.message);
    } finally {
        control.disabled = false;
    }
}
