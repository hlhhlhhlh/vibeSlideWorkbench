"use strict";

const historyDialog = $("history-dialog");
const historyList = $("history-list");
const historyStatus = $("history-status");
let historyListRequest = 0;

function versionPath(deck, version) {
    const collection = "/decks/" + deck + "/versions";
    return version === undefined ? collection : collection + "/" + version;
}

async function openProjectHistory(deck) {
    const request = ++historyListRequest;
    historyList.replaceChildren();
    historyStatus.textContent = "正在加载版本…";
    historyDialog.showModal();
    try {
        const { versions } = await api(versionPath(deck));
        if (request !== historyListRequest || !historyDialog.open) return;
        historyStatus.textContent = versions.length ? "" : "还没有保存项目版本。";
        for (const version of versions) {
            const entry = button(undefined, () => visitHistoryVersion(deck, version.id, entry), "history-version");
            entry.append(element("strong", version.name),
                element("small", version.author + " · " + formatTime(version.created_at) + " · " + version.page_count + " 页", "muted"),
                element("small", "查看对比 ›", "history-entry-action"));
            historyList.append(entry);
        }
    } catch (error) {
        if (request === historyListRequest && historyDialog.open) historyStatus.textContent = error.message;
    }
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
    if (state.data) void openProjectHistory(state.deck);
};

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
