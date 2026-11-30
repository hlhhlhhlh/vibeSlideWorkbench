"use strict";

const historyDialog = $("history-dialog");
const historyList = $("history-list");
const historyDetails = $("history-details");
const historyStatus = $("history-status");
const historyFieldLabels = {
    position: "页序", title: "标题", page_type: "页面类型", required_text: "必含文字",
    content: "内容要求", local_style: "本页风格", asset_id: "采用图"
};
let projectHistory;

$("history-button").onclick = () => {
    if (!state.data) return;
    const context = { deck: state.deck, access: state.data.access, versions: [], selected: null, compare: "", request: 0 };
    projectHistory = context;
    $("history-save").hidden = context.access === "viewer";
    historyList.replaceChildren();
    historyDetails.replaceChildren();
    historyDialog.showModal();
    void loadProjectVersions(context);
};

function isOpenHistory(context) {
    return projectHistory === context && historyDialog.open && state.deck === context.deck;
}

function versionPath(context, version) {
    const collection = "/decks/" + context.deck + "/versions";
    return version === undefined ? collection : collection + "/" + version;
}

async function loadProjectVersions(context, preferred = context.selected) {
    if (!isOpenHistory(context)) return;
    historyStatus.textContent = "正在加载版本…";
    try {
        const { versions } = await api(versionPath(context));
        if (!isOpenHistory(context)) return;
        context.versions = versions;
        historyStatus.textContent = versions.length ? "" : "还没有保存项目版本。";
        context.selected = versions.some((version) => version.id === preferred) ? preferred : versions[0]?.id;
        context.compare = "";
        renderProjectVersionList(context);
        await loadProjectVersion(context);
    } catch (error) {
        if (isOpenHistory(context)) historyStatus.textContent = error.message;
    }
}

function renderProjectVersionList(context) {
    historyList.replaceChildren();
    for (const version of context.versions) {
        const entry = button(undefined, () => {
            context.selected = version.id;
            context.compare = "";
            for (const control of historyList.children) {
                control.setAttribute("aria-pressed", String(control === entry));
            }
            void loadProjectVersion(context);
        }, "history-version");
        entry.setAttribute("aria-pressed", String(version.id === context.selected));
        entry.append(element("strong", version.name),
            element("small", version.author + " · " + formatTime(version.created_at) + " · " + version.page_count + " 页", "muted"));
        historyList.append(entry);
    }
}

async function loadProjectVersion(context) {
    if (!isOpenHistory(context)) return;
    const request = ++context.request;
    historyDetails.replaceChildren();
    if (!context.selected) return;
    const status = element("p", "正在加载版本内容…", "muted");
    historyDetails.append(status);
    try {
        const suffix = context.compare ? "?compare=" + context.compare : "";
        const detail = await api(versionPath(context, context.selected) + suffix);
        if (isOpenHistory(context) && request === context.request) renderProjectVersion(context, detail);
    } catch (error) {
        if (isOpenHistory(context) && request === context.request) status.textContent = error.message;
    }
}

function renderProjectVersion(context, { version, pages, comparison }) {
    const heading = element("div", undefined, "history-detail-heading");
    heading.append(element("h3", version.name),
        element("p", version.deck_title + " · " + version.author + " · " + formatTime(version.created_at), "muted"));
    const actions = element("div", undefined, "history-actions");
    if (context.access !== "viewer") {
        actions.append(button("创建可编辑副本", () => copyProjectVersion(context, version), "ghost"));
    }
    if (context.access === "owner") {
        const remove = button("删除版本", () => deleteProjectVersion(context, version, remove), "ghost danger");
        actions.append(remove);
    }
    historyDetails.replaceChildren(heading, actions, renderHistoryComparison(context, comparison));
    const snapshot = element("section", undefined, "history-snapshot");
    snapshot.append(element("h4", "版本内容"));
    if (version.deck_style) snapshot.append(element("p", version.deck_style, "history-project-style muted"));
    if (!pages.length) snapshot.append(element("p", "该版本没有页面。", "muted"));
    for (const page of pages) snapshot.append(renderHistoryPage(context, version, page));
    historyDetails.append(snapshot);
}

