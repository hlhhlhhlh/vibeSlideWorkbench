"use strict";

const materialDialog = $("material-dialog");
const materialCategory = $("material-category");
const libraryCategoryFilter = $("library-category-filter");
let libraryRequest = 0;
let materialContext;

function libraryPath(library) {
    const params = new URLSearchParams();
    if (library.query) params.set("q", library.query);
    if (library.tag) params.set("tag", library.tag);
    if (library.category) params.set("category", library.category);
    const text = params.toString();
    return "/library" + (text ? "?" + text : "");
}

async function loadLibrary() {
    const request = ++libraryRequest;
    const library = state.library;
    const path = libraryPath(library);
    const source = api("/library");
    const matches = path === "/library" ? source : api(path);
    const [all, filtered] = await Promise.all([source, matches]);
    if (request !== libraryRequest) return;
    library.all = all.items;
    library.categories = all.categories;
    library.items = filtered.items;
    renderLibrary();
}

function setLibraryOpen(open, refreshItems = true) {
    state.library.open = open;
    $("library").hidden = !open;
    $("workspace").classList.toggle("library-open", open);
    $("library-button").setAttribute("aria-pressed", String(open));
    if (open && refreshItems) reloadLibrary();
}

function reloadLibrary() {
    void loadLibrary().catch((error) => toast(error.message));
}

function materialOption(value, label) {
    const option = element("option", label);
    option.value = String(value);
    return option;
}

function renderLibrary() {
    const { all, items, categories, category } = state.library;
    $("library-count").textContent = all.length ? String(all.length) : "";
    libraryCategoryFilter.replaceChildren(materialOption("", "全部分类"),
        materialOption("uncategorized", "未分类"), ...categories.map((entry) => materialOption(entry.id, entry.name)));
    libraryCategoryFilter.value = category;
    renderLibraryTags(all);
    const list = $("library-list");
    list.replaceChildren(...items.map(libraryCard));
    if (!items.length) {
        list.append(element("p", all.length ? "没有符合条件的素材。" : "还没有素材。可以上传图片或收藏页面图片。", "muted gallery-empty"));
    }
}

function renderLibraryTags(items) {
    const tags = [...new Set(items.flatMap((item) => item.tags))].sort((a, b) => a.localeCompare(b, "zh-CN"));
    if (state.library.tag && !tags.includes(state.library.tag)) tags.unshift(state.library.tag);
    const filter = $("library-filter");
    filter.replaceChildren();
    filter.hidden = !tags.length;
    for (const tag of ["", ...tags]) {
        const chip = button(tag || "全部标签", () => {
            state.library.tag = tag;
            reloadLibrary();
        }, "chip");
        chip.setAttribute("aria-pressed", String(state.library.tag === tag));
        filter.append(chip);
    }
}

function libraryCard(item) {
    const card = element("div", undefined, "library-card");
    card.draggable = canEditProject();
    card.title = item.name;
    const image = element("img", undefined, "thumb");
    image.src = "/api/library/" + item.id + "/image";
    image.alt = "";
    image.loading = "lazy";
    image.draggable = false;
    card.append(image, libraryCardDetails(item));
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
    return card;
}

function libraryCardDetails(item) {
    const info = element("div", undefined, "library-info");
    info.append(element("strong", item.name), element("small", item.category_name ?? "未分类", "library-category-badge"));
    if (item.tags.length) {
        const tagRow = element("span", undefined, "library-tags");
        tagRow.append(...item.tags.map((tag) => element("span", tag, "tag")));
        info.append(tagRow);
    }
    const foot = element("div", undefined, "library-foot");
    const use = button("加入当前页", () => addMaterial(state.slide, item), "ghost small",
        state.slide === null || !canEditProject(), "plus");
    const edit = button("整理", () => editMaterial(item), "ghost small", false, "edit");
    foot.append(element("small", "使用 " + item.usage_count + " 次", "muted"), edit, use);
    info.append(foot);
    return info;
}

function addMaterial(slideId, item) {
    if (slideId === null || !state.data || !canEditProject()) return;
    const index = state.data.slides.findIndex((slide) => slide.id === slideId);
    void act(async () => {
        await saveText();
        await api("/slides/" + slideId + "/library", "POST", { item: item.id });
        toast("已把「" + item.name + "」加入第 " + (index + 1) + " 页的候选图");
        await loadLibrary().catch(() => {});
    });
}

function materialFromPage(slide, index) {
    const origin = "第 " + index + " 页的采用图";
    void openMaterial({
        title: "页面存为素材", origin, name: slide.title || origin,
        path: "/slides/" + slide.id + "/save-material", node: slide.selected_node_id
    });
}

function materialFromNode(node, slide) {
    const index = state.data.slides.findIndex((item) => item.id === slide.id) + 1;
    const origin = "第 " + index + " 页的图片 #" + node.id;
    void openMaterial({ title: "图片存为素材", origin, name: origin, path: "/nodes/" + node.id + "/save-material" });
}

