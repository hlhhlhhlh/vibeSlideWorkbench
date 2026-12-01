"use strict";

const compareStatus = $("compare-status");
const compareWorkarea = $("compare-workarea");
const comparePageList = $("compare-pages");
const comparePageContent = $("compare-page-content");
const compareOnlyChanges = $("compare-changed-only");
const compareTarget = $("compare-target");
const compareRestorePage = $("compare-restore-page");
const compareLabels = { added: "新增", removed: "删除", changed: "修改", unchanged: "未变化" };
const compareFields = [
    ["title", "标题"], ["page_type", "页面类型"], ["required_text", "必含文字"],
    ["content", "内容要求"], ["local_style", "本页风格"]
];
let historyComparison;

async function openHistoryComparison(deck, version) {
    const context = { deck, version, target: "", page: null, request: 0, restoring: false };
    historyComparison = context;
    $("compare-back").href = "#/deck/" + deck;
    $("compare-title").textContent = "版本对比";
    $("compare-version-label").textContent = "";
    $("compare-copy").hidden = true;
    $("compare-delete").hidden = true;
    compareWorkarea.hidden = true;
    compareOnlyChanges.checked = true;
    document.title = "版本对比 · SlideBranch";
    await loadHistoryComparison(context);
}

function closeHistoryComparison() {
    historyComparison = null;
}

async function loadHistoryComparison(context) {
    const request = ++context.request;
    const suffix = context.target ? "?compare=" + context.target : "";
    compareStatus.textContent = "正在加载版本对比…";
    compareWorkarea.hidden = true;
    try {
        const [detail, { versions }] = await Promise.all([
            api(versionPath(context.deck, context.version) + suffix),
            api(versionPath(context.deck))
        ]);
        if (historyComparison !== context || request !== context.request) return;
        context.detail = detail;
        context.pairs = alignHistoryPages(detail);
        if (request === 1 && detail.comparison.changes.length === 0) compareOnlyChanges.checked = false;
        displayHistoryComparison(context, versions);
    } catch (error) {
        if (historyComparison === context && request === context.request) compareStatus.textContent = error.message;
    }
}

function alignHistoryPages({ pages, target, comparison }) {
    const previous = new Map(pages.map((page) => [page.source_slide_id, page]));
    const current = new Map(target.pages.map((page) => [page.source_slide_id, page]));
    const changes = new Map(comparison.changes.map((change) => [change.slideId, change]));
    const ids = new Set([...current.keys(), ...previous.keys()]);
    return [...ids].map((id) => ({
        id, previous: previous.get(id), current: current.get(id), change: changes.get(id)
    }));
}

function displayHistoryComparison(context, versions) {
    const { version, target, comparison, access } = context.detail;
    $("compare-title").textContent = target.title;
    $("compare-version-label").textContent = version.name + " · " + version.author + " · " + formatTime(version.created_at);
    document.title = target.title + " · 版本对比";
    $("compare-copy").hidden = access === "viewer";
    $("compare-delete").hidden = access !== "owner";
    compareTarget.replaceChildren(compareOption("", "当前稿"),
        ...versions.filter((entry) => entry.id !== version.id).map((entry) => compareOption(entry.id, entry.name)));
    compareTarget.value = context.target;
    displayCompareCounts(comparison.changes);
    displayProjectDifferences(version, target, comparison, context.deck);
    displayCompareNavigation(context);
    compareStatus.textContent = "";
    compareWorkarea.hidden = false;
}

function compareOption(value, label) {
    const option = element("option", label);
    option.value = String(value);
    return option;
}

function displayCompareCounts(changes) {
    const counts = { added: 0, removed: 0, changed: 0 };
    for (const change of changes) counts[change.kind]++;
    const summary = $("compare-counts");
    summary.replaceChildren(...Object.entries(counts).map(([kind, count]) => compareBadge(kind, compareLabels[kind] + " " + count)));
}

function compareBadge(kind, label = compareLabels[kind]) {
    const badge = element("span", label, "compare-badge");
    badge.dataset.change = kind;
    return badge;
}

function displayProjectDifferences(version, target, comparison, deck) {
    const section = $("compare-project-fields");
    section.replaceChildren();
    if (!comparison.titleChanged && !comparison.styleChanged && !comparison.masterChanged) return;
    const panel = element("details", undefined, "compare-project-change");
    panel.append(element("summary", "项目设置有变更"));
    if (comparison.titleChanged) panel.append(compareTextRow("项目标题", version.deck_title, target.title));
    if (comparison.styleChanged) panel.append(compareTextRow("项目风格", version.deck_style, target.style));
    if (comparison.masterChanged) panel.append(compareSharedMaster(deck, version, target));
    section.append(panel);
}