function renderHistoryComparison(context, comparison) {
    const section = element("section", undefined, "history-comparison");
    const field = element("label", undefined, "history-compare-field");
    const select = element("select");
    select.setAttribute("aria-label", "对比目标");
    select.append(versionOption("", "当前稿"));
    for (const version of context.versions) {
        if (version.id !== context.selected) select.append(versionOption(version.id, version.name));
    }
    select.value = context.compare;
    select.onchange = () => {
        context.compare = select.value;
        void loadProjectVersion(context);
    };
    field.append(element("span", "对比目标"), select);
    section.append(field);
    const summary = element("ul", undefined, "history-changes");
    if (comparison.titleChanged) summary.append(element("li", "项目标题已变更"));
    if (comparison.styleChanged) summary.append(element("li", "项目风格已变更"));
    for (const change of comparison.changes) summary.append(element("li", describeVersionChange(change)));
    section.append(summary.childElementCount ? summary : element("p", "与「" + comparison.target + "」一致。", "muted"));
    return section;
}

function versionOption(id, label) {
    const option = element("option", label);
    option.value = String(id);
    return option;
}

function describeVersionChange(change) {
    const position = change.after ?? change.before;
    const title = change.title ? "「" + change.title + "」" : "";
    if (change.kind === "added") return "新增第 " + position + " 页 " + title;
    if (change.kind === "removed") return "移除原第 " + position + " 页 " + title;
    const location = change.before === change.after ? "第 " + position + " 页" : "第 " + change.before + " 页 → 第 " + position + " 页";
    return location + " " + title + " · " + change.fields.map((field) => historyFieldLabels[field]).join("、");
}

function renderHistoryPage(context, version, page) {
    const card = element("details", undefined, "history-page");
    const name = "第 " + page.position + " 页" + (page.title ? " · " + page.title : "");
    card.append(element("summary", name + " · " + page.page_type));
    if (page.asset_id !== null) {
        const path = "/api" + versionPath(context, version.id) + "/images/" + page.source_slide_id;
        const link = element("a", undefined, "history-page-image");
        link.href = path + "/image";
        link.target = "_blank";
        link.rel = "noopener";
        const image = element("img");
        image.alt = name + "的采用图";
        image.loading = "lazy";
        image.src = path + "/thumbnail";
        link.append(image);
        card.append(link);
    }
    for (const [label, key] of [["必含文字", "required_text"], ["内容要求", "content"], ["本页风格", "local_style"]]) {
        if (!page[key]) continue;
        card.append(element("strong", label), element("p", page[key], "history-page-text"));
    }
    return card;
}

$("history-save").onclick = () => {
    const context = projectHistory;
    if (!context || !isOpenHistory(context)) return;
    askName("保存项目版本", "", async (name) => {
        await saveText();
        const result = await api(versionPath(context), "POST", { name });
        await loadProjectVersions(context, result.id);
    });
};

function copyProjectVersion(context, version) {
    const title = (version.deck_title + " · " + version.name).slice(0, 100);
    askName("从历史版本创建副本", title, async (title) => {
        await saveText();
        const result = await api(versionPath(context, version.id) + "/copy", "POST", { title });
        if (isOpenHistory(context)) historyDialog.close();
        location.hash = "#/deck/" + result.id;
    });
}

async function deleteProjectVersion(context, version, control) {
    if (!window.confirm("删除版本「" + version.name + "」？此操作无法撤销。")) return;
    control.disabled = true;
    try {
        await api(versionPath(context, version.id), "DELETE");
        if (isOpenHistory(context)) await loadProjectVersions(context);
    } catch (error) {
        if (isOpenHistory(context)) historyStatus.textContent = error.message;
    } finally {
        control.disabled = false;
    }
}