function editMaterial(item) {
    void openMaterial({
        title: "整理素材", origin: item.name, name: item.name, tags: item.tags, category: item.category_id,
        path: "/library/" + item.id, method: "PATCH"
    });
}

async function openMaterial(options) {
    const context = { ...options, ready: false, saving: false };
    materialContext = context;
    $("material-heading").textContent = options.title;
    $("material-origin").textContent = options.origin;
    $("library-name").value = options.name.slice(0, 100);
    $("library-tags").value = (options.tags ?? (state.library.tag ? [state.library.tag] : [])).join("，");
    $("material-category-name").value = "";
    materialCategory.replaceChildren(materialOption("", "正在加载分类…"));
    materialCategory.disabled = true;
    $("material-status").textContent = "";
    $("material-submit").disabled = true;
    updateMaterialCategoryField();
    materialDialog.showModal();
    $("library-name").select();
    try {
        const { categories } = await api("/library/categories");
        if (materialContext !== context || !materialDialog.open) return;
        materialCategory.replaceChildren(materialOption("", "未分类"),
            ...categories.map((entry) => materialOption(entry.id, entry.name)), materialOption("new", "新建分类…"));
        const active = options.method === "PATCH" ? options.category : state.library.category;
        materialCategory.value = categories.some((entry) => String(entry.id) === String(active)) ? String(active) : "";
        materialCategory.disabled = false;
        context.ready = true;
        $("material-submit").disabled = false;
    } catch (error) {
        if (materialContext === context && materialDialog.open) $("material-status").textContent = error.message;
    }
}

function updateMaterialCategoryField() {
    const creating = materialCategory.value === "new";
    $("material-category-new").hidden = !creating;
    $("material-category-name").required = creating;
    $("material-category-name").disabled = !creating;
}

function materialFields() {
    const tags = [...new Set($("library-tags").value.split(/[,，、;；\n]/).map((tag) => tag.trim()).filter(Boolean))];
    if (tags.length > 20 || tags.some((tag) => tag.length > 40)) {
        throw new Error("最多 20 个标签，每个标签不超过 40 个字符。");
    }
    const name = $("library-name").value.trim();
    const category = materialCategory.value;
    if (!name) throw new Error("请填写素材名称。");
    if (category === "new") {
        const categoryName = $("material-category-name").value.trim();
        if (!categoryName) throw new Error("请填写新分类名称。");
        return { name, tags, category_name: categoryName };
    }
    return { name, tags, category_id: category ? Number(category) : null };
}

async function saveMaterial(context, data) {
    if (!context.file) {
        return api(context.path, context.method ?? "POST", { ...data, node: context.node });
    }
    const parameters = new URLSearchParams({ name: data.name });
    for (const tag of data.tags) parameters.append("tag", tag);
    if (data.category_name) parameters.set("category_name", data.category_name);
    if (data.category_id) parameters.set("category_id", data.category_id);
    return api("/library/upload?" + parameters, "POST", context.file);
}

async function revealSavedMaterial(context, result) {
    const item = context.method === "PATCH" ? result : await api("/library/" + result.id);
    state.library.category = item.category_id === null ? "uncategorized" : String(item.category_id);
    state.library.query = "";
    state.library.tag = "";
    $("library-search").value = "";
    if (state.data) setLibraryOpen(true, false);
    await loadLibrary();
}

$("material-form").onsubmit = async (event) => {
    event.preventDefault();
    const context = materialContext;
    if (!context?.ready || context.saving) return;
    context.saving = true;
    $("material-submit").disabled = true;
    $("material-status").textContent = "";
    let result;
    try {
        result = await saveMaterial(context, materialFields());
        if (materialContext === context && materialDialog.open) materialDialog.close();
        await revealSavedMaterial(context, result);
        toast("素材已保存");
    } catch (error) {
        if (result) toast("素材已保存，列表刷新失败。");
        else if (materialContext === context && materialDialog.open) $("material-status").textContent = error.message;
        else toast(error.message);
    } finally {
        context.saving = false;
        if (materialContext === context) $("material-submit").disabled = false;
    }
};

materialCategory.onchange = updateMaterialCategoryField;
$("library-button").onclick = () => setLibraryOpen(!state.library.open);
$("library-close").onclick = () => setLibraryOpen(false);
$("library-add").onclick = () => $("library-input").click();
$("library-input").onchange = () => {
    const file = $("library-input").files[0];
    $("library-input").value = "";
    if (file) void openMaterial({
        title: "上传素材", origin: file.name, name: file.name.replace(/\.[^.]+$/, "") || "未命名素材", file
    });
};
libraryCategoryFilter.onchange = () => {
    state.library.category = libraryCategoryFilter.value;
    reloadLibrary();
};
let librarySearchTimer;
$("library-search").oninput = () => {
    clearTimeout(librarySearchTimer);
    librarySearchTimer = setTimeout(() => {
        state.library.query = $("library-search").value.trim();
        reloadLibrary();
    }, 250);
};
