"use strict";

const trashDialog = $("trash-dialog");
const trashStatus = $("trash-status");
const trashList = $("trash-list");
const trashKinds = { deck: "项目", slide: "页面", candidate: "候选图" };
const trashFilters = document.querySelectorAll("[data-trash-kind]");
const trashSelected = new Set();
let trashItems = [];
let trashFilter = "all";
let trashRequest = 0;
let trashUpdating = false;

function moveCandidateToTrash(id) {
    void act(async () => {
        await api("/nodes/" + id, "DELETE");
        toast("图片已移入回收站");
    });
}

$("discard-candidates").onclick = async () => {
    const deck = state.deck;
    const message = "已选定图片的页面只保留采用图，其余候选图将移入回收站。尚未选定图片的页面会保留全部候选图。";
    if (!await confirmAction("清理未采用的候选图？", message, "移入回收站", "trash")) {
        return;
    }
    void act(async () => {
        const { moved } = await api("/decks/" + deck + "/discard-candidates", "POST", {});
        toast(moved ? "已将 " + moved + " 张候选图移入回收站" : "没有需要移动的候选图");
    });
};

async function openTrash() {
    trashItems = [];
    trashSelected.clear();
    trashFilter = "all";
    renderTrash();
    $("trash-empty").hidden = true;
    trashDialog.showModal();
    trashStatus.textContent = "正在加载…";
    await loadTrash();
}

async function loadTrash() {
    const request = ++trashRequest;
    try {
        const { items, retention_days: days } = await api("/trash");
        if (request !== trashRequest || !trashDialog.open) return;
        trashStatus.textContent = "删除后保留 " + days + " 天，到期后自动清理。";
        trashItems = items;
        const available = new Set(items.map(trashKey));
        for (const key of trashSelected) {
            if (!available.has(key)) trashSelected.delete(key);
        }
        renderTrash();
    } catch (error) {
        if (request === trashRequest && trashDialog.open) trashStatus.textContent = error.message;
    }
}

function trashKey(item) {
    return item.kind + ":" + item.id;
}

function visibleTrashItems() {
    return trashFilter === "all" ? trashItems : trashItems.filter((item) => item.kind === trashFilter);
}

function renderTrash() {
    const groups = { deck: [], slide: [], candidate: [] };
    for (const item of trashItems) {
        groups[item.kind].push(item);
    }
    for (const control of trashFilters) {
        const kind = control.dataset.trashKind;
        let count = trashItems.length;
        if (kind !== "all") {
            count = groups[kind].length;
        }
        control.replaceChildren(trashKinds[kind] ?? "全部", element("span", count, "filter-count"));
        control.setAttribute("aria-pressed", String(kind === trashFilter));
    }
    trashList.replaceChildren();
    const empty = visibleTrashItems().length === 0;
    $("trash-empty").hidden = !empty;
    $("trash-empty-title").textContent = "该分类暂无内容";
    if (trashFilter === "all") {
        $("trash-empty-title").textContent = "回收站是空的";
        for (const [kind, items] of Object.entries(groups)) {
            if (!items.length) {
                continue;
            }
            trashList.append(element("h3", trashKinds[kind], "subheading"), ...items.map(trashRow));
        }
    } else {
        trashList.append(...groups[trashFilter].map(trashRow));
    }
    updateTrashSelection();
}

function updateTrashSelection() {
    const visible = visibleTrashItems();
    const selected = visible.filter((item) => trashSelected.has(trashKey(item))).length;
    const selectAll = $("trash-select-all");
    selectAll.disabled = visible.length === 0;
    selectAll.checked = visible.length > 0 && selected === visible.length;
    selectAll.indeterminate = selected > 0 && selected < visible.length;
    const selection = selectAll.closest(".trash-batch");
    selection.hidden = visible.length === 0 && trashSelected.size === 0;
    selection.classList.toggle("has-selection", trashSelected.size > 0);
    const cannotSubmit = trashUpdating || trashSelected.size === 0;
    $("trash-restore-selected").disabled = cannotSubmit;
    $("trash-delete-selected").disabled = cannotSubmit;
    $("trash-selected-count").textContent = "已选 " + trashSelected.size + " 项";
}

