"use strict";

const $ = (id) => document.getElementById(id);
const state = {
    decks: [],
    deck: null,
    slide: null,
    node: null,
    data: null,
    serialized: "",
    request: 0,
    busy: false,
    // 修改指令草稿，按图片 ID 保存
    drafts: new Map(),
    // 已提交、等待完成后自动预览的任务：任务 ID → 同一次提交的分组。每组只自动切换一次预览
    watch: new Map(),
    // 生成/修改时每次出几张候选图，记在本机
    count: 1,
    // 「全部生成」每页张数与最近一次批量任务
    batchCount: 1,
    batch: null,
    textDirty: false,
    textSession: null,
    // 正在拖拽的页面；拖拽期间暂停自动刷新，避免列表被重绘打断
    dragging: null,
    // 正在从素材库拖出的素材 ID，与页面排序拖拽互斥
    libraryDrag: null,
    library: { open: false, all: [], items: [], tag: "", query: "", file: null },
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
    play: "M6 4l13 8-13 8Z",
    key: "M14 13a5.5 5.5 0 1 0-3-3L3 18v3h4v-3h3v-2l4-3ZM17 7h.01",
    layers: "M3 7l9-4 9 4-9 4-9-4ZM3 12l9 4 9-4M3 17l9 4 9-4",
    eye: "M2 12Q12-3 22 12 12 27 2 12ZM15 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0",
    eyeOff: "M3 3l18 18M9 5q7-2 13 7l-3 4M5 8l-3 4q6 9 13 7m-6-9a3 3 0 0 0 5 5",
    shield: "M12 3 4 6v6c0 4 4 7 8 9 4-2 8-5 8-9V6Zm-4 9 3 3 5-6",
    pulse: "M2 12h5l3-8 4 16 3-8h5",
    chart: "M4 3v17h17M9 15v-4m5 4V5m5 10V8",
    sheet: "M3 4h18v16H3ZM3 9h18M3 14h18M10 9v11",
    success: "M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0ZM7.5 12l3 3 6-6",
    error: "M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0ZM9 9l6 6M15 9l-6 6",
    warning: "M10 4a2.3 2.3 0 0 1 4 0l8 14a2 2 0 0 1-2 3H4a2 2 0 0 1-2-3ZM12 9v4m0 4h.01",
    settings: "M3 7h7m4 0h7M3 17h11m4 0h3M10 4v6m4 4v6",
    branch: "M6 3v12M18 9a3 3 0 1 0 0-6 3 3 0 0 0 0 6ZM6 21a3 3 0 1 0 0-6 3 3 0 0 0 0 6ZM18 9a9 9 0 0 1-9 9",
    deck: "M3 4h18v12H3zM8 20h8M12 16v4",
    plus: "M12 5v14M5 12h14",
    cloud: "M6 19a5 5 0 0 1-1-9.9 7 7 0 0 1 13.6 1A4.5 4.5 0 0 1 18 19Z",
    user: "M16 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0ZM4 21a8 7 0 0 1 16 0",
    invite: "M13 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0ZM2 21a7 7 0 0 1 14 0m3-14v6m-3-3h6",
    save: "M4 3h12l5 5v12a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1ZM8 3v6h7V3M7 21v-7h10v7",
    search: "M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0ZM16 16l5 5",
    grid: "M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z",
    list: "M8 5h13M8 12h13M8 19h13M3 5h.5M3 12h.5M3 19h.5",
    chevron: "M6 9l6 6 6-6",
    text: "M4 7V4h16v3M12 4v16M8 20h8",
    palette: "M12 3a9 9 0 1 0 0 18c1.1 0 1.6-.9 1.2-1.8-.5-1-.1-2.2 1.1-2.2H17a4 4 0 0 0 4-4c0-5.5-4-10-9-10ZM7.5 11.5h.01M10.5 7.5h.01M15.5 8.5h.01",
    download: "M12 3v12M7 10l5 5 5-5M3 15v4q0 2 2 2h14q2 0 2-2v-4",
    trash: "M4 7h16M10 11v6M14 11v6M5 7l1 13h12l1-13M9 7V4h6v3",
    close: "M6 6l12 12M18 6 6 18",
    up: "M12 19V5M6 11l6-6 6 6",
    down: "M12 5v14M6 13l6 6 6-6",
    insert: "M12 8v8M8 12h8M4 4h16v16H4z",
    rename: "M4 20h4L19 9l-4-4L4 16v4ZM13 7l4 4",
    edit: "M4 20h4L19 9l-4-4L4 16v4Z",
    sparkle: "M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8L12 3ZM19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8L19 16Z",
    upload: "M12 16V3M7 8l5-5 5 5M3 15v4q0 2 2 2h14q2 0 2-2v-4",
    check: "M5 12l5 5 9-10",
    image: "M3 5h18v14H3zM3 16l5-5 4 4 3-3 6 6M15.5 9.5h.01",
    mail: "M3 5h18v14H3zM3 6l9 7 9-7",
    slides: "M3 5h18v12H3zM7 21h10",
    file: "M14 3H6v18h12V7l-4-4ZM14 3v4h4",
    retry: "M4 12a8 8 0 0 1 14-5.3L20 9M20 4v5h-5M20 12a8 8 0 0 1-14 5.3L4 15M4 20v-5h5",
    restore: "M3 12a9 9 0 1 0 3-6.7L3 8M3 3v5h5",
    home: "M3 11l9-7 9 7M5 9.5V20h5v-6h4v6h5V9.5",
    theme: "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 3v18M12 8h5M12 12h7M12 16h5"
};
const themes = { light: "简洁", paper: "暖纸", night: "星夜" };
function nextTheme(current) {
    const names = Object.keys(themes);
    return names[(names.indexOf(current) + 1) % names.length];
}

