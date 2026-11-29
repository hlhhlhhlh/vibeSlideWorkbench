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

$("discard-candidates").onclick = () => {
    const message = "将已采用图片的页面中的其余候选图移入回收站？尚未采用图片的页面会保留全部候选图。";
    if (!window.confirm(message)) return;
    const deck = state.deck;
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
    for (const item of trashItems) groups[item.kind].push(item);
    for (const control of trashFilters) {
        const kind = control.dataset.trashKind;
        const count = kind === "all" ? trashItems.length : groups[kind].length;
        control.textContent = (trashKinds[kind] ?? "全部") + " " + count;
        control.setAttribute("aria-pressed", String(kind === trashFilter));
    }
    trashList.replaceChildren();
    if (visibleTrashItems().length === 0) {
        trashList.append(element("p", trashFilter === "all" ? "回收站为空。" : "这个分类没有记录。", "muted"));
    } else if (trashFilter === "all") {
        for (const [kind, items] of Object.entries(groups)) {
            if (!items.length) continue;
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
    const cannotSubmit = trashUpdating || trashSelected.size === 0;
    $("trash-restore-selected").disabled = cannotSubmit;
    $("trash-delete-selected").disabled = cannotSubmit;
    $("trash-selected-count").textContent = "已选 " + trashSelected.size + " 项";
}

function trashRow(item) {
    const row = element("div", undefined, "trash-row");
    const info = element("div", undefined, "trash-item");
    const label = trashKinds[item.kind];
    const title = item.title || (item.kind === "candidate" ? "图片 #" : label + " #") + item.id;
    const location = [item.project_title, item.slide_title].filter(Boolean).join(" / ");
    const daysLeft = Math.max(0, Math.ceil((item.expires_at * 1000 - Date.now()) / 86400000));
    const expiry = daysLeft ? "还有 " + daysLeft + " 天" : "已到期，等待清理";
    info.append(element("strong", title), element("small", [location, expiry].filter(Boolean).join(" · "), "muted"));
    if (item.kind === "deck") {
        info.append(element("small", item.page_count + " 页", "muted"));
    } else if (item.kind === "slide") {
        info.append(element("small", item.image_count + " 张图片", "muted"));
    }
    row.append(trashCheckbox(item, title));
    const actions = element("div", undefined, "trash-row-actions");
    if (item.kind === "candidate") {
        const path = "/trash/candidates/" + item.id;
        const candidate = { root: item, node: item.id, title, originalSlide: item.slide_id };
        row.append(trashThumbnail(path, title, () => openTrashImage(path, title, candidate)));
        actions.append(trashCandidateRestoreButton(candidate));
    } else {
        actions.append(button("查看内容", () => openTrashContents(item, title), "ghost"));
        const restore = button("恢复", () => restoreTrashItem(item, restore), "", false, "restore");
        actions.append(restore);
    }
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
    control.disabled = true;
    updateTrashSelection();
    let completed = false;
    try {
        const result = await api(path, "POST", body);
        completed = true;
        await onSuccess(result);
        await Promise.all([loadTrash(), state.deck === null ? loadHome() : refresh(true)]);
    } catch (error) {
        toast(completed ? "操作已完成，页面刷新失败。" : error.message);
        await loadTrash();
    } finally {
        trashUpdating = false;
        control.disabled = false;
        updateTrashSelection();
    }
}

function selectedTrashItems() {
    return trashItems.filter((item) => trashSelected.has(trashKey(item)));
}

function confirmTrashDeletion(items) {
    const counts = { deck: 0, slide: 0, candidate: 0 };
    for (const item of items) counts[item.kind]++;
    const selection = [
        counts.deck && counts.deck + " 个项目",
        counts.slide && counts.slide + " 个页面",
        counts.candidate && counts.candidate + " 张候选图"
    ].filter(Boolean).join("、");
    let message = "永久删除 " + selection + "？此操作无法撤销。";
    if (counts.deck) {
        message += "\n所选项目中的页面、图片和工作台内的导出副本也会被清理。";
    }
    if (counts.slide) {
        message += "\n所选页面中的图片也会被清理。";
    }
    return window.confirm(message);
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
    const items = selectedTrashItems();
    if (!items.length || trashUpdating || !confirmTrashDeletion(items)) return;
    void updateTrashItems(items, event.currentTarget, "/trash/delete-batch", ({ deleted }) => {
        toast("已永久删除 " + deleted + " 项");
    });
};
$("home-trash").onclick = openTrash;
$("trash-button").onclick = openTrash;
