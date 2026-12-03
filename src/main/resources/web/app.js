"use strict";

const $ = (id) => document.getElementById(id);
const state = {
    deck: null,
    slide: null,
    node: null,
    data: null,
    serialized: "",
    request: 0,
    busy: false,
    // 修改指令草稿，按页面或候选图保存
    drafts: new Map(),
    imageEditorNode: null,
    // 已提交、等待完成后自动预览的任务：任务 ID → 同一次提交的分组。每组只自动切换一次预览
    watch: new Map(),
    // 生成/修改时每次出几张候选图，记在本机
    count: 1,
    // 「全部生成」每页张数与最近一次批量任务
    batchCount: 1,
    batch: null,
    textDirty: false,
    // 正在拖拽的页面；拖拽期间暂停自动刷新，避免列表被重绘打断
    dragging: null,
    // 正在从素材库拖出的素材 ID，与页面排序拖拽互斥
    libraryDrag: null,
    library: { open: false, all: [], items: [], categories: [], category: "", tag: "", query: "" },
    pendingSaves: 0,
    saving: Promise.resolve()
};
const statuses = {
    queued: "排队中",
    running: "处理中",
    succeeded: "已完成",
    failed: "失败"
};
let nameAction;
let toastTimer;

function element(tag, text, style) {
    const item = document.createElement(tag);
    if (text !== undefined) {
        item.textContent = text;
    }
    if (style) {
        item.className = style;
    }
    return item;
}

const icons = {
    settings: "M3 7h7m4 0h7M3 17h11m4 0h3M10 4v6m4 4v6",
    branch: "M6 3v12M18 9a3 3 0 1 0 0-6 3 3 0 0 0 0 6ZM6 21a3 3 0 1 0 0-6 3 3 0 0 0 0 6ZM18 9a9 9 0 0 1-9 9",
    deck: "M3 4h18v12H3zM8 20h8M12 16v4",
    plus: "M12 5v14M5 12h14",
    palette: "M12 3a9 9 0 1 0 0 18c1.1 0 1.6-.9 1.2-1.8-.5-1-.1-2.2 1.1-2.2H17a4 4 0 0 0 4-4c0-5.5-4-10-9-10ZM7.5 11.5h.01M10.5 7.5h.01M15.5 8.5h.01",
    download: "M12 3v12M7 10l5 5 5-5M5 21h14",
    trash: "M4 7h16M10 11v6M14 11v6M5 7l1 13h12l1-13M9 7V4h6v3",
    close: "M6 6l12 12M18 6 6 18",
    up: "M12 19V5M6 11l6-6 6 6",
    down: "M12 5v14M6 13l6 6 6-6",
    insert: "M12 8v8M8 12h8M4 4h16v16H4z",
    rename: "M4 20h4L19 9l-4-4L4 16v4ZM13 7l4 4",
    edit: "M4 20h4L19 9l-4-4L4 16v4Z",
    sparkle: "M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8L12 3ZM19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8L19 16Z",
    upload: "M12 21V9M7 14l5-5 5 5M5 3h14",
    check: "M5 12l5 5 9-10",
    image: "M3 5h18v14H3zM3 16l5-5 4 4 3-3 6 6M15.5 9.5h.01",
    slides: "M3 5h18v12H3zM7 21h10",
    file: "M14 3H6v18h12V7l-4-4ZM14 3v4h4",
    retry: "M4 12a8 8 0 0 1 14-5.3L20 9M20 4v5h-5M20 12a8 8 0 0 1-14 5.3L4 15M4 20v-5h5",
    restore: "M3 12a9 9 0 1 0 3-6.7L3 8M3 3v5h5",
    home: "M3 11l9-7 9 7M5 9.5V20h5v-6h4v6h5V9.5",
    theme: "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 3v18M12 8h5M12 12h7M12 16h5"
};
const themes = { light: "简洁", paper: "暖纸" };

function applyTheme(name, remember) {
    document.documentElement.dataset.theme = name;
    const next = name === "light" ? "paper" : "light";
    $("theme-label").textContent = themes[name];
    $("theme-button").title = "主题：" + themes[name] + "，点击切换为" + themes[next];
    $("theme-button").setAttribute("aria-label", $("theme-button").title);
    if (remember) {
        try {
            localStorage.setItem("slidebranch-theme", name);
        } catch {
            // 隐私模式等情况下无法保存，只影响本次会话
        }
    }
}

function icon(name) {
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    svg.setAttribute("viewBox", "0 0 24 24");
    svg.setAttribute("class", "i");
    svg.setAttribute("aria-hidden", "true");
    const path = document.createElementNS("http://www.w3.org/2000/svg", "path");
    path.setAttribute("d", icons[name]);
    svg.append(path);
    return svg;
}

function button(text, onClick, style, disabled = false, iconName) {
    const item = element("button", undefined, style);
    if (iconName) {
        item.append(icon(iconName));
    }
    if (text !== undefined) {
        item.append(element("span", text, "label"));
    }
    item.type = "button";
    item.disabled = disabled;
    item.onclick = onClick;
    return item;
}

function emptyIcon(name) {
    const box = element("span", undefined, "empty-icon");
    box.append(icon(name));
    return box;
}

function picture(node, style, thumbnail = false) {
    const image = element("img", undefined, style);
    image.src = "/api/nodes/" + node + (thumbnail ? "/thumbnail" : "");
    image.alt = "";
    if (thumbnail) {
        image.loading = "lazy";
    }
    return image;
}

async function api(path, method = "GET", data) {
    const headers = {};
    let body;
    if (method !== "GET") {
        headers["X-SlideBranch"] = "1";
    }
    if (data instanceof File) {
        body = data;
    } else if (data !== undefined) {
        headers["Content-Type"] = "application/json";
        body = JSON.stringify(data);
    }
    const response = await fetch("/api" + path, { method, headers, body });
    const result = await response.json();
    if (!response.ok) {
        if (response.status === 401 && !path.startsWith("/account")) {
            document.dispatchEvent(new Event("slidebranch-login-required"));
        }
        const error = new Error(result.error || "操作失败");
        error.status = response.status;
        throw error;
    }
    return result;
}

function toast(message) {
    clearTimeout(toastTimer);
    const container = [...document.querySelectorAll("dialog[open]")].at(-1) ?? document.body;
    container.append($("toast"));
    $("toast").textContent = message;
    $("toast").hidden = false;
    toastTimer = setTimeout(() => {
        $("toast").hidden = true;
    }, 4800);
}

async function act(action) {
    if (state.busy) {
        return;
    }
    state.busy = true;
    try {
        await action();
        await refresh(true);
    } catch (error) {
        toast(error.message);
        // 例如页面要求已在别处更新（409），刷新后用户可以直接重新提交
        await refresh(true).catch(() => {});
    } finally {
        state.busy = false;
    }
}