function applyTheme(name, remember) {
    document.documentElement.dataset.theme = name;
    const next = nextTheme(name);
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

function picture(node, style, lazy = false) {
    const image = element("img", undefined, style);
    image.src = "/api/nodes/" + node;
    image.alt = "";
    if (lazy) {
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
        if (response.status === 401 && !path.startsWith("/cloud/") && path !== "/invitations/accept") {
            document.dispatchEvent(new Event("slidebranch-login-required"));
        }
        const error = new Error(result.error || "操作失败");
        error.status = response.status;
        throw error;
    }
    return result;
}

function showError(error) {
    toast(error.message, "error");
}

function toast(message, type = "success") {
    clearTimeout(toastTimer);
    const focusedDialog = document.activeElement?.closest("dialog[open]");
    const container = focusedDialog ?? document.querySelector("dialog[open]") ?? document.body;
    const notice = $("toast");
    container.append(notice);
    notice.dataset.type = type;
    notice.replaceChildren(icon(type), element("span", message));
    notice.hidden = false;
    toastTimer = setTimeout(() => {
        notice.hidden = true;
    }, 4800);
}

// 等待确认期间，原弹窗留在下层，取消后由浏览器还原焦点。
function confirmAction(title, message, label, tone = "danger") {
    const dialog = $("confirm-dialog");
    if (dialog.open) {
        return Promise.resolve(false);
    }
    let symbol = "trash";
    if (tone === "restore") {
        symbol = "restore";
    } else if (tone === "danger") {
        symbol = "warning";
    }
    dialog.querySelector(".dialog-mark").replaceChildren(icon(symbol));
    dialog.dataset.tone = tone;
    $("confirm-title").textContent = title;
    $("confirm-message").textContent = message;
    $("confirm-accept").textContent = label;
    const currentRoute = location.hash;
    dialog.returnValue = "";
    return new Promise((resolve) => {
        dialog.addEventListener("close", () => {
            resolve(dialog.returnValue === "accept" && currentRoute === location.hash);
        }, { once: true });
        dialog.showModal();
    });
}

function setPending(control, pending) {
    if (control) {
        control.disabled = pending;
        control.setAttribute("aria-busy", String(pending));
    }
}

async function act(action, control) {
    if (state.busy) {
        return;
    }
    state.busy = true;
    setPending(control, true);
    try {
        await action();
        await refresh(true);
    } catch (error) {
        toast(error.message, "error");
        await refresh(true).catch(() => {
            // 保留原操作的错误提示。
        });
    } finally {
        setPending(control, false);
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
    state.decks = result.decks;
    renderProjects();
}

function renderProjects() {
    const grid = $("deck-grid");
    const query = $("deck-search").value.trim().toLowerCase();
    const decks = state.decks.filter((deck) => {
        return deck.title.toLowerCase().includes(query);
    });
    const sort = $("deck-sort").value;
    decks.sort((a, b) => {
        if (sort === "title") {
            return a.title.localeCompare(b.title, "zh-CN", { numeric: true });
        }
        if (sort === "pages") {
            return b.slide_count - a.slide_count;
        }
        return b.updated_at.localeCompare(a.updated_at);
    });
    $("deck-count").textContent = String(decks.length);
    $("home-empty").hidden = state.decks.length > 0;
    grid.replaceChildren();
    if (decks.length === 0 && state.decks.length > 0) {
        const empty = element("div", undefined, "project-placeholder");
        const reset = button("清除搜索", () => {
            $("deck-search").value = "";
            renderProjects();
            $("deck-search").focus();
        }, "ghost");
        empty.append(emptyIcon("search"), element("h3", "没有匹配的项目"), reset);
        grid.append(empty);
    }
    for (const deck of pagedItems(grid, decks, query + sort, renderProjects)) {
        grid.append(projectCard(deck));
    }
}

function projectCard(deck) {
    const card = element("div", undefined, "deck-card");
    const open = element("a", undefined, "deck-open");
    open.href = "#/deck/" + deck.id;
    open.title = deck.title;
    const cover = element("span", undefined, "deck-cover");
    if (deck.cover_node_id !== null) {
        cover.append(picture(deck.cover_node_id, "thumb", true));
    } else {
        const placeholder = element("span", undefined, "thumb");
        let caption = "空白项目";
        if (deck.slide_count > 0) {
            caption = "首页未采用图片";
        }
        placeholder.dataset.palette = deck.id % 4;
        const title = element("span", deck.title, "poster-title");
        title.setAttribute("aria-hidden", "true");
        placeholder.append(title, element("span", caption, "poster-caption"));
        cover.append(placeholder);
    }
    const info = element("span", undefined, "deck-info");
    info.append(element("strong", deck.title),
        element("small", deck.slide_count + " 页 · " + formatBytes(deck.storage.total_bytes), "deck-size"),
        element("small", "更新于 " + formatTime(deck.updated_at), "deck-time"));
    open.append(cover, info);
    card.append(open);
    if (deck.access === "owner") {
        const remove = button(undefined, () => {
            deleteDeck(deck);
        }, "icon danger deck-delete", false, "trash");
        remove.title = "删除项目";
        remove.setAttribute("aria-label", "删除项目「" + deck.title + "」");
        card.append(remove);
    } else {
        let role = "可编辑";
        if (deck.access === "viewer") {
            role = "仅查看";
        }
        cover.append(element("small", "共享 · " + role, "shared-label"));
    }
    return card;
}

function setProjectView(list) {
    const grid = $("deck-grid");
    const before = new Map();
    if (!reducedMotion.matches && grid.classList.contains("list-view") !== list) {
        for (const card of grid.children) before.set(card, card.getBoundingClientRect());
    }
    $("deck-grid").classList.toggle("list-view", list);
    for (const [card, rect] of before) {
        const next = card.getBoundingClientRect();
        if (next.top > innerHeight || next.bottom < 0 || !card.animate) continue;
        card.animate([{ translate: (rect.left - next.left) + "px " + (rect.top - next.top) + "px", opacity: .35 },
            { translate: "0 0", opacity: 1 }], { duration: 320, easing: "cubic-bezier(.2,.75,.25,1)" });
    }
    $("grid-view").setAttribute("aria-pressed", String(!list));
    $("list-view").setAttribute("aria-pressed", String(list));
}

async function deleteDeck(deck) {
    const message = "「" + deck.title + "」的页面、图片和导出记录会一起移入回收站，保留期内可以恢复。";
    if (!await confirmAction("将项目移入回收站？", message, "移入回收站", "trash")) {
        return;
    }
    try {
        await api("/decks/" + deck.id, "DELETE");
        toast("已将「" + deck.title + "」移入回收站");
        await loadHome();
    } catch (error) {
        toast(error.message, "error");
    }
}

function showView(name) {
    $("screening").close();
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
            toast(error.message, "error");
            location.hash = "#/";
        });
        return;
    }
    showView("home");
    clearDeckState();
    document.title = "SlideBranch · 演示稿工作台";
    void loadHome().catch(showError);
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
    mode.title = result.provider;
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
        return;
    }
    const active = document.activeElement;
    const preservePrompt = active?.id === "instruction";
    let selectionStart;
    let selectionEnd;
    if (preservePrompt) {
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
    if (preservePrompt && $("instruction")) {
        $("instruction").focus({ preventScroll: true });
        $("instruction").setSelectionRange(selectionStart, selectionEnd);
    }
}

