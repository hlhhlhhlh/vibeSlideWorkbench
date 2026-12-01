"use strict";

let masterRenderDeck = null;
let masterRenderReport = null;

function masterRenderInProgress() {
    return masterRenderDeck !== null;
}

function renderMasterExportControls(slides) {
    const available = canEditProject() && slides.some((slide) => slide.use_master);
    $("master-export-tools").hidden = !available;
    $("master-render-all").disabled = masterRenderInProgress();
    $("master-render-status").textContent = masterRenderReport?.deck === state.deck ? masterRenderReport.text : "";
}

function reportMasterRender(deck, text) {
    masterRenderReport = { deck, text };
    if (deck === state.deck) $("master-render-status").textContent = text;
}

function masterRenderPages(slides) {
    return slides.map((slide, index) => ({ slide, position: index + 1 })).filter(({ slide }) => slide.use_master);
}

async function generateMasterPage(deck, page, master, images, revision) {
    const { slide, position } = page;
    const layers = parsePageLayout(slide);
    const pageImages = new Map(images);
    await loadLayoutImages(layers, (asset) => layoutImageUrl(slide.id, asset), pageImages);
    const file = await renderedLayoutFile(effectiveLayout(layers, master, position), pageImages, position);
    const query = new URLSearchParams({ revision: slide.edit_revision, master: revision, page: position });
    const result = await api("/slides/" + slide.id + "/rendered-master?" + query, "POST", file);
    if (state.deck === deck && state.slide === slide.id) state.node = result.id;
}

async function renderAllMasterPages() {
    if (state.busy || !state.data || !canEditProject()) return;
    const deck = state.deck;
    let completed = 0;
    let total = 0;
    masterRenderDeck = deck;
    state.busy = true;
    reportMasterRender(deck, "正在准备母版页面…");
    renderExports(state.data.exports, state.data.slides);
    try {
        await flushHistoryEdits(deck);
        const project = await api("/decks/" + deck);
        const pages = masterRenderPages(project.slides);
        total = pages.length;
        if (!total) {
            reportMasterRender(deck, "当前没有启用母版的页面。");
            return;
        }
        const master = JSON.parse(project.deck.master_layout_json);
        const images = new Map();
        await loadLayoutImages(master, (asset) => masterImageUrl(deck, asset), images);
        for (const page of pages) {
            if (state.deck !== deck) throw new Error("已切换项目。");
            reportMasterRender(deck, "正在生成第 " + page.position + " 页（" + completed + "/" + total + "）…");
            await generateMasterPage(deck, page, master, images, project.deck.master_revision);
            completed++;
        }
        reportMasterRender(deck, "已生成并采用 " + completed + " 页整图。");
    } catch (error) {
        reportMasterRender(deck, (total ? "已完成 " + completed + "/" + total + " 页。" : "") + error.message);
    } finally {
        masterRenderDeck = null;
        state.busy = false;
        if (state.deck === deck) {
            await refresh(true).catch(() => renderExports(state.data?.exports ?? [], state.data?.slides ?? []));
        }
    }
}

$("master-button").onclick = () => {
    if (state.data) void openPageLayout(state.deck, null, 1);
};
$("master-render-all").onclick = () => void renderAllMasterPages();