function trashRow(item) {
    const row = element("div", undefined, "trash-row");
    const info = element("div", undefined, "trash-item");
    const label = trashKinds[item.kind];
    const title = item.title || label + " #" + item.id;
    const location = [item.project_title, item.slide_title].filter(Boolean).join(" / ");
    const daysLeft = Math.max(0, Math.ceil((item.expires_at * 1000 - Date.now()) / 86400000));
    let expiry = "已到期，等待清理";
    if (daysLeft > 0) {
        expiry = "剩余 " + daysLeft + " 天";
    }
    const details = [location];
    if (item.kind === "deck") {
        details.push(item.page_count + " 页");
    } else if (item.kind === "slide") {
        details.push(item.image_count + " 张图片");
    }
    details.push("删除于 " + formatTime(item.deleted_at), expiry);
    info.append(element("strong", title), element("small", details.filter(Boolean).join(" · "), "muted"));
    row.append(trashCheckbox(item, title));
    const actions = element("div", undefined, "trash-row-actions");
    if (item.kind === "candidate") {
        const path = "/trash/candidates/" + item.id;
        const candidate = { root: item, node: item.id, title, originalSlide: item.slide_id };
        row.append(trashThumbnail(path, title, () => openTrashImage(path, title, candidate)));
        actions.append(trashCandidateRestoreButton(candidate));
    } else {
        const mark = element("span", undefined, "trash-kind");
        let symbol = "deck";
        if (item.kind === "slide") {
            symbol = "slides";
        }
        mark.append(icon(symbol));
        row.append(mark);
        actions.append(button("查看内容", () => {
            openTrashContents(item, title);
        }, "ghost"));
        const restore = button("恢复", () => restoreTrashItem(item, restore), "", false, "restore");
        actions.append(restore);
    }
    const remove = button(undefined, () => {
        void deleteTrashItems([item], remove);
    }, "icon danger", false, "trash");
    remove.title = "永久删除";
    remove.setAttribute("aria-label", "永久删除「" + title + "」");
    actions.append(remove);
    row.append(info, actions);
    return row;
}

function trashCheckbox(item, title) {
    const checkbox = element("input", undefined, "trash-checkbox");
    checkbox.type = "checkbox";
    checkbox.setAttribute("aria-label", "选择" + title);
    const key = trashKey(item);
    checkbox.checked = trashSelected.has(key);
    checkbox.onchange = () => {
        if (checkbox.checked) trashSelected.add(key);
        else trashSelected.delete(key);
        updateTrashSelection();
    };
    return checkbox;
}

function restoreTrashItem(item, control, onRestore) {
    return restoreTrashItems([item], control, onRestore);
}

function restoreTrashItems(items, control, onRestore) {
    return updateTrashItems(items, control, "/trash/restore-batch", ({ restored }) => {
        onRestore?.();
        toast(restored === 1 ? "已恢复" + trashKinds[items[0].kind] : "已恢复 " + restored + " 项");
    });
}

function updateTrashItems(items, control, path, onSuccess) {
    if (!items.length) return;
    const records = items.map(({ kind, id }) => ({ kind, id }));
    return updateTrash(control, path, { items: records }, onSuccess);
}

async function updateTrash(control, path, body, onSuccess) {
    if (trashUpdating) return;
    trashUpdating = true;
    setPending(control, true);
    updateTrashSelection();
    let completed = false;
    try {
        const result = await api(path, "POST", body);
        completed = true;
        await onSuccess(result);
        await Promise.all([loadTrash(), state.deck === null ? loadHome() : refresh(true)]);
    } catch (error) {
        let message = error.message;
        if (completed) {
            message = "操作已完成，页面刷新失败。";
        }
        toast(message, "error");
        await loadTrash();
    } finally {
        trashUpdating = false;
        setPending(control, false);
        updateTrashSelection();
    }
}

function selectedTrashItems() {
    return trashItems.filter((item) => trashSelected.has(trashKey(item)));
}

async function deleteTrashItems(items, control) {
    if (!items.length || trashUpdating) {
        return;
    }
    const counts = { deck: 0, slide: 0, candidate: 0 };
    for (const item of items) {
        counts[item.kind]++;
    }
    const selection = [
        counts.deck && counts.deck + " 个项目",
        counts.slide && counts.slide + " 个页面",
        counts.candidate && counts.candidate + " 张候选图"
    ].filter(Boolean).join("、");
    let message = "将永久删除 " + selection + "，此操作无法撤销。";
    if (items.length === 1) {
        const item = items[0];
        const title = item.title || trashKinds[item.kind] + " #" + item.id;
        message = "将永久删除「" + title + "」，此操作无法撤销。";
    }
    if (counts.deck) {
        message += "\n所选项目中的页面、图片和工作台内的导出副本也会被清理。";
    }
    if (counts.slide) {
        message += "\n所选页面中的图片也会被清理。";
    }
    if (!await confirmAction("永久删除所选内容？", message, "永久删除")) {
        return;
    }
    await updateTrashItems(items, control, "/trash/delete-batch", ({ deleted }) => {
        toast("已永久删除 " + deleted + " 项");
    });
}

for (const control of trashFilters) {
    control.onclick = () => {
        trashFilter = control.dataset.trashKind;
        renderTrash();
    };
}
$("trash-select-all").onchange = (event) => {
    for (const item of visibleTrashItems()) {
        const key = trashKey(item);
        if (event.currentTarget.checked) trashSelected.add(key);
        else trashSelected.delete(key);
    }
    for (const checkbox of trashList.querySelectorAll(".trash-checkbox")) {
        checkbox.checked = event.currentTarget.checked;
    }
    updateTrashSelection();
};
$("trash-restore-selected").onclick = (event) => {
    void restoreTrashItems(selectedTrashItems(), event.currentTarget);
};
$("trash-delete-selected").onclick = (event) => {
    void deleteTrashItems(selectedTrashItems(), event.currentTarget);
};
$("home-trash").onclick = openTrash;
$("trash-button").onclick = openTrash;