function compareSharedMaster(deck, version, target) {
    const section = element("section", undefined, "compare-field");
    const columns = element("div", undefined, "compare-pair");
    for (const [json, id] of [[version.master_layout_json, version.id], [target.masterLayout, target.versionId]]) {
        const layers = JSON.parse(json);
        columns.append(layers.length ? pageLayoutPreview({ position: 1 }, [], deck, id, layers)
            : element("p", "没有项目母版", "muted"));
    }
    section.append(element("h3", "项目母版"), columns);
    return section;
}

function displayCompareNavigation(context) {
    const pairs = compareOnlyChanges.checked ? context.pairs.filter((pair) => pair.change) : context.pairs;
    if (!pairs.some((pair) => pair.id === context.page)) context.page = pairs[0]?.id ?? null;
    comparePageList.replaceChildren(...pairs.map((pair) => compareNavEntry(context, pair)));
    if (!pairs.length) {
        comparePageList.append(element("p", compareOnlyChanges.checked ? "没有变更的页面。" : "两个版本都没有页面。", "muted"));
    }
    showCompareSelection(context, pairs.find((pair) => pair.id === context.page));
}

function compareNavEntry(context, pair) {
    const control = button(undefined, () => showCompareSelection(context, pair), "compare-page-button");
    control.dataset.page = pair.id;
    const { previous, current, change } = pair;
    const title = "第 " + (current ?? previous).position + " 页";
    control.setAttribute("aria-label", title + " " + compareLabels[change?.kind ?? "unchanged"]);
    if (previous && current && previous.position !== current.position) {
        control.title = "原第 " + previous.position + " 页，现第 " + current.position + " 页";
    }
    const thumbnail = element("span", undefined, "compare-nav-preview");
    const page = current?.asset_id != null ? current : previous;
    const version = page === current ? context.detail.target.versionId : context.detail.version.id;
    if (page?.asset_id != null) {
        const image = element("img");
        image.alt = "";
        image.loading = "lazy";
        image.onerror = () => thumbnail.replaceChildren(icon("image"));
        image.src = compareImagePath(context.deck, version, page) + "/thumbnail";
        thumbnail.append(image);
    } else {
        thumbnail.append(icon("image"));
    }
    control.append(thumbnail, element("strong", title), compareBadge(change?.kind ?? "unchanged"));
    return control;
}

function showCompareSelection(context, pair) {
    context.page = pair?.id ?? null;
    for (const control of comparePageList.querySelectorAll("button[data-page]")) {
        control.setAttribute("aria-pressed", String(Number(control.dataset.page) === context.page));
    }
    comparePageContent.replaceChildren();
    compareRestorePage.hidden = !canRestoreComparedPage(context, pair);
    compareRestorePage.disabled = context.restoring;
    if (!pair) {
        comparePageContent.append(element("p", "当前没有可对照的页面。", "muted"));
        return;
    }
    const { version, target } = context.detail;
    const headings = element("div", undefined, "compare-pair compare-pair-headings");
    headings.append(compareSideHeading("旧版", version.name, pair.previous),
        compareSideHeading("新版", target.name, pair.current));
    comparePageContent.append(headings, compareImageRow(context, pair));
    const before = { layers: parsePageLayout(pair.previous), master: pair.previous?.use_master ? JSON.parse(version.master_layout_json) : [] };
    const after = { layers: parsePageLayout(pair.current), master: pair.current?.use_master ? JSON.parse(target.masterLayout) : [] };
    if (before.layers.length || after.layers.length || before.master.length || after.master.length) {
        comparePageContent.append(compareLayoutRow(context, pair, before, after));
    }
    for (const [key, label] of compareFields) {
        if (pair.previous?.[key] || pair.current?.[key]) {
            comparePageContent.append(compareTextRow(label, pair.previous?.[key] ?? "", pair.current?.[key] ?? ""));
        }
    }
}

function canRestoreComparedPage(context, pair) {
    return context.detail.access !== "viewer" && context.target === ""
        && pair?.previous != null && pair.current != null
        && pair.change?.fields.some((field) => field !== "position" && field !== "master_layout_json");
}

async function restoreComparedPage(context, pair) {
    if (context.restoring || !canRestoreComparedPage(context, pair)) return;
    const label = "第 " + pair.current.position + " 页";
    const version = context.detail.version;
    const message = "将当前稿的" + label + "恢复到「" + version.name
        + "」？将恢复本页的布局、母版启用状态、文字要求、风格和采用图。";
    if (!window.confirm(message)) return;
    const path = versionPath(context.deck, version.id) + "/pages/" + pair.id + "/restore";
    context.restoring = true;
    compareRestorePage.disabled = true;
    let refresh = false;
    try {
        const result = await api(path, "POST", { edit_revision: pair.current.edit_revision });
        toast(result.changed ? "已恢复" + label : "这页已经和历史版本一致。");
        if (historyComparison === context && context.target === "") {
            if (context.page === pair.id) compareOnlyChanges.checked = false;
            refresh = true;
        }
    } catch (error) {
        toast(error.message);
        refresh = error.status === 409 && historyComparison === context && context.target === "";
    } finally {
        context.restoring = false;
        if (historyComparison === context) compareRestorePage.disabled = false;
    }
    if (refresh) await loadHistoryComparison(context);
}