function formatTime(value) {
    // SQLite 的 CURRENT_TIMESTAMP 是 UTC，形如 2026-11-20 08:30:00
    const date = new Date(String(value).replace(" ", "T") + "Z");
    if (Number.isNaN(date.getTime())) {
        return "";
    }
    return date.toLocaleString("zh-CN", { year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit" });
}

async function loadHome() {
    const result = await api("/decks");
    updateMode(result);
    if (state.deck !== null) {
        return;
    }
    const grid = $("deck-grid");
    grid.replaceChildren();
    $("deck-count").textContent = result.decks.length ? String(result.decks.length) : "";
    if (result.decks.length === 0) {
        const empty = element("div", undefined, "empty-content home-empty");
        empty.append(emptyIcon("deck"), element("h2", "还没有项目"),
            element("p", "点「新增项目」创建第一套演示稿。", "empty-summary"));
        grid.append(empty);
    }
    for (const deck of result.decks) {
        const card = element("div", undefined, "deck-card");
        const open = element("a", undefined, "deck-open");
        open.href = "#/deck/" + deck.id;
        if (deck.cover_node_id !== null) {
            open.append(picture(deck.cover_node_id, "thumb", true));
        } else {
            open.append(element("span", deck.slide_count ? "第一页未采用图片" : "空白项目", "thumb"));
        }
        const info = element("span", undefined, "deck-info");
        info.append(element("strong", deck.title),
            element("small", deck.slide_count + " 页 · " + formatBytes(deck.storage.total_bytes) + " · 更新于 " + formatTime(deck.updated_at)));
        open.append(info);
        card.append(open);
        if (deck.access === "owner") {
            const remove = button(undefined, () => deleteDeck(deck), "icon danger deck-delete", false, "trash");
            remove.title = "删除项目";
            remove.setAttribute("aria-label", "删除项目「" + deck.title + "」");
            card.append(remove);
        } else {
            info.append(element("small", deck.access === "viewer" ? "共享 · 仅查看" : "共享 · 可编辑"));
        }
        grid.append(card);
    }
}

function deleteDeck(deck) {
    if (!window.confirm("将项目「" + deck.title + "」移入回收站？页面、图片和导出记录会一并保留到期。")) {
        return;
    }
    void (async () => {
        try {
            await api("/decks/" + deck.id, "DELETE");
            toast("已将「" + deck.title + "」移入回收站");
        } catch (error) {
            toast(error.message);
        }
        await loadHome().catch((error) => toast(error.message));
    })();
}

function showView(name) {
    document.body.dataset.view = name;
    $("home").hidden = name !== "home";
    $("workspace").hidden = name !== "deck";
    $("history-compare").hidden = name !== "compare";
}

function route() {
    const compare = location.hash.match(/^#\/deck\/([1-9][0-9]*)\/compare\/([1-9][0-9]*)$/);
    if (compare) {
        showView("compare");
        clearDeckState();
        void openHistoryComparison(Number(compare[1]), Number(compare[2]));
        return;
    }
    if (document.body.dataset.view === "compare") closeHistoryComparison();
    const match = location.hash.match(/^#\/deck\/([1-9][0-9]*)$/);
    if (match) {
        showView("deck");
        openDeck(Number(match[1])).catch((error) => {
            toast(error.message);
            location.hash = "#/";
        });
        return;
    }
    showView("home");
    clearDeckState();
    document.title = "SlideBranch · 演示稿工作台";
    void loadHome().catch((error) => toast(error.message));
}

function clearDeckState() {
    state.request++;
    state.deck = null;
    state.slide = null;
    state.data = null;
    state.serialized = "";
    render();
}

function updateMode(result) {
    const mode = $("mode");
    mode.textContent = result.model;
    mode.classList.toggle("demo", result.provider === "demo");
    mode.title = result.provider === "bailian" ? "阿里云百炼" : result.provider;
    if (result.provider === "demo") {
        mode.textContent = "本地演示";
        mode.title = "演示模式会生成占位图。可在本机设置中连接 RightAPI。";
    }
}

async function openDeck(id) {
    state.request++;
    state.deck = id;
    state.slide = null;
    state.node = null;
    state.data = null;
    state.serialized = "";
    render();
    // 先取素材名，候选图说明里要用
    await loadLibrary().catch(() => {});
    await refresh(true);
}

async function refresh(force = false) {
    if (state.deck === null) {
        return;
    }
    const request = ++state.request;
    const data = await api("/decks/" + state.deck);
    if (request !== state.request) {
        return;
    }
    const serialized = JSON.stringify(data);
    if (!force && serialized === state.serialized) {
        syncOpenPageLayout(state.deck, data);
        return;
    }
    const active = document.activeElement;
    const promptId = ["instruction", "page-revision-instruction"].includes(active?.id) ? active.id : null;
    const promptNode = promptId ? active.dataset.nodeId : undefined;
    let selectionStart;
    let selectionEnd;
    if (promptNode !== undefined) {
        selectionStart = active.selectionStart;
        selectionEnd = active.selectionEnd;
    }
    state.data = data;
    state.serialized = serialized;
    followJobs(data);
    let slide = data.slides.find((item) => item.id === state.slide);
    if (!slide) {
        slide = data.slides[0];
        state.slide = slide?.id ?? null;
        state.node = null;
    }
    if (slide && !data.nodes.some((node) => node.slide_id === slide.id && node.id === state.node)) {
        state.node = defaultNode(slide);
    }
    render();
    syncOpenPageLayout(state.deck, data);
    const prompt = promptId ? $(promptId) : null;
    if (promptNode !== undefined && prompt?.dataset.nodeId === promptNode) {
        prompt.focus({ preventScroll: true });
        prompt.setSelectionRange(selectionStart, selectionEnd);
    }
}

function askName(heading, value, action) {
    nameAction = action;
    $("name-heading").textContent = heading;
    $("name-input").value = value;
    $("name-dialog").showModal();
    $("name-input").select();
}

function createDeck() {
    askName("新建演示稿", "", async (title) => {
        const result = await api("/decks", "POST", { title });
        location.hash = "#/deck/" + result.id;
    });
}

function addSlide(after = null) {
    const deck = state.deck;
    void act(async () => {
        await saveText();
        const result = await api("/decks/" + deck + "/slides", "POST", { after });
        state.slide = result.id;
        state.node = null;
    });
}

// 优先预览页面布局；纯图片页沿用采用图或最新候选图。
function defaultNode(slide) {
    if (parsePageLayout(slide).length) return null;
    if (slide.selected_node_id !== null) {
        return slide.selected_node_id;
    }
    const nodes = state.data.nodes.filter((node) => node.slide_id === slide.id);
    return nodes.at(-1)?.id ?? null;
}

function followJobs(data) {
    for (const [id, group] of state.watch) {
        const job = data.jobs.find((item) => item.id === id);
        if (!job || job.status === "failed") {
            state.watch.delete(id);
        } else if (job.status === "succeeded") {
            state.watch.delete(id);
            const node = data.nodes.find((item) => item.generation_job_id === id);
            // 一次出多张时只切到最先完成的那张，避免预览随后续结果来回跳
            if (!group.followed && node && node.slide_id === state.slide) {
                const page = data.slides.find((slide) => slide.id === node.slide_id);
                const applied = group.replaceLayout && layoutAssetIds(parsePageLayout(page)).includes(node.asset_id);
                state.node = applied ? null : node.id;
                group.followed = true;
            }
        }
    }
}

// 金额统一来自后端：estimated_cost_cents 为空表示失败、超时或未定价，需等供应商确认
function formatCost(cents, currency = "USD") {
    const symbol = currency === "USD" ? "$" : currency + " ";
    return symbol + (cents / 100).toFixed(2);
}

function jobCost(job) {
    if (["queued", "running"].includes(job.status) && job.unit_price_cents !== null) {
        return "预计 " + formatCost(job.unit_price_cents, job.currency);
    }
    if (job.estimated_cost_cents === null || job.billing_status !== "estimated") {
        return "费用待确认";
    }
    return "估算 " + formatCost(job.estimated_cost_cents, job.currency);
}

function renderDeckCost(costs) {
    const label = $("deck-cost");
    if (!costs) {
        label.textContent = "";
        label.title = "";
        return;
    }
    let text = "累计估算 " + formatCost(costs.estimated_cost_cents, costs.currency);
    const open = costs.pending_job_count + costs.unknown_job_count;
    if (open > 0) {
        text += " · " + open + " 项费用待确认";
    }
    label.textContent = text;
    label.title = "共 " + costs.job_count + " 次生成任务。金额为估算，失败和超时任务的实际费用以供应商为准。";
}

function describe(node) {
    if (node.parent_id !== null) {
        return "由 #" + node.parent_id + " 修改：" + node.instruction;
    }
    if (node.library_item_id !== null) {
        const item = state.library.all.find((entry) => entry.id === node.library_item_id);
        return item ? "来自素材库：" + item.name : "来自素材库";
    }
    if (node.generation_job_id === null) {
        return "上传的图片";
    }
    return "根据页面文字生成";
}

function readText() {
    return {
        page_type: $("text-type").value,
        content: $("text-content").value,
        required_text: $("text-required").value,
        local_style: $("text-style").value
    };
}

// 保存页面文字。多次调用依次执行，生成、上传前先等待保存完成
function saveText() {
    const slide = Number($("text-form").dataset.slide);
    const fields = state.textDirty ? readText() : null;
    state.textDirty = false;
    state.pendingSaves++;
    const run = state.saving.catch(() => {}).then(async () => {
        try {
            if (fields && slide) {
                await api("/slides/" + slide + "/requirements", "POST", fields);
            }
        } catch (error) {
            if (Number($("text-form").dataset.slide) === slide) {
                state.textDirty = true;
            }
            throw error;
        } finally {
            state.pendingSaves--;
        }
    });
    state.saving = run;
    return run;
}

function selectSlide(slide) {
    void saveText().catch((error) => toast(error.message));
    state.slide = slide.id;
    state.node = defaultNode(slide);
    render();
}

function canEditProject() {
    return state.data?.access !== "viewer";
}

function pagePresentation(slide, nodes, requested, master) {
    const layers = parsePageLayout(slide);
    const shared = slide?.use_master ? master : [];
    const assets = new Set(layoutAssetIds([...layers, ...shared]));
    const selected = nodes.find((node) => node.id === slide?.selected_node_id);
    if (!layers.length && !shared.length) {
        const saved = selected ?? nodes.at(-1);
        return { picture: requested ?? saved, focus: requested ?? saved, assets, temporary: requested && requested !== saved };
    }
    if (requested) {
        const source = layoutCandidateSlot(requested, layers);
        if (source == null && !assets.has(requested.asset_id)) {
            return { picture: requested, focus: requested, assets, temporary: true };
        }
        const draft = source != null && source !== requested.asset_id;
        if (draft) {
            const preview = layers.map((layer) => layer.type === "image" && layer.assetId === source
                ? { ...layer, assetId: requested.asset_id } : layer);
            return { layers: preview, shared, focus: requested, assets, temporary: true, candidate: requested };
        }
    }
    const focus = requested ?? (selected && assets.has(selected.asset_id) ? selected
        : nodes.findLast((node) => assets.has(node.asset_id)));
    return { layers, shared, focus: focus ?? nodes.at(-1), assets, temporary: false };
}

function render() {
    const data = state.data;
    const editing = canEditProject();
    renderBatch(data);
    const slides = data?.slides ?? [];
    const index = slides.findIndex((slide) => slide.id === state.slide);
    const slide = slides[index];
    const nodes = data?.nodes.filter((node) => node.slide_id === slide?.id) ?? [];
    const jobs = data?.jobs.filter((job) => job.slide_id === slide?.id) ?? [];
    const viewed = nodes.find((node) => node.id === state.node);
    const master = JSON.parse(data?.deck.master_layout_json ?? "[]");
    const presentation = pagePresentation(slide, nodes, viewed, master);
    $("deck-title").textContent = data?.deck.title ?? "";
    $("deck-title").title = data?.deck.title ?? "";
    if (data) {
        document.title = data.deck.title + " · SlideBranch";
    }
    $("add-slide").disabled = !data || !editing;
    $("exports-button").disabled = !data;
    $("history-button").disabled = !data;
    $("history-save").hidden = !data || !editing;
    $("history-save").disabled = !data || !editing;
    $("style-button").disabled = !data || !editing;
    $("trash-button").disabled = !data || !editing;
    if (!editing) $("generate-images-all").disabled = true;
    $("members-button").hidden = !(data?.access === "owner" && data.deck.owner_id != null);
    $("slide-count").textContent = data ? String(slides.length) : "";
    renderSlides(slides, presentation, master);
    renderStage(slide, index, slides.length, presentation);
    renderText(slide);
    renderLayoutGeneration(data, editing);
    renderGallery(slide, nodes, jobs, presentation, master, index + 1);
    renderExports(data?.exports ?? [], slides);
    renderDeckCost(data?.costs);
    $("library-button").disabled = !data;
}

function pageThumbnail(slide, position, presentation) {
    if (presentation.layers) {
        return pageLayoutPreview({source_slide_id: slide.id, position},
            presentation.layers, state.deck, null, presentation.shared, true, presentation.candidate);
    }
    return presentation.picture ? picture(presentation.picture.id, "", true) : element("span", "空白页");
}

function renderSlides(slides, activePresentation, master) {
    const list = $("slides");
    list.replaceChildren();
    for (const [index, slide] of slides.entries()) {
        // 用 div 承载拖拽：Firefox 不支持拖动 button 元素
        const card = element("div", undefined, "slide-card");
        card.tabIndex = 0;
        card.setAttribute("role", "button");
        card.draggable = canEditProject();
        card.onclick = () => selectSlide(slide);
        card.onkeydown = (event) => {
            if (event.key === "Enter" || event.key === " ") {
                event.preventDefault();
                selectSlide(slide);
            }
        };
        if (slide.id === state.slide) {
            card.classList.add("active");
            card.setAttribute("aria-current", "true");
        }
        card.append(element("span", String(index + 1), "slide-index"));
        const presentation = slide.id === state.slide ? activePresentation
            : pagePresentation(slide, state.data.nodes.filter((node) => node.slide_id === slide.id), null, master);
        const thumb = pageThumbnail(slide, index + 1, presentation);
        thumb.classList.add("thumb");
        thumb.draggable = false;
        card.append(thumb);
        const caption = (slide.content || slide.required_text).split("\n")[0] || slide.page_type;
        card.append(element("small", caption));
        const materials = state.data.nodes.filter((node) => node.slide_id === slide.id && node.library_item_id !== null).length;
        const working = state.data.jobs.filter((job) => job.slide_id === slide.id && ["queued", "running"].includes(job.status)).length;
        if (materials > 0 || working > 0) {
            const meta = element("span", undefined, "slide-meta");
            if (working > 0) {
                meta.append(element("span", "生成中 " + working, "status running"));
            }
            if (materials > 0) {
                meta.append(element("span", "素材 " + materials, "slide-materials"));
            }
            card.append(meta);
        }
        card.title = "第 " + (index + 1) + " 页 · " + caption;
        if (canEditProject()) {
            card.title += "（可拖动调整顺序，也可拖入素材）";
            bindDrag(card, slide, index);
        }
        list.append(card);
    }
    if (state.data && canEditProject()) {
        list.append(button("新建页", () => addSlide(), "add-slide-tile", false, "plus"));
    }
}

function clearDropMarks() {
    for (const item of document.querySelectorAll(".drop-before, .drop-after, .drop-into")) {
        item.classList.remove("drop-before", "drop-after", "drop-into");
    }
}

// 竖排按上下半区、窄屏横排按左右半区，判断放到这页前面还是后面
function dropAfter(card, event) {
    const box = card.getBoundingClientRect();
    if (getComputedStyle(card.parentElement).flexDirection === "row") {
        return event.clientX > box.left + box.width / 2;
    }
    return event.clientY > box.top + box.height / 2;
}

function bindDrag(card, slide, index) {
    card.ondragstart = (event) => {
        state.dragging = { id: slide.id, index };
        event.dataTransfer.effectAllowed = "move";
        event.dataTransfer.setData("text/plain", String(slide.id));
        requestAnimationFrame(() => card.classList.add("dragging"));
    };
    card.ondragend = () => {
        card.classList.remove("dragging");
        clearDropMarks();
        state.dragging = null;
    };
    card.ondragover = (event) => {
        if (state.libraryDrag) {
            event.preventDefault();
            event.dataTransfer.dropEffect = "copy";
            if (!card.classList.contains("drop-into")) {
                clearDropMarks();
                card.classList.add("drop-into");
            }
            return;
        }
        if (!state.dragging) {
            return;
        }
        event.preventDefault();
        event.dataTransfer.dropEffect = "move";
        const after = dropAfter(card, event);
        clearDropMarks();
        card.classList.add(after ? "drop-after" : "drop-before");
    };
    card.ondragleave = (event) => {
        if (!card.contains(event.relatedTarget)) {
            card.classList.remove("drop-before", "drop-after", "drop-into");
        }
    };
    card.ondrop = (event) => {
        event.preventDefault();
        const material = state.libraryDrag;
        const drag = state.dragging;
        clearDropMarks();
        if (material) {
            state.libraryDrag = null;
            addMaterial(slide.id, material);
            return;
        }
        if (!drag) {
            return;
        }
        // gap：放下位置之前有几页（0 到总页数）；换算成移除自身后的目标位置
        const gap = index + (dropAfter(card, event) ? 1 : 0);
        const position = gap > drag.index ? gap : gap + 1;
        state.dragging = null;
        if (position === drag.index + 1) {
            return;
        }
        void act(() => api("/slides/" + drag.id + "/move", "POST", { position }));
    };
}

function renderStage(slide, index, count, presentation) {
    const header = $("page-header");
    const preview = $("preview");
    const editor = $("editor");
    header.replaceChildren();
    preview.replaceChildren();
    editor.replaceChildren();
    preview.classList.toggle("empty", !presentation.picture && !presentation.layers);
    if (!slide) {
        const empty = element("div", undefined, "empty-content");
        if (state.data) {
            empty.append(emptyIcon("slides"), element("h2", canEditProject() ? "新建第一页" : "项目还没有页面"));
            if (canEditProject()) empty.append(button("新建页", () => addSlide(), "primary", false, "plus"));
        } else {
            empty.append(element("p", "正在加载…", "muted"));
        }
        preview.append(empty);
        return;
    }
    renderPageHeader(header, slide, index, count, presentation);
    const editing = canEditProject();
    if (editing && (presentation.layers || presentation.picture)) renderPageRevision(editor, slide, index + 1);
    if (presentation.layers) {
        const layout = pageLayoutPreview({ source_slide_id: slide.id, position: index + 1 },
            presentation.layers, state.deck, null, presentation.shared, false, presentation.candidate);
        layout.classList.add("layout-stage-preview");
        preview.append(layout);
        if (editing && presentation.focus) renderEditor(editor, slide, presentation.focus, index + 1, true);
        return;
    }
    const viewed = presentation.picture;
    if (!viewed) {
        const empty = element("div", undefined, "empty-content");
        empty.append(emptyIcon("slides"), element("h2", "空白页"),
            element("p", editing ? "在右侧填写内容，再点「生成可编辑页面」。"
                : "这页还没有内容。", "empty-summary"));
        preview.append(empty);
        return;
    }
    const image = picture(viewed.id);
    image.alt = "第 " + (index + 1) + " 页的图片 #" + viewed.id;
    preview.append(image);
    renderEditor(editor, slide, viewed, index + 1);
}

function pageToolbar(slide, index, count) {
    const path = "/slides/" + slide.id;
    const toolbar = element("div", undefined, "toolbar");
    const up = button("上移", () => act(() => api(path + "/move", "POST", { direction: "up" })), "ghost", index === 0, "up");
    const down = button("下移", () => act(() => api(path + "/move", "POST", { direction: "down" })), "ghost", index === count - 1, "down");
    const insert = button("在后面新建页", () => addSlide(slide.id), "ghost", false, "insert");
    const remove = button("删除", () => {
        if (window.confirm("将第 " + (index + 1) + " 页和其中的图片移入回收站？")) {
            void act(() => api(path, "DELETE"));
        }
    }, "ghost danger", false, "trash");
    const saveMaterial = button("页面存为素材", () => materialFromPage(slide, index + 1), "ghost",
        slide.selected_node_id === null, "deck");
    saveMaterial.setAttribute("aria-label", "页面存为素材");
    saveMaterial.title = slide.selected_node_id === null ? "先采用一张图片" : "把本页采用图存为素材";
    for (const item of [up, down, insert, remove]) {
        item.title = item.textContent;
    }
    toolbar.append(up, down, element("span", undefined, "toolbar-sep"), insert,
        element("span", undefined, "toolbar-sep"), saveMaterial, remove);
    const actions = element("div", undefined, "page-actions");
    actions.append(toolbar);
    return actions;
}

function renderPageHeader(header, slide, index, count, presentation) {
    const title = element("div", undefined, "page-title");
    title.append(element("span", (index + 1) + " / " + count, "page-number"), element("h1", "第 " + (index + 1) + " 页"));
    const editing = canEditProject();
    const hasSavedLayout = parsePageLayout(slide).length > 0
        || (slide.use_master && JSON.parse(state.data.deck.master_layout_json).length > 0);
    if (editing || hasSavedLayout) {
        const label = editing ? "编辑布局" : "查看布局";
        const layout = button(label, () => void openPageLayout(state.deck, slide.id, index + 1, {
            candidate: presentation.candidate
        }),
            "ghost", false, "deck");
        layout.title = label;
        layout.setAttribute("aria-label", label);
        title.append(layout);
    }
    if (slide.layout_option_count > 0) {
        title.append(button("布局方案 (" + slide.layout_option_count + ")",
            () => void openLayoutOptions(state.deck, slide.id, index + 1), "ghost"));
    }
    if (presentation.temporary) {
        title.append(button("返回已保存页面", () => previewImage(null), "ghost"));
    }
    header.append(title);
    if (editing) header.append(pageToolbar(slide, index, count));
    else header.append(element("span", "仅查看", "muted"));
}

function layoutImageSource(node, layers) {
    const assets = new Set(layoutAssetIds(layers));
    for (let entry = node; entry;) {
        if (assets.has(entry.asset_id)) return entry;
        const parent = entry.parent_id;
        if (parent == null || parent >= entry.id) break;
        entry = state.data.nodes.find((item) => item.id === parent);
    }
    return null;
}

function layoutCandidateSlot(node, layers) {
    const source = layoutImageSource(node, layers);
    if (source) return source.asset_id;
    const assets = layoutAssetIds(layers);
    if (assets.length <= 1) return assets[0] ?? null;
    const pageNodes = state.data.nodes.filter((item) => item.slide_id === node.slide_id);
    const nodesById = new Map(pageNodes.map((item) => [item.id, item]));
    const candidate = imageLineage(node, nodesById);
    const scores = new Map();
    for (const placed of pageNodes) {
        if (!assets.includes(placed.asset_id)) continue;
        const lineage = imageLineage(placed, nodesById);
        for (const [id, distance] of lineage) {
            if (!candidate.has(id)) continue;
            const score = candidate.get(id) + distance;
            scores.set(placed.asset_id, Math.min(score, scores.get(placed.asset_id) ?? Infinity));
        }
    }
    const nearest = [...scores].sort((left, right) => left[1] - right[1]);
    return nearest.length && (nearest.length === 1 || nearest[0][1] < nearest[1][1]) ? nearest[0][0] : null;
}

function imageLineage(node, nodesById) {
    const lineage = new Map([[node.id, 0]]);
    let current = node;
    while (current.parent_id != null && current.parent_id < current.id) {
        lineage.set(current.parent_id, lineage.size);
        current = nodesById.get(current.parent_id);
        if (!current) break;
    }
    return lineage;
}

function renderEditor(editor, slide, viewed, position, showTarget = false) {
    const path = "/slides/" + slide.id;
    const bar = element("div", undefined, "preview-bar");
    const caption = element("span", "#" + viewed.id + " · " + describe(viewed), "lineage");
    caption.title = caption.textContent;
    if (showTarget) {
        const openTarget = button(undefined, () => previewImage(viewed.id), "ghost edit-image-target");
        const label = "当前图片 #" + viewed.id;
        openTarget.title = "预览图片 #" + viewed.id;
        openTarget.setAttribute("aria-label", openTarget.title);
        openTarget.append(picture(viewed.id, "edit-image-thumb", true), element("span", label));
        bar.append(openTarget);
    }
    const adopted = slide.selected_node_id === viewed.id;
    const layers = parsePageLayout(slide);
    const wholePage = layers.length && layoutCandidateSlot(viewed, layers) === null;
    const adopt = button(adopted ? "取消采用" : wholePage ? "作为整页采用" : "采用这张",
        () => act(async () => {
            await api(path + "/select", "POST", { node: adopted ? null : viewed.id, edit_revision: slide.edit_revision });
            if (state.slide === slide.id) state.node = null;
        }),
        adopted ? "adopted" : "", false, "check");
    adopt.title = adopted ? "取消该页的采用标记" : wholePage ? "旧布局会保留在布局方案中" : "将这张图片应用到页面";
    bar.append(caption);
    const job = state.data.jobs.find((item) => item.id === viewed.generation_job_id);
    if (job) {
        const cost = element("span", job.model + " · " + jobCost(job), "job-cost");
        cost.title = "模型 " + job.model + "，" + jobCost(job);
        bar.append(cost);
    }
    if (!canEditProject()) {
        editor.append(bar);
        return;
    }
    bar.append(adopt);
    const source = layoutImageSource(viewed, layers);
    if (source && source.asset_id !== viewed.asset_id) {
        bar.append(button("替换布局中的原图", () => act(async () => {
            await api(path + "/replace-layout-image", "POST", {node: viewed.id, edit_revision: slide.edit_revision});
            if (state.slide === slide.id) state.node = null;
            toast("已替换布局中的原图。");
        }), "ghost", false, "image"));
    }
    bar.append(button("用这张图排版", () => void openPageLayout(state.deck, slide.id, position, {background: viewed}),
        "ghost", false, "deck"));
    bar.append(button("图片存为素材", () => materialFromNode(viewed, slide), "ghost", false, "image"));
    if (!adopted) {
        bar.append(button("移入回收站", () => moveCandidateToTrash(viewed.id), "ghost", false, "trash"));
    }
    editor.append(bar, candidateImageEditor(path, viewed, Boolean(source)));
}

function candidateImageEditor(path, viewed, canReplaceLayout) {
    const key = String(viewed.id);
    const form = element("form", undefined, "edit-form");
    const label = element("label");
    label.append(icon("edit"), element("span", "修改这张图"));
    label.htmlFor = "instruction";
    const prompt = element("textarea");
    prompt.id = "instruction";
    prompt.dataset.nodeId = key;
    prompt.maxLength = 4000;
    prompt.placeholder = "说明要改什么，例如：标题改成「2026 年度回顾」，其余不变";
    prompt.value = state.drafts.get(key) ?? "";
    prompt.oninput = () => {
        state.drafts.set(key, prompt.value);
    };
    prompt.onkeydown = (event) => {
        if (event.key === "Enter" && (event.ctrlKey || event.metaKey)) {
            event.preventDefault();
            form.requestSubmit();
        }
    };
    const head = element("div", undefined, "edit-head");
    head.append(label);
    const controls = element("div", undefined, "editor-actions");
    const hint = element("span", undefined, "hint");
    hint.append(element("kbd", "Ctrl"), " + ", element("kbd", "Enter"));
    const submit = element("button", undefined, "primary");
    submit.type = "submit";
    const submitLabel = element("span", editLabel());
    submitLabel.id = "edit-submit-label";
    submit.append(icon("branch"), submitLabel);
    const picker = element("div", undefined, "count-picker");
    picker.setAttribute("role", "group");
    picker.setAttribute("aria-label", "修改出几张");
    countPicker(picker, () => state.count, setCount);
    controls.append(hint, picker, submit);
    form.append(head, prompt, controls);
    form.onsubmit = (event) => {
        event.preventDefault();
        const instruction = prompt.value.trim();
        if (!instruction) {
            toast("写下要修改的内容");
            prompt.focus();
            return;
        }
        void act(async () => {
            await saveText();
            const request = { parent: viewed.id, instruction, count: state.count };
            if (canReplaceLayout && request.count === 1) {
                const layout = await api(path + "/layout");
                if (layoutImageSource(viewed, layout.layers)) request.layout_edit_revision = layout.edit_revision;
            }
            const result = await api(path + "/generate", "POST", request);
            watchJobs(result.jobs, request.layout_edit_revision !== undefined);
            state.drafts.delete(key);
        });
    };
    const imageEditor = element("details", undefined, "candidate-editor");
    imageEditor.open = state.imageEditorNode === viewed.id;
    imageEditor.ontoggle = () => {
        if (!imageEditor.isConnected) return;
        if (imageEditor.open) state.imageEditorNode = viewed.id;
        else if (state.imageEditorNode === viewed.id) state.imageEditorNode = null;
    };
    imageEditor.append(element("summary", "单独修改当前图片"), form);
    return imageEditor;
}

function renderText(slide) {
    $("text-card").hidden = !slide;
    if (!slide) {
        return;
    }
    // 页面要求在别处更新时同步到表单；本地有未保存或保存中的文字时不覆盖
    const form = $("text-form");
    for (const control of form.querySelectorAll("input, textarea, select, button")) {
        control.disabled = !canEditProject();
    }
    const changedSlide = Number(form.dataset.slide) !== slide.id;
    const revision = slide.requirements_revision;
    if (changedSlide || (!state.textDirty && state.pendingSaves === 0 && Number(form.dataset.revision) !== revision)) {
        form.dataset.slide = slide.id;
        form.dataset.revision = revision;
        $("text-type").value = slide.page_type;
        $("text-content").value = slide.content;
        $("text-required").value = slide.required_text;
        $("text-style").value = slide.local_style;
        state.textDirty = false;
    }
    const style = state.data.deck.style;
    $("deck-style-link").textContent = style ? "项目风格：" + style : "设置项目风格";
    $("deck-style-link").title = "所有页面共用的风格，点击修改";
}

function previewImage(node) {
    state.node = node;
    render();
}

function renderGallery(slide, nodes, jobs, presentation, master, position) {
    const list = $("gallery");
    list.replaceChildren();
    $("version-count").textContent = nodes.length ? String(nodes.length) : "";
    $("upload-button").disabled = !slide || !canEditProject();
    if (!slide) {
        return;
    }
    const working = (job) => ["queued", "running"].includes(job.status);
    // 失败的任务只在之后没有新任务时显示，避免堆积
    const lastOther = Math.max(0, ...jobs.filter((job) => job.status !== "failed").map((job) => job.id));
    for (const job of jobs.filter((item) => working(item) || (item.status === "failed" && item.id > lastOther))) {
        const tile = element("div", undefined, "tile placeholder");
        const box = element("div", undefined, "tile-box");
        if (job.status === "failed") {
            tile.classList.add("is-failed");
            const message = element("span", job.error_message || "生成失败", "failed");
            message.title = message.textContent;
            box.append(message, button("重试", () => act(async () => {
                const result = await api("/slides/" + slide.id + "/retry", "POST", { job: job.id });
                watchJobs([result.id]);
            }), "", !canEditProject(), "retry"));
        } else {
            box.append(element("span", job.parent_node_id === null ? "生成中" : "修改中", "status running"));
        }
        tile.title = job.instruction + "\n" + job.model + " · " + jobCost(job);
        tile.append(box, element("span", job.parent_node_id === null ? "新图片" : "修改 #" + job.parent_node_id, "tile-label"),
            element("span", job.model + " · " + jobCost(job), "tile-label tile-cost"));
        list.append(tile);
    }
    for (const node of nodes.toReversed()) {
        const tile = button(undefined, () => previewImage(node.id), "tile");
        tile.title = "#" + node.id + " · " + describe(node);
        tile.setAttribute("aria-label", tile.title);
        const focused = node.id === presentation.focus?.id;
        if (focused) {
            tile.classList.add("current");
            tile.setAttribute("aria-current", "true");
        }
        const box = element("span", undefined, "tile-box");
        const candidate = pagePresentation(slide, nodes, node, master);
        box.append(pageThumbnail(slide, position, candidate));
        const label = element("span", undefined, "tile-caption");
        label.append(element("span", "#" + node.id, "tile-label"));
        if (node.id === slide.selected_node_id) {
            const badge = element("span", undefined, "badge");
            badge.append(icon("check"), "采用");
            label.append(badge);
        } else if (focused && presentation.temporary) {
            label.append(element("span", "预览中", "tile-label"));
        } else if (presentation.assets.has(node.asset_id)) {
            label.append(element("span", "布局中", "tile-label"));
        }
        if (node.library_item_id !== null) {
            box.append(element("span", "素材库", "source-badge"));
        }
        tile.append(box, label);
        if (focused) list.prepend(tile);
        else list.append(tile);
    }
    if (list.childElementCount === 0) {
        list.append(element("p", "生成或上传的图片都保存在这里。", "muted gallery-empty"));
    }
}

function renderExports(exports, slides) {
    const selected = new Map(slides.filter((slide) => slide.selected_node_id !== null)
        .map((slide) => [slide.id, slide.selected_node_id]));
    $("discard-candidates").disabled = !canEditProject() || !state.data?.nodes.some((node) =>
        selected.has(node.slide_id) && selected.get(node.slide_id) !== node.id);
    const list = $("export-list");
    list.replaceChildren();
    const missing = slides.flatMap((slide, index) => slide.selected_node_id === null ? [index + 1] : []);
    const disabled = !canEditProject() || slides.length === 0;
    $("export-pptx").disabled = disabled;
    $("export-pdf").disabled = disabled || missing.length > 0;
    if (slides.length === 0) {
        list.append(element("p", "新建页面并为每页采用一张图片后即可导出。", "muted"));
    } else if (missing.length > 0) {
        list.append(element("p", "导出 PDF 前，请为第 " + missing.join("、") + " 页采用图片。", "muted"));
    } else if (exports.length === 0) {
        list.append(element("p", "暂无导出记录。", "muted"));
    }
    for (const item of exports) {
        const row = element("div", undefined, "export-row");
        row.append(element("span", item.format.toUpperCase(), "export-name"),
            element("span", item.slide_count + " 页", "muted"),
            element("span", statuses[item.status], "status " + item.status));
        if (item.status === "succeeded") {
            const link = element("a");
            link.append(icon("download"), "下载");
            link.href = "/api/exports/" + item.id;
            row.append(link);
        }
        if (item.error_message) {
            row.append(element("p", item.error_message, "failed"));
        }
        list.append(row);
    }
}

for (const slot of document.querySelectorAll("[data-icon]")) {
    slot.replaceChildren(icon(slot.dataset.icon));
}
applyTheme(document.documentElement.dataset.theme in themes ? document.documentElement.dataset.theme : "light", false);
$("theme-button").onclick = () => {
    applyTheme(document.documentElement.dataset.theme === "paper" ? "light" : "paper", true);
};
const openSettings = async () => {
    try {
        const settings = await api("/settings");
        $("settings-form").reset();
        $("settings-key").disabled = false;
        $("settings-model").value = settings.model;
        $("settings-size").value = settings.size;
        $("settings-concurrency").value = settings.generationConcurrency;
        $("settings-remove-row").hidden = !settings.savedKey;
        let hint = "输入密钥后，将使用当前 Windows 账户加密保存。";
        if (settings.savedKey) {
            hint = "已在本机保存，留空可保留原密钥。";
            if (settings.environmentKey) {
                hint += "移除后会使用环境变量中的密钥。";
            }
        } else if (settings.environmentKey) {
            hint = "正在使用环境变量中的密钥。填写后优先使用本机设置。";
        }
        $("settings-key-state").textContent = hint;
        $("settings-layout").open = !settings.layoutBase || !settings.layoutModel;
        $("settings-layout-base").value = settings.layoutBase;
        $("settings-layout-model").value = settings.layoutModel;
        $("settings-layout-key").disabled = false;
        $("settings-layout-remove-row").hidden = !settings.savedLayoutKey;
        $("settings-layout-key-state").textContent = settings.savedLayoutKey ? "已加密保存，留空会保留密钥。"
            : settings.environmentLayoutKey ? "正在使用环境变量中的密钥。" : "按接口要求填写。";
        $("settings-dialog").showModal();
    } catch (error) {
        toast(error.message);
    }
};
$("settings-button").onclick = openSettings;
$("home-settings").onclick = openSettings;
$("settings-remove").onchange = () => {
    $("settings-key").disabled = $("settings-remove").checked;
    $("settings-key").value = "";
};
$("settings-dialog").onclose = () => {
    $("settings-key").value = "";
    $("settings-layout-key").value = "";
};
$("settings-layout-remove").onchange = () => {
    $("settings-layout-key").disabled = $("settings-layout-remove").checked;
    $("settings-layout-key").value = "";
};
$("settings-form").onsubmit = (event) => {
    event.preventDefault();
    void act(async () => {
        const result = await api("/settings", "POST", {
            key: $("settings-key").value,
            model: $("settings-model").value,
            size: $("settings-size").value,
            generationConcurrency: Number($("settings-concurrency").value),
            removeKey: $("settings-remove").checked,
            layoutBase: $("settings-layout-base").value,
            layoutModel: $("settings-layout-model").value,
            layoutKey: $("settings-layout-key").value,
            removeLayoutKey: $("settings-layout-remove").checked
        });
        updateMode(result);
        $("settings-dialog").close();
        toast("模型设置已保存");
    });
};
$("home-new").onclick = createDeck;
$("text-form").oninput = () => {
    state.textDirty = true;
};
// 页面文字在离开输入区时自动保存
$("text-form").addEventListener("focusout", (event) => {
    if (!event.currentTarget.contains(event.relatedTarget)) {
        void saveText().catch((error) => toast(error.message));
    }
});
$("generate-image").onclick = () => {
    const text = readText();
    if (!text.content.trim() && !text.required_text.trim()) {
        toast("先写下这页的内容");
        $("text-content").focus();
        return;
    }
    const slide = state.slide;
    void act(async () => {
        await saveText();
        const result = await api("/slides/" + slide + "/generate", "POST", { parent: null, instruction: "", count: state.count });
        watchJobs(result.jobs);
    });
};
$("upload-button").onclick = () => $("upload-input").click();
$("upload-input").onchange = () => {
    const file = $("upload-input").files[0];
    $("upload-input").value = "";
    const slide = state.slide;
    if (file && slide !== null) {
        void act(async () => {
            await saveText();
            const result = await api("/slides/" + slide + "/upload", "POST", file);
            state.node = result.id;
        });
    }
};
const openStyle = () => {
    $("deck-style").value = state.data.deck.style;
    $("style-dialog").showModal();
};
$("style-button").onclick = openStyle;
$("deck-style-link").onclick = openStyle;
$("style-form").onsubmit = (event) => {
    event.preventDefault();
    void act(async () => {
        await api("/decks/" + state.deck + "/style", "POST", { style: $("deck-style").value });
        $("style-dialog").close();
    });
};
$("add-slide").onclick = () => addSlide();
window.addEventListener("hashchange", () => {
    if ($("text-form").dataset.slide) {
        void saveText().catch((error) => toast(error.message));
    }
    route();
});
$("name-form").onsubmit = (event) => {
    event.preventDefault();
    const action = nameAction;
    const title = $("name-input").value;
    void act(async () => {
        await action(title);
        $("name-dialog").close();
    });
};
$("exports-button").onclick = () => $("exports-dialog").showModal();
for (const format of ["pptx", "pdf"]) {
    $("export-" + format).onclick = () => act(() => api("/decks/" + state.deck + "/exports", "POST", { format }));
}
for (const item of document.querySelectorAll("[data-close]")) {
    item.onclick = () => $(item.dataset.close).close();
}
window.addEventListener("beforeunload", (event) => {
    if (state.textDirty || state.pendingSaves > 0) {
        void saveText().catch(() => {});
        event.preventDefault();
    }
});

// ---------- 一次出几张 ----------
const COUNTS = [1, 2, 3, 4];

function readStoredCount(name) {
    try {
        const value = Number(localStorage.getItem(name));
        return COUNTS.includes(value) ? value : 1;
    } catch {
        return 1;
    }
}

function storeCount(name, value) {
    try {
        localStorage.setItem(name, String(value));
    } catch {
        // 无法保存时只影响本次会话
    }
}

// 分段选择器：1 / 2 / 3 / 4 张。get 读当前值，set 写入新值
function countPicker(box, get, set) {
    box.replaceChildren();
    for (const value of COUNTS) {
        const item = button(value + " 张", () => {
            set(value);
            for (const other of box.children) {
                other.setAttribute("aria-pressed", String(other.dataset.value === String(value)));
            }
        }, "count-option");
        item.dataset.value = String(value);
        item.setAttribute("aria-pressed", String(get() === value));
        item.title = value === 1 ? "生成 1 张" : "一次生成 " + value + " 张候选图，按张计费";
        box.append(item);
    }
}

function generateLabel() {
    return state.count === 1 ? "生成候选图" : "生成 " + state.count + " 张候选图";
}

function editLabel() {
    return state.count === 1 ? "修改" : "修改出 " + state.count + " 张";
}

// 页面文字和修改框共用一个张数，切换任一处另一处同步
function setCount(value) {
    state.count = value;
    storeCount("slidebranch-count", value);
    $("image-submit-label").textContent = generateLabel();
    countPicker($("text-count"), () => state.count, setCount);
    const edit = document.querySelector(".edit-form .count-picker");
    if (edit) {
        countPicker(edit, () => state.count, setCount);
        $("edit-submit-label").textContent = editLabel();
    }
}

function watchJobs(ids, replaceLayout = false) {
    const group = { followed: false, replaceLayout };
    for (const id of ids) {
        state.watch.set(id, group);
    }
}

function formatBytes(value) {
    const units = ["B", "KB", "MB", "GB"];
    let size = value;
    let unit = 0;
    while (size >= 1024 && unit < units.length - 1) {
        size /= 1024;
        unit++;
    }
    return (unit === 0 ? String(size) : size.toFixed(1)) + " " + units[unit];
}

// ---------- 全部生成 ----------
function renderBatch(data) {
    $("generate-images-all").disabled = !data || data.slides.length === 0;
    const box = $("batch-progress");
    const batch = state.batch;
    box.replaceChildren();
    if (!batch || batch.deck !== state.deck || !data) {
        box.hidden = true;
        return;
    }
    const jobs = data.jobs.filter((job) => batch.jobs.includes(job.id));
    const done = jobs.filter((job) => job.status === "succeeded").length;
    const failed = jobs.filter((job) => job.status === "failed");
    const total = batch.jobs.length;
    const finished = done + failed.length === total;
    box.hidden = false;
    box.classList.toggle("has-failed", failed.length > 0);
    const head = element("div", undefined, "batch-head");
    let text = "全部生成 · " + done + "/" + total;
    if (finished && failed.length === 0) {
        text = "全部生成完成 · " + total + " 张";
    }
    head.append(element("strong", text));
    const close = button(undefined, () => {
        state.batch = null;
        render();
    }, "icon", false, "close");
    close.title = finished ? "关闭" : "隐藏进度（任务会继续）";
    close.setAttribute("aria-label", close.title);
    head.append(close);
    const bar = element("div", undefined, "batch-bar");
    const fill = element("span");
    fill.style.width = (total ? (done + failed.length) / total * 100 : 0) + "%";
    bar.append(fill);
    box.append(head, bar);
    if (failed.length > 0) {
        const row = element("div", undefined, "batch-failed");
        row.append(element("span", failed.length + " 张失败"),
            button("全部重试", () => act(async () => {
                for (const job of failed) {
                    const result = await api("/slides/" + job.slide_id + "/retry", "POST", { job: job.id });
                    batch.jobs = batch.jobs.map((id) => id === job.id ? result.id : id);
                    watchJobs([result.id]);
                }
            }), "ghost small", !canEditProject(), "retry"));
        box.append(row);
    }
}

function renderBatchDialog() {
    const slides = state.data.slides;
    const count = state.batchCount;
    const total = slides.length * count;
    $("batch-summary").replaceChildren(
        "共 ", element("strong", slides.length + " 页"), " × " + count + " 张 = ",
        element("strong", total + " 次生成"), "，每次成功都按当前模型计费。");
    $("batch-submit-label").textContent = "生成 " + total + " 张";
    const notes = $("batch-notes");
    notes.replaceChildren();
    const pages = (test) => slides.flatMap((slide, index) => test(slide) ? [index + 1] : []);
    const blank = pages((slide) => !slide.content.trim() && !slide.required_text.trim());
    const adopted = pages((slide) => slide.selected_node_id !== null);
    if (blank.length > 0) {
        notes.append(element("p", "第 " + blank.join("、") + " 页还没有写文字，只会按页面类型和风格生成。", "notice warn"));
    }
    if (adopted.length > 0) {
        notes.append(element("p", "第 " + adopted.join("、") + " 页已采用图片。新图片只加入候选，不会替换已采用的图。", "notice"));
    }
}

$("generate-images-all").onclick = () => {
    if (!state.data || state.data.slides.length === 0) {
        return;
    }
    void saveText().catch((error) => toast(error.message));
    countPicker($("batch-count"), () => state.batchCount, (value) => {
        state.batchCount = value;
        storeCount("slidebranch-batch-count", value);
        renderBatchDialog();
    });
    renderBatchDialog();
    $("batch-dialog").showModal();
};

$("batch-form").onsubmit = (event) => {
    event.preventDefault();
    const deck = state.deck;
    const count = state.batchCount;
    $("batch-dialog").close();
    void act(async () => {
        await saveText();
        const result = await api("/decks/" + deck + "/generate", "POST", { count });
        state.batch = { deck, jobs: result.jobs };
        watchJobs(result.jobs);
    });
};

// ---------- 导入文稿 ----------
$("import-deck").onclick = () => $("import-file").click();
$("import-file").onchange = async () => {
    const file = $("import-file").files[0];
    $("import-file").value = "";
    if (!file) {
        return;
    }
    try {
        if (file.size > 8 * 1024 * 1024) {
            throw new Error("JSON 文稿不能超过 8 MB。");
        }
        let input;
        try {
            input = JSON.parse(await file.text());
        } catch {
            throw new Error("文件不是有效的 JSON，可以下载模板对照格式。");
        }
        const result = await api("/decks/import", "POST", input);
        location.hash = "#/deck/" + result.id;
        toast("已导入 " + (input.slides?.length ?? 0) + " 页，可以点「全部生成」一次出图");
    } catch (error) {
        toast(error.message);
    }
};

state.count = readStoredCount("slidebranch-count");
state.batchCount = readStoredCount("slidebranch-batch-count");
setCount(state.count);

if (location.hash.startsWith("#/deck/")) {
    // 直接打开项目链接时不经过首页，单独取一次绘图模式
    void api("/decks").then(updateMode).catch(() => {});
} else if (!location.hash.startsWith("#/invite/")) {
    history.replaceState(null, "", "#/");
}
window.addEventListener("DOMContentLoaded", route, { once: true });
let lastPoll = 0;
setInterval(() => {
    if (state.busy || state.dragging || state.libraryDrag || !state.data || document.hidden) {
        return;
    }
    const pending = (item) => ["queued", "running"].includes(item.status);
    const working = state.data.jobs.some(pending) || state.data.exports.some(pending);
    if (!working && Date.now() - lastPoll < 15000) {
        return;
    }
    lastPoll = Date.now();
    void refresh().catch(() => {});
}, 1400);