function askName({ heading, label, hint, submit, symbol }, value, action) {
    $("name-mark").replaceChildren(icon(symbol));
    $("name-label").textContent = label;
    $("name-hint").textContent = hint;
    $("name-submit").textContent = submit;
    $("name-input").placeholder = "输入" + label;
    nameAction = action;
    $("name-heading").textContent = heading;
    $("name-input").value = value;
    $("name-dialog").showModal();
    $("name-input").select();
}

function createDeck() {
    askName({
        heading: "新建项目",
        label: "项目名称",
        hint: "从一份空白演示稿开始。",
        submit: "创建项目",
        symbol: "plus"
    }, "", async (title) => {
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

// 预览默认显示采用的图片；还没采用时显示最新的一张
function defaultNode(slide) {
    if (slide.selected_node_id !== null) {
        return slide.selected_node_id;
    }
    const nodes = state.data.nodes.filter((node) => node.slide_id === slide.id);
    return nodes.at(-1)?.id ?? null;
}

// 提交的任务完成后，预览自动切到新图片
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
                state.node = node.id;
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

function libraryPath(withFilters) {
    const params = new URLSearchParams();
    if (withFilters && state.library.query) {
        params.set("q", state.library.query);
    }
    if (withFilters && state.library.tag) {
        params.set("tag", state.library.tag);
    }
    const text = params.toString();
    return "/library" + (text ? "?" + text : "");
}

// 标签筛选项来自完整列表；有筛选条件时再取一次筛选结果
async function loadLibrary() {
    const all = (await api(libraryPath(false))).items;
    let items = all;
    if (state.library.query || state.library.tag) {
        items = (await api(libraryPath(true))).items;
    }
    state.library.all = all;
    state.library.items = items;
    renderLibrary();
}

function setLibraryOpen(open) {
    state.library.open = open;
    $("library").hidden = !open;
    $("workspace").classList.toggle("library-open", open);
    $("library-button").setAttribute("aria-pressed", String(open));
    if (open) {
        void loadLibrary().catch(showError);
    }
}

function renderLibrary() {
    const all = state.library.all;
    $("library-count").textContent = all.length ? String(all.length) : "";
    const tags = [...new Set(all.flatMap((item) => item.tags))].sort((a, b) => a.localeCompare(b, "zh-CN"));
    if (state.library.tag && !tags.includes(state.library.tag)) {
        tags.unshift(state.library.tag);
    }
    const filter = $("library-filter");
    filter.replaceChildren();
    filter.hidden = tags.length === 0;
    for (const tag of ["", ...tags]) {
        const chip = button(tag || "全部", () => {
            state.library.tag = tag;
            void loadLibrary().catch(showError);
        }, "chip");
        chip.setAttribute("aria-pressed", String(state.library.tag === tag));
        filter.append(chip);
    }
    const list = $("library-list");
    list.replaceChildren();
    if (state.library.items.length === 0) {
        list.append(element("p", all.length ? "没有符合条件的素材。" : "还没有素材。点「上传」添加图片。", "muted gallery-empty"));
    }
    for (const item of pagedItems(list, state.library.items, state.library.tag + ":" + state.library.items.map(i => i.id).join(","), renderLibrary)) {
        const card = element("div", undefined, "library-card");
        card.draggable = true;
        card.title = item.name + "（拖到左侧页面加入候选图）";
        const image = element("img", undefined, "thumb");
        image.src = "/api/library/" + item.id + "/image";
        image.alt = "";
        image.loading = "lazy";
        image.draggable = false;
        const info = element("div", undefined, "library-info");
        info.append(element("strong", item.name));
        if (item.tags.length) {
            const tagRow = element("span", undefined, "library-tags");
            for (const tag of item.tags) {
                tagRow.append(element("span", tag, "tag"));
            }
            info.append(tagRow);
        }
        const foot = element("span", undefined, "library-foot");
        // 不便拖拽时（键盘、触屏）可直接加入当前页
        foot.append(element("small", "拖入 " + item.usage_count + " 次", "muted"),
            button("加入当前页", () => addMaterial(state.slide, item), "ghost small", state.slide === null, "plus"));
        info.append(foot);
        card.append(image, info);
        card.ondragstart = (event) => {
            state.libraryDrag = item;
            event.dataTransfer.effectAllowed = "copy";
            event.dataTransfer.setData("text/plain", item.name);
            requestAnimationFrame(() => card.classList.add("dragging"));
        };
        card.ondragend = () => {
            card.classList.remove("dragging");
            clearDropMarks();
            state.libraryDrag = null;
        };
        list.append(card);
    }
}

function addMaterial(slideId, item) {
    if (slideId === null || !state.data) {
        return;
    }
    const index = state.data.slides.findIndex((slide) => slide.id === slideId);
    void act(async () => {
        await saveText();
        await api("/slides/" + slideId + "/library", "POST", { item: item.id });
        toast("已把「" + item.name + "」加入第 " + (index + 1) + " 页的候选图");
        await loadLibrary().catch(() => {});
    });
}

function readTags(text) {
    return [...new Set(text.split(/[,，、;；\n]/).map((tag) => tag.trim()).filter(Boolean))];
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

// 同一份草稿按顺序使用上次成功保存的版本，不能用后台轮询拿到的新版替换编辑起点。
function saveText() {
    const draft = state.textSession;
    if (!draft || !state.textDirty) {
        return state.pendingSaves ? state.saving : Promise.resolve();
    }
    const fields = readText();
    state.textDirty = false;
    state.pendingSaves++;
    const run = state.saving.catch(() => {}).then(async () => {
        try {
            const revision = draft.revision;
            const saved = await api("/slides/" + draft.slide + "/requirements", "POST", { ...fields, revision });
            draft.revision = saved.revision;
            // 失焦保存后可立即选图。只推进自己的这次编辑，不接受轮询中其他人的未知改动。
            const page = state.data?.slides.find((s) => s.id === draft.slide);
            if (page && page.requirements_revision === revision && saved.revision !== revision) {
                Object.assign(page, fields, { requirements_revision: saved.revision });
                page.edit_revision++;
            }
        } catch (error) {
            if (state.textSession === draft) {
                state.textDirty = true;
                if (error.status === 409) {
                    error.message = "其他人已更新页面。本机草稿未保存，请复制需保留的文字后载入新版。";
                    showTextConflict(draft);
                }
            }
            throw error;
        } finally {
            state.pendingSaves--;
        }
    });
    state.saving = run;
    return run;
}

function showTextConflict(draft) {
    if ($("text-conflict")) return;
    const control = button("草稿未保存，载入最新文字", async () => {
        if (!await confirmAction("载入最新文字？", "本机未保存的文字将被替换，请先复制需要保留的内容。", "载入新版")) return;
        try {
            await refresh(true);
            if (state.textSession === draft) {
                state.textSession = null;
                renderText(state.data.slides.find((s) => s.id === draft.slide));
            }
        } catch (error) {
            showError(error);
        }
    }, "ghost danger", false, "warning");
    control.id = "text-conflict";
    $("text-form").prepend(control);
}

async function selectSlide(slide) {
    try {
        await saveText();
    } catch (error) {
        showError(error);
        return;
    }
    if (state.textDirty || !state.data?.slides.some((s) => s.id === slide.id)) return;
    state.slide = slide.id;
    state.node = defaultNode(slide);
    render();
}

function canEditProject() {
    return state.data?.access !== "viewer";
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
    if (!editing) $("generate-all").disabled = true;
    $("members-button").hidden = data?.access !== "owner";
    $("slide-count").textContent = data ? String(slides.length) : "";
    renderSlides(slides);
    renderStage(slide, index, slides.length, viewed);
    renderText(slide);
    renderGallery(slide, nodes, jobs);
    renderExports(data?.exports ?? [], slides);
    renderDeckCost(data?.costs);
    $("library-button").disabled = !data;
}

function renderSlides(slides) {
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
        if (slide.selected_node_id !== null) {
            const thumb = picture(slide.selected_node_id, "thumb", true);
            thumb.draggable = false;
            card.append(thumb);
        } else if (state.data.nodes.some((node) => node.slide_id === slide.id)) {
            card.append(element("span", "未采用", "thumb"));
        } else {
            card.append(element("span", "空白页", "thumb"));
        }
        const caption = slide.title || (slide.content || slide.required_text).split("\n")[0] || slide.page_type;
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

// 放映只读取已采用的版本，不改变编辑器里当前查看的候选图。
function startScreening(index) {
    const dialog = $("screening");
    const frame = $("screen-frame");
    const pages = state.data.slides.map(slide => slide.selected_node_id);
    const overview = $("screen-overview");
    const toggle = $("screen-grid");
    function setOverview(open) {
        if (open && !overview.childElementCount) {
            pages.forEach((id, i) => {
                const tile = button(undefined, () => {
                    showPage(i);
                    setOverview(false);
                }, "screen-tile");
                tile.setAttribute("aria-label", "第 " + (i + 1) + " 页");
                tile.append(id == null ? element("span", "未生成") : picture(id, "thumb", true),
                    element("small", String(i + 1)));
                overview.append(tile);
            });
        }
        overview.hidden = !open;
        frame.hidden = open;
        toggle.setAttribute("aria-pressed", String(open));
        if (open) {
            overview.children[index].setAttribute("aria-current", "page");
            overview.children[index].focus();
        }
        else toggle.focus();
    }
    toggle.onclick = () => setOverview(overview.hidden);
    function showPage(page) {
        if (page < 0 || page >= pages.length) return;
        overview.children[index]?.removeAttribute("aria-current");
        index = page;
        overview.children[index]?.setAttribute("aria-current", "page");
        if (!overview.hidden) overview.children[index].focus();
        const id = pages[index];
        if (id == null) {
            frame.replaceChildren(element("p", "第 " + (index + 1) + " 页尚未采用图片"));
        } else {
            const image = picture(id, "screen-image");
            image.alt = "第 " + (index + 1) + " 页";
            image.onerror = () => image.replaceWith(element("p", "图片加载失败"));
            frame.replaceChildren(image);
        }
        $("screen-count").textContent = (index + 1) + " / " + pages.length;
        $("screen-progress").style.transform = "scaleX(" + ((index + 1) / pages.length) + ")";
        $("screen-prev").disabled = index === 0;
        $("screen-next").disabled = index === pages.length - 1;
    }
    $("screen-prev").onclick = () => showPage(index - 1);
    $("screen-next").onclick = () => showPage(index + 1);
    $("screen-exit").onclick = () => dialog.close();
    dialog.onkeydown = event => {
        if (event.altKey || event.ctrlKey || event.metaKey) return;
        if (event.key.toLowerCase() === "g" && !event.repeat) toggle.click();
        if (event.key === "ArrowRight" || event.key === "ArrowLeft") {
            event.preventDefault();
            showPage(index + (event.key === "ArrowRight" ? 1 : -1));
        }
    };
    dialog.onclose = () => {
        frame.replaceChildren();
        overview.replaceChildren();
        overview.hidden = true;
        frame.hidden = false;
        toggle.setAttribute("aria-pressed", "false");
    };
    showPage(index);
    dialog.showModal();
}

function renderStage(slide, index, count, viewed) {
    const header = $("page-header");
    const preview = $("preview");
    const editor = $("editor");
    header.replaceChildren();
    preview.replaceChildren();
    editor.replaceChildren();
    preview.classList.toggle("empty", !viewed);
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
    const path = "/slides/" + slide.id;
    const toolbar = element("div", undefined, "toolbar");
    const up = button("上移", () => act(() => api(path + "/move", "POST", { direction: "up" })), "ghost", index === 0, "up");
    const down = button("下移", () => act(() => api(path + "/move", "POST", { direction: "down" })), "ghost", index === count - 1, "down");
    const insert = button("在后面新建页", () => addSlide(slide.id), "ghost", false, "insert");
    const remove = button("删除", async () => {
        const message = "第 " + (index + 1) + " 页和其中的图片将一起移入回收站，保留期内可以恢复。";
        if (await confirmAction("移除这一页？", message, "移入回收站", "trash")) {
            await act(async () => {
                await api(path, "DELETE");
            });
        }
    }, "ghost danger", false, "trash");
    for (const item of [up, down, insert, remove]) {
        item.title = item.textContent;
    }
    toolbar.append(up, down, element("span", undefined, "toolbar-sep"), insert,
        element("span", undefined, "toolbar-sep"), remove);
    const actions = element("div", undefined, "page-actions");
    actions.append(toolbar);
    const title = element("div", undefined, "page-title");
    title.append(element("span", (index + 1) + " / " + count, "page-number"),
        element("h1", slide.title || "第 " + (index + 1) + " 页"));
    if (canEditProject()) {
        const rename = button(undefined, () => askName({
            heading: "重命名页面", label: "页面标题", hint: "用于页面列表和版本对比，不会修改图片。",
            submit: "保存", symbol: "rename"
        }, slide.title, async (name) => {
            await saveText();
            await api(path + "/rename", "POST", { title: name, edit_revision: slide.edit_revision });
        }), "icon", false, "rename");
        rename.title = "重命名页面";
        rename.setAttribute("aria-label", rename.title);
        title.append(rename);
    }
    const play = button("放映", () => startScreening(index), "screen-start", false, "play");
    play.title = "从当前页放映已采用的图片";
    title.append(play);
    header.append(title);
    if (canEditProject()) header.append(actions);
    else header.append(element("span", "仅查看", "muted"));
    if (!viewed) {
        const empty = element("div", undefined, "empty-content");
        let hint = "项目成员还未为这一页添加图片。";
        if (canEditProject()) {
            hint = "填写页面文字来生成图片，或直接上传一张图片。";
        }
        empty.append(emptyIcon("image"), element("h2", "还没有图片"),
            element("p", hint, "empty-summary"));
        preview.append(empty);
        return;
    }
    const image = picture(viewed.id);
    image.alt = "第 " + (index + 1) + " 页的图片 #" + viewed.id;
    preview.append(image);
    renderEditor(editor, slide, viewed);
}

function renderEditor(editor, slide, viewed) {
    const path = "/slides/" + slide.id;
    const bar = element("div", undefined, "preview-bar");
    const caption = element("span", "#" + viewed.id + " · " + describe(viewed), "lineage");
    caption.title = caption.textContent;
    const adopted = slide.selected_node_id === viewed.id;
    const adopt = button(adopted ? "取消采用" : "采用这张",
        () => act(async () => {
            await saveText();
            await api(path + "/select", "POST", { node: adopted ? null : viewed.id, edit_revision: slide.edit_revision });
        }),
        adopted ? "adopted" : "", false, "check");
    adopt.title = adopted ? "取消该页的导出图片" : "导出时使用这张图片";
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
    if (state.data?.access === "owner") {
        bar.append(button("分享到云端", () => openCloudShare(viewed.id), "ghost cloud-share-button", false, "upload"));
    }
    if (!adopted) {
        bar.append(button("移入回收站", () => moveCandidateToTrash(viewed.id), "ghost", false, "trash"));
    }

    const key = String(viewed.id);
    const form = element("form", undefined, "edit-form");
    const label = element("label");
    label.append(icon("edit"), element("span", "修改这张图"));
    label.htmlFor = "instruction";
    const prompt = element("textarea");
    prompt.id = "instruction";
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
            toast("写下要修改的内容", "warning");
            prompt.focus();
            return;
        }
        void act(async () => {
            await saveText();
            const result = await api(path + "/generate", "POST", { parent: viewed.id, instruction, count: state.count });
            watchJobs(result.jobs);
            state.drafts.delete(key);
        });
    };
    editor.append(bar, form);
}

function renderText(slide) {
    $("text-card").hidden = !slide;
    if (!slide) {
        state.textSession = null;
        state.textDirty = false;
        $("text-conflict")?.remove();
        return;
    }
    // 页面要求在别处更新时同步到表单；本地有未保存或保存中的文字时不覆盖
    const form = $("text-form");
    for (const control of form.querySelectorAll("input, textarea, select, button")) {
        control.disabled = !canEditProject();
    }
    const changedSlide = state.textSession?.slide !== slide.id;
    const revision = slide.requirements_revision;
    if (changedSlide || (!state.textDirty && state.pendingSaves === 0 && state.textSession.revision < revision)) {
        $("text-conflict")?.remove();
        state.textSession = { slide: slide.id, revision };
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

function renderGallery(slide, nodes, jobs) {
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
        const tile = button(undefined, () => {
            state.node = node.id;
            render();
        }, "tile");
        tile.title = "#" + node.id + " · " + describe(node);
        tile.setAttribute("aria-label", tile.title);
        if (node.id === state.node) {
            tile.classList.add("current");
            tile.setAttribute("aria-current", "true");
        }
        const box = element("span", undefined, "tile-box");
        box.append(picture(node.id, "", true));
        if (node.id === slide.selected_node_id) {
            const badge = element("span", undefined, "badge");
            badge.append(icon("check"), "采用");
            box.append(badge);
        }
        if (node.library_item_id !== null) {
            box.append(element("span", "素材库", "source-badge"));
        }
        tile.append(box, element("span", "#" + node.id, "tile-label"));
        list.append(tile);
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
    const disabled = !canEditProject() || slides.length === 0 || missing.length > 0;
    $("export-pptx").disabled = disabled;
    $("export-pdf").disabled = disabled;
    if (slides.length === 0) {
        list.append(element("p", "新建页面并为每页采用一张图片后即可导出。", "muted"));
    } else if (missing.length > 0) {
        list.append(element("p", "第 " + missing.join("、") + " 页还没有采用图片。", "muted"));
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
    const change = () => applyTheme(nextTheme(document.documentElement.dataset.theme), true);
    if (!document.startViewTransition || reducedMotion.matches) return change();
    const rect = $("theme-button").getBoundingClientRect();
    document.documentElement.style.setProperty("--theme-origin",
        (rect.left + rect.width / 2) + "px " + (rect.top + rect.height / 2) + "px");
    document.startViewTransition(change);
};
const settingsNav = document.querySelector(".settings-nav");
const settingsTabs = Array.from(settingsNav.querySelectorAll("[role=tab]"));
const compactSettings = window.matchMedia("(max-width: 700px)");
function updateSettingsOrientation() {
    let orientation = "vertical";
    if (compactSettings.matches) {
        orientation = "horizontal";
    }
    settingsNav.setAttribute("aria-orientation", orientation);
}
compactSettings.addEventListener("change", updateSettingsOrientation);
updateSettingsOrientation();
const sizeOptions = document.querySelectorAll(".size-options button");

function selectSettingsTab(selected) {
    for (const tab of settingsTabs) {
        const active = tab === selected;
        tab.setAttribute("aria-selected", String(active));
        $(tab.getAttribute("aria-controls")).hidden = !active;
        tab.tabIndex = -1;
        if (active) {
            tab.tabIndex = 0;
        }
    }
}

for (const [index, tab] of settingsTabs.entries()) {
    tab.onclick = () => {
        selectSettingsTab(tab);
    };
    tab.onkeydown = (event) => {
        const count = settingsTabs.length;
        const next = {
            ArrowUp: (index + count - 1) % count,
            ArrowLeft: (index + count - 1) % count,
            ArrowDown: (index + 1) % count,
            ArrowRight: (index + 1) % count,
            Home: 0,
            End: count - 1
        }[event.key];
        if (next !== undefined) {
            event.preventDefault();
            selectSettingsTab(settingsTabs[next]);
            settingsTabs[next].focus();
        }
    };
}

function updateSizeOptions() {
    for (const option of sizeOptions) {
        option.setAttribute("aria-pressed", String($("settings-size").value === option.dataset.size));
    }
}

for (const option of sizeOptions) {
    option.onclick = () => {
        $("settings-size").value = option.dataset.size;
        updateSizeOptions();
    };
}
$("settings-size").oninput = updateSizeOptions;

function revealKey(visible) {
    const control = $("reveal-key");
    control.setAttribute("aria-pressed", String(visible));
    if (visible) {
        $("settings-key").type = "text";
        control.title = "隐藏输入的密钥";
        control.replaceChildren(icon("eyeOff"));
    } else {
        $("settings-key").type = "password";
        control.title = "显示输入的密钥";
        control.replaceChildren(icon("eye"));
    }
}
$("reveal-key").onclick = () => {
    revealKey($("settings-key").type === "password");
};

const openSettings = async () => {
    try {
        const settings = await api("/settings");
        $("settings-form").reset();
        selectSettingsTab($("service-tab"));
        $("settings-form").elements.theme.value = document.documentElement.dataset.theme;
        revealKey(false);
        $("reveal-key").disabled = false;
        $("settings-key").disabled = false;
        $("settings-model").defaultValue = settings.model;
        $("settings-size").defaultValue = settings.size;
        updateSizeOptions();
        $("settings-concurrency").defaultValue = settings.generationConcurrency;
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
        $("settings-dialog").showModal();
    } catch (error) {
        toast(error.message, "error");
    }
};
$("settings-button").onclick = openSettings;
$("deck-search").oninput = renderProjects;
document.addEventListener("keydown", event => {
    if (event.key !== "/" || event.ctrlKey || event.altKey || event.metaKey || event.isComposing ||
        $("home").hidden || document.querySelector("dialog[open]") ||
        event.target.closest("input, textarea, select, [contenteditable]")) return;
    event.preventDefault();
    $("deck-search").select();
});

const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)");
function setupLauncher() {
    const dialog = $("launcher");
    const input = $("command-query");
    const list = $("command-list");
    const actions = [
        ["home-new", "新建项目"], ["import-deck", "导入文稿"], ["home-trash", "回收站"],
        ["home-link", "返回工作台", "home"], ["add-slide", "添加页面"], ["library-button", "素材库"],
        ["style-button", "项目风格"], ["history-button", "版本历史"], ["exports-button", "导出"],
        ["cloud-button", "云端图库"], ["theme-button", "切换主题"], ["settings-button", "设置"]
    ];
    let selected;
    function select(row) {
        selected?.setAttribute("aria-selected", "false");
        selected = row;
        if (!row) return input.removeAttribute("aria-activedescendant");
        row.setAttribute("aria-selected", "true");
        input.setAttribute("aria-activedescendant", row.id);
        row.scrollIntoView({ block: "nearest" });
    }
    function render() {
        list.replaceChildren();
        const query = input.value.trim().toLowerCase();
        function add(label, glyph, group, run) {
            if (!label.toLowerCase().includes(query)) return;
            const row = element("div", undefined, "command-row");
            row.id = "command-" + list.childElementCount;
            row.setAttribute("role", "option");
            row.append(icon(glyph), element("span", label), element("small", group));
            row.onpointermove = () => { if (selected !== row) select(row); };
            row.onclick = () => {
                dialog.close();
                run();
            };
            list.append(row);
        }
        for (const [id, name, glyph] of actions) {
            const target = $(id);
            if (target.disabled || !target.getClientRects().length || (id === "home-link" && !$("home").hidden)) continue;
            add(name, glyph || target.querySelector("[data-icon]")?.dataset.icon || "sparkle", "操作", () => target.click());
        }
        if (!$("home").hidden) {
            for (const deck of state.decks) {
                add(deck.title, "deck", deck.slide_count + " 页", () => { location.hash = "#/deck/" + deck.id; });
            }
        }
        select(list.firstElementChild);
        if (!selected) list.append(element("p", "没有匹配结果"));
    }
    input.oninput = render;
    input.onkeydown = event => {
        if (event.isComposing || !selected) return;
        if (event.key === "Enter") selected.click();
        else if (event.key === "ArrowDown") select(selected.nextElementSibling || list.firstElementChild);
        else if (event.key === "ArrowUp") select(selected.previousElementSibling || list.lastElementChild);
        else return;
        event.preventDefault();
    };
    $("commands").onclick = () => {
        input.value = "";
        input.placeholder = $("home").hidden ? "搜索操作…" : "搜索项目或操作…";
        dialog.showModal();
        render();
    };
    $("command-close").onclick = () => dialog.close();
    window.addEventListener("hashchange", () => dialog.close());
    document.addEventListener("keydown", event => {
        if (!(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== "k" ||
            event.altKey || event.shiftKey || event.isComposing || document.querySelector("dialog[open]")) return;
        event.preventDefault();
        $("commands").click();
    });
}
setupLauncher();
const banner = document.querySelector(".home-head");
const motionToggle = $("motion-toggle");
motionToggle.onclick = () => {
    const paused = banner.classList.toggle("paused");
    motionToggle.title = paused ? "播放横幅动画" : "暂停横幅动画";
    motionToggle.setAttribute("aria-label", motionToggle.title);
};
document.addEventListener("click", event => {
    const target = event.target.closest("button");
    if (!target || reducedMotion.matches || !target.animate) return;
    target.animate([{ scale: ".95" }, { scale: "1.025", offset: .66 }, { scale: "1" }],
        { duration: 240, easing: "ease-out" });
}, true);
$("deck-sort").onchange = renderProjects;
$("grid-view").onclick = () => {
    setProjectView(false);
};
$("list-view").onclick = () => {
    setProjectView(true);
};
const templates = $("templates");
document.addEventListener("click", (event) => {
    if (!templates.contains(event.target) || event.target.closest("a")) {
        templates.open = false;
    }
});
templates.addEventListener("keydown", (event) => {
    if (event.key === "Escape") {
        templates.open = false;
        templates.querySelector("summary").focus();
    }
});
$("settings-remove").onchange = () => {
    revealKey(false);
    $("reveal-key").disabled = $("settings-remove").checked;
    $("settings-key").disabled = $("settings-remove").checked;
    $("settings-key").value = "";
};
$("settings-dialog").onclose = () => {
    $("settings-key").value = "";
    revealKey(false);
};
// 先打开含错误字段的选项卡，再让浏览器显示校验提示。
$("settings-form").noValidate = true;
$("settings-form").onsubmit = (event) => {
    event.preventDefault();
    const invalid = event.currentTarget.querySelector("input:invalid");
    if (invalid) {
        const panel = invalid.closest("[role=tabpanel]");
        selectSettingsTab($(panel.getAttribute("aria-labelledby")));
        invalid.reportValidity();
        return;
    }
    const theme = event.currentTarget.elements.theme.value;
    const serviceChanged = ["settings-key", "settings-model", "settings-size", "settings-concurrency"].some((id) => {
        return $(id).value !== $(id).defaultValue;
    });
    if (!serviceChanged && !$("settings-remove").checked) {
        applyTheme(theme, true);
        $("settings-dialog").close();
        toast("工作台设置已保存");
        return;
    }
    void act(async () => {
        const result = await api("/settings", "POST", {
            key: $("settings-key").value,
            model: $("settings-model").value,
            size: $("settings-size").value,
            generationConcurrency: Number($("settings-concurrency").value),
            removeKey: $("settings-remove").checked
        });
        updateMode(result);
        applyTheme(theme, true);
        $("settings-dialog").close();
        toast("工作台设置已保存");
    }, event.submitter);
};
$("home-new").onclick = createDeck;
$("text-form").oninput = () => {
    state.textDirty = true;
};
// 页面文字在离开输入区时自动保存
$("text-form").addEventListener("focusout", (event) => {
    if (!event.currentTarget.contains(event.relatedTarget)) {
        void saveText().catch(showError);
    }
});
$("text-form").onsubmit = (event) => {
    event.preventDefault();
    const text = readText();
    if (!text.content.trim() && !text.required_text.trim()) {
        toast("先写下这页的内容", "warning");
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
        toast("项目风格已保存");
    }, event.submitter);
};
$("library-button").onclick = () => setLibraryOpen(!state.library.open);
$("library-close").onclick = () => setLibraryOpen(false);
$("library-add").onclick = () => $("library-input").click();
$("library-input").onchange = () => {
    const file = $("library-input").files[0];
    $("library-input").value = "";
    if (!file) {
        return;
    }
    state.library.file = file;
    $("library-file").textContent = file.name;
    $("library-name").value = file.name.replace(/\.[^.]+$/, "").slice(0, 100) || "未命名素材";
    $("library-tags").value = state.library.tag;
    $("library-upload").hidden = false;
    $("library-name").select();
};
$("library-cancel").onclick = () => {
    state.library.file = null;
    $("library-upload").hidden = true;
};
$("library-upload").onsubmit = (event) => {
    event.preventDefault();
    const file = state.library.file;
    const tags = readTags($("library-tags").value);
    if (!file) {
        return;
    }
    if (tags.length > 20 || tags.some((tag) => tag.length > 40)) {
        toast("最多 20 个标签，每个标签不超过 40 个字符", "warning");
        return;
    }
    const params = new URLSearchParams({ name: $("library-name").value.trim() });
    for (const tag of tags) {
        params.append("tag", tag);
    }
    void act(async () => {
        await api("/library/upload?" + params, "POST", file);
        state.library.file = null;
        $("library-upload").hidden = true;
        toast("素材已上传");
        await loadLibrary();
    });
};
let searchTimer;
$("library-search").oninput = () => {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => {
        state.library.query = $("library-search").value.trim();
        void loadLibrary().catch(showError);
    }, 250);
};
$("add-slide").onclick = () => addSlide();
window.addEventListener("hashchange", async () => {
    if (state.textSession) {
        try {
            await saveText();
        } catch (error) {
            history.replaceState(null, "", "#/deck/" + state.deck);
            showError(error);
            return;
        }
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
    }, event.submitter);
};
$("exports-button").onclick = () => {
    $("export-workbook").hidden = !state.data?.slides.length;
    $("export-workbook").href = "/api/decks/" + state.deck + "/workbook";
    $("exports-dialog").showModal();
};
for (const format of ["pptx", "pdf"]) {
    const control = $("export-" + format);
    control.onclick = () => {
        void act(async () => {
            await api("/decks/" + state.deck + "/exports", "POST", { format });
        }, control);
    };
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
    return state.count === 1 ? "生成图片" : "生成 " + state.count + " 张";
}

function editLabel() {
    return state.count === 1 ? "修改" : "修改出 " + state.count + " 张";
}

// 页面文字和修改框共用一个张数，切换任一处另一处同步
function setCount(value) {
    state.count = value;
    storeCount("slidebranch-count", value);
    $("text-submit-label").textContent = generateLabel();
    countPicker($("text-count"), () => state.count, setCount);
    const edit = document.querySelector(".edit-form .count-picker");
    if (edit) {
        countPicker(edit, () => state.count, setCount);
        $("edit-submit-label").textContent = editLabel();
    }
}

function watchJobs(ids) {
    const group = { followed: false };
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
    $("generate-all").disabled = !data || data.slides.length === 0;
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

$("generate-all").onclick = () => {
    if (!state.data || state.data.slides.length === 0) {
        return;
    }
    void saveText().catch(showError);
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
    void act(async () => {
        await saveText();
        const result = await api("/decks/" + deck + "/generate", "POST", { count });
        state.batch = { deck, jobs: result.jobs };
        watchJobs(result.jobs);
        $("batch-dialog").close();
    }, event.submitter);
};

// ---------- 导入文稿 ----------
$("import-deck").onclick = () => {
    $("import-file").click();
};
$("import-file").onchange = async () => {
    const file = $("import-file").files[0];
    $("import-file").value = "";
    const control = $("import-deck");
    if (!file || control.disabled) {
        return;
    }
    setPending(control, true);
    try {
        if (/\.pptx$/i.test(file.name)) {
            if (file.size > 100 * 1024 * 1024) {
                throw new Error("PPTX 文件不能超过 100 MB。");
            }
            $("import-label").textContent = "正在转图…";
            const title = Array.from(file.name.slice(0, -5).trim()).slice(0, 100).join("");
            const result = await api("/decks/import-pptx?" + new URLSearchParams({ title }), "POST", file);
            if (document.body.dataset.view === "home") {
                location.hash = "#/deck/" + result.id;
            }
            toast("PPTX 已导入，每页图片已自动采用");
            return;
        }
        if (/\.ppt$/i.test(file.name)) {
            throw new Error("请先在 PowerPoint 中将 .ppt 另存为 .pptx 再导入。");
        }
        if (file.size > 8 * 1024 * 1024) {
            throw new Error("文稿不能超过 8 MB。");
        }
        if (/\.xlsx$/i.test(file.name)) {
            const result = await api("/decks/import-xlsx", "POST", file);
            location.hash = "#/deck/" + result.id;
            toast("已导入 Excel 文稿");
            return;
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
        toast(error.message, "error");
    } finally {
        $("import-label").textContent = "导入文稿";
        setPending(control, false);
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
    if (state.busy || state.pendingSaves || state.dragging || state.libraryDrag || !state.data || document.hidden) {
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


function renderPager(container, page, pages, change) {
    container.replaceChildren();
    container.hidden = pages <= 1;
    if (pages <= 1) return;
    const field = element("input");
    Object.assign(field, {type: "number", min: "1", max: String(pages), value: String(page)});
    field.setAttribute("aria-label", "目标页码");
    const jump = () => {
        if (field.value && field.reportValidity()) change(Number(field.value));
    };
    field.onkeydown = e => {
        if (e.key === "Enter") {
            e.preventDefault();
            jump();
        }
    };
    container.classList.add("review-bar");
    container.append(button("上一页", () => change(page - 1), "ghost", page <= 1),
        element("span", page + " / " + pages), button("下一页", () => change(page + 1), "ghost", page >= pages),
        field, button("跳转", jump, "ghost"));
}

function pagedItems(list, items, key, render) {
    const size = 12;
    const pages = Math.max(1, Math.ceil(items.length / size));
    if (!list.pager) {
        list.pager = element("div");
        list.after(list.pager);
    }
    const page = list.pageKey === key ? Math.min(list.currentPage, pages) : 1;
    list.pageKey = key;
    list.currentPage = page;
    renderPager(list.pager, page, pages, next => {
        list.currentPage = next;
        render();
        list.scrollTop = 0;
        list.scrollIntoView({block: "nearest"});
    });
    return items.slice((page - 1) * size, page * size);
}