function compareSideHeading(side, name, page) {
    const heading = element("div", undefined, "compare-side");
    heading.append(element("small", side + " · " + name), element("h2", page ? "第 " + page.position + " 页" : "这一版没有此页"));
    return heading;
}

function compareImageRow(context, pair) {
    const section = element("section", undefined, "compare-field");
    const images = element("div", undefined, "compare-pair");
    const changes = pair.previous?.asset_id !== pair.current?.asset_id;
    const version = context.detail.version.id;
    images.append(comparePicture(context.deck, version, pair.previous, changes ? "removed" : ""),
        comparePicture(context.deck, context.detail.target.versionId, pair.current, changes ? "added" : ""));
    section.append(element("h3", "采用图"), images);
    return section;
}

function compareLayoutRow(context, pair, before, after) {
    const section = element("section", undefined, "compare-field");
    const columns = element("div", undefined, "compare-pair");
    const { version, target } = context.detail;
    const sides = [[pair.previous, before, version.id, "removed"], [pair.current, after, target.versionId, "added"]];
    for (const [page, { layers, master }, id, change] of sides) {
        const panel = element("div", undefined, "compare-figure");
        if (pair.change?.fields.some((field) => ["layout_json", "use_master", "master_layout_json"].includes(field))) {
            panel.dataset.change = change;
        }
        panel.append(layers.length || master.length ? pageLayoutPreview(page, layers, context.deck, id, master)
            : element("p", "没有布局草稿", "muted"));
        columns.append(panel);
    }
    section.append(element("h3", "页面布局"), columns);
    return section;
}

function comparePicture(deck, version, page, change) {
    const frame = element("div", undefined, "compare-figure");
    if (change && page?.asset_id != null) frame.dataset.change = change;
    if (page?.asset_id == null) {
        frame.append(element("p", page ? "未采用图片" : "没有对应页面", "muted"));
        return frame;
    }
    const url = compareImagePath(deck, version, page) + (version ? "/image" : "");
    const link = element("a");
    link.href = url;
    link.target = "_blank";
    link.rel = "noopener";
    const image = element("img");
    image.alt = "第 " + page.position + " 页的采用图";
    image.src = url;
    image.onerror = () => { frame.replaceChildren(element("p", "图片暂时无法预览。", "muted")); };
    link.append(image);
    frame.append(link);
    return frame;
}

function compareImagePath(deck, version, page) {
    return version ? "/api" + versionPath(deck, version) + "/images/" + page.source_slide_id
        : "/api/nodes/" + page.node_id;
}

function compareTextRow(label, before, after) {
    const section = element("section", undefined, "compare-field");
    const columns = element("div", undefined, "compare-pair");
    const diff = historyTextDiff(before, after);
    columns.append(compareTextColumn(diff, "removed"), compareTextColumn(diff, "added"));
    section.append(element("h3", label), columns);
    return section;
}

function compareTextColumn(diff, change) {
    const column = element("div", undefined, "compare-text");
    for (const part of diff) {
        if (part.kind === "same") column.append(document.createTextNode(part.text));
        else if (part.kind === change) column.append(element(change === "removed" ? "del" : "ins", part.text));
    }
    if (!column.hasChildNodes()) column.append(element("span", "—", "muted"));
    return column;
}

compareTarget.onchange = () => {
    const context = historyComparison;
    if (!context) return;
    context.target = compareTarget.value;
    void loadHistoryComparison(context);
};
compareOnlyChanges.onchange = () => {
    if (historyComparison?.pairs) displayCompareNavigation(historyComparison);
};
$("compare-refresh").onclick = () => {
    if (historyComparison) void loadHistoryComparison(historyComparison);
};
compareRestorePage.onclick = () => {
    const context = historyComparison;
    if (context) void restoreComparedPage(context, context.pairs?.find((pair) => pair.id === context.page));
};
$("compare-history").onclick = () => {
    if (historyComparison) openProjectHistory(historyComparison.deck);
};
$("compare-copy").onclick = () => {
    if (historyComparison?.detail) copyProjectVersion(historyComparison.deck, historyComparison.detail.version);
};
$("compare-delete").onclick = (event) => {
    if (historyComparison?.detail) void deleteProjectVersion(historyComparison.deck, historyComparison.detail.version, event.currentTarget);
};
