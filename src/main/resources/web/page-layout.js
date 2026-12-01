"use strict";

const layoutDialog = $("page-layout-dialog");
const layoutCanvas = $("layout-canvas");
const layoutShell = $("layout-canvas-shell");
const layoutSelection = $("layout-selection");
const layoutProperties = $("layout-properties");
const layoutSourceList = $("layout-sources");
const layoutLayerList = $("layout-layer-list");
const layoutStatus = $("layout-status");
const geometryFields = [...layoutProperties.querySelectorAll("[data-geometry]")];
const maxLayoutLayers = 24;
let layoutContext;

async function openPageLayout(deck, slide, position) {
    if (layoutDialog.open) return;
    const context = {
        deck, slide, position, layers: [], selected: -1, images: new Map(), pendingImages: new Map(),
        ready: false, busy: false, source: null, sourceRequest: 0, painting: false, drag: null
    };
    layoutContext = context;
    $("layout-heading").textContent = "第 " + position + " 页 · 页面布局";
    $("layout-close").disabled = false;
    $("layout-workspace").hidden = true;
    $("layout-actions").hidden = true;
    resetLayoutSources(context);
    layoutStatus.textContent = "正在加载页面布局…";
    layoutDialog.showModal();
    try {
        await flushHistoryEdits(deck);
        const result = await api("/slides/" + slide + "/layout");
        if (!layoutIsOpen(context)) return;
        context.layers = result.layers;
        context.revision = result.edit_revision;
        context.saved = JSON.stringify(result.layers);
        context.editing = result.access !== "viewer";
        context.ready = true;
        for (const layer of context.layers) {
            if (layer.type === "image") requestLayoutAsset(context, layer.assetId, layoutImageUrl(slide, layer.assetId));
        }
        $("layout-workspace").hidden = false;
        layoutStatus.textContent = context.editing ? "" : "仅查看";
        updateLayoutControls(context);
        scheduleLayoutPaint(context);
    } catch (error) {
        if (layoutIsOpen(context)) layoutStatus.textContent = error.message;
    }
}

function layoutIsOpen(context) {
    return layoutContext === context && layoutDialog.open;
}

function canChangeLayout(context) {
    return context?.ready && context.editing && !context.busy;
}

function requestLayoutAsset(context, asset, url) {
    if (context.images.has(asset) || context.pendingImages.has(asset)) return;
    const request = loadLayoutImage(url).then((image) => {
        context.images.set(asset, image);
        scheduleLayoutPaint(context);
    }).catch((error) => {
        if (layoutIsOpen(context) && !context.busy) layoutStatus.textContent = error.message;
    }).finally(() => context.pendingImages.delete(asset));
    context.pendingImages.set(asset, request);
}

function scheduleLayoutPaint(context) {
    if (context.painting) return;
    context.painting = true;
    requestAnimationFrame(() => {
        context.painting = false;
        if (!layoutIsOpen(context)) return;
        paintPageLayout(layoutCanvas, context.layers, context.images);
        positionLayoutSelection(context);
    });
}

function positionLayoutSelection(context) {
    const layer = context.layers[context.selected];
    layoutSelection.hidden = !layer || !context.editing;
    if (!layoutSelection.hidden) {
        layoutSelection.style.left = layer.x / layoutWidth * 100 + "%";
        layoutSelection.style.top = layer.y / layoutHeight * 100 + "%";
        layoutSelection.style.width = layer.width / layoutWidth * 100 + "%";
        layoutSelection.style.height = layer.height / layoutHeight * 100 + "%";
    }
}

function layoutLayerName(layer, index) {
    if (layer.type === "image") return (index + 1) + " · 图片";
    const description = layer.text.replace(/\s+/gu, " ").trim().slice(0, 26);
    return (index + 1) + " · " + (description || "文字框");
}

function updateLayoutControls(context) {
    const layer = context.layers[context.selected];
    const active = canChangeLayout(context);
    $("layout-tools").hidden = !context.editing;
    $("layout-tools").disabled = !active;
    $("layout-actions").hidden = !context.editing;
    $("layout-save").disabled = !active;
    $("layout-generate").disabled = !active || !context.layers.length;
    $("layout-close").disabled = context.busy;
    layoutShell.dataset.editing = String(active);
    layoutLayerList.replaceChildren(new Option("请选择元素", ""),
        ...context.layers.map((item, index) => new Option(layoutLayerName(item, index), String(index))));
    layoutLayerList.value = layer ? String(context.selected) : "";
    layoutLayerList.disabled = context.busy || !context.editing;
    $("layout-inspector").hidden = !context.editing;
    $("layout-workspace").classList.toggle("layout-view-only", !context.editing);
    layoutProperties.hidden = !layer || !context.editing;
    layoutProperties.disabled = !active;
    $("layout-forward").disabled = context.selected >= context.layers.length - 1;
    $("layout-backward").disabled = context.selected <= 0;
    if (layer) updateLayoutFields(layer);
    positionLayoutSelection(context);
}

function updateLayoutFields(layer) {
    for (const field of geometryFields) field.value = layer[field.dataset.geometry];
    $("layout-text-properties").hidden = layer.type !== "text";
    if (layer.type === "text") {
        $("layout-text").value = layer.text;
        $("layout-size").value = layer.fontSize;
        $("layout-color").value = layer.color;
    }
}

function selectLayoutLayer(context, index) {
    context.selected = index;
    updateLayoutControls(context);
}

function addLayoutLayer(context, layer) {
    if (!canChangeLayout(context)) return;
    if (context.layers.length >= maxLayoutLayers) {
        layoutStatus.textContent = "每页最多可放 24 个布局元素。";
        return;
    }
    const offset = (context.layers.length % 6) * 35;
    context.layers.push({ ...layer, x: 100 + offset, y: 100 + offset });
    selectLayoutLayer(context, context.layers.length - 1);
    scheduleLayoutPaint(context);
}

function resetLayoutSources(context, source = null) {
    context.source = source;
    const request = ++context.sourceRequest;
    $("layout-candidates").setAttribute("aria-expanded", String(source === "candidates"));
    $("layout-materials").setAttribute("aria-expanded", String(source === "materials"));
    layoutSourceList.hidden = !source;
    layoutSourceList.replaceChildren();
    return request;
}

async function showLayoutSources(source) {
    const context = layoutContext;
    if (!canChangeLayout(context)) return;
    if (context.source === source) {
        resetLayoutSources(context);
        return;
    }
    const request = resetLayoutSources(context, source);
    layoutSourceList.append(element("p", "正在加载图片…", "muted"));
    try {
        const list = await layoutSourceOptions(context, source);
        if (!layoutIsOpen(context) || request !== context.sourceRequest) return;
        const emptyText = source === "candidates" ? "本页还没有候选图。" : "素材库还没有图片。";
        layoutSourceList.replaceChildren(...(list.length ? list.map((item) => layoutSourceButton(context, item))
            : [element("p", emptyText, "muted")]));
    } catch (error) {
        if (layoutIsOpen(context) && request === context.sourceRequest) {
            layoutSourceList.replaceChildren(element("p", error.message, "muted"));
        }
    }
}

async function layoutSourceOptions(context, source) {
    if (source === "candidates") {
        const data = await api("/decks/" + context.deck);
        return data.nodes.filter((node) => node.slide_id === context.slide).reverse().map((node) => ({
            asset: node.asset_id, title: "候选图 #" + node.id, path: "/api/nodes/" + node.id,
            thumb: "/api/nodes/" + node.id + "/thumbnail"
        }));
    }
    const { items } = await api("/library");
    return items.map((item) => ({ asset: item.asset_id, title: item.name, path: "/api/library/" + item.id + "/image" }));
}

function layoutSourceButton(context, item) {
    const control = button(undefined, () => {
        if (!canChangeLayout(context)) return;
        requestLayoutAsset(context, item.asset, item.path);
        addLayoutLayer(context, { type: "image", assetId: item.asset, width: 560, height: 315 });
        resetLayoutSources(context);
    }, "ghost layout-source");
    const image = element("img");
    image.src = item.thumb ?? item.path;
    image.alt = "";
    image.loading = "lazy";
    control.append(image, element("span", item.title));
    return control;
}

function clampLayout(value, min, max) {
    return Math.max(min, Math.min(max, Math.round(value)));
}

function positionedLayer(layer, x, y) {
    return { ...layer, x: clampLayout(x, 0, layoutWidth - layer.width), y: clampLayout(y, 0, layoutHeight - layer.height) };
}

function resizedLayer(layer, width, height) {
    return { ...layer, width: clampLayout(width, layoutMinSize, layoutWidth - layer.x),
        height: clampLayout(height, layoutMinSize, layoutHeight - layer.y) };
}

function updateSelectedLayer(context, layer, syncFields = true) {
    context.layers[context.selected] = layer;
    if (syncFields) updateLayoutFields(layer);
    scheduleLayoutPaint(context);
}

function layoutPointer(event) {
    const frame = layoutCanvas.getBoundingClientRect();
    return { x: (event.clientX - frame.left) * layoutWidth / frame.width,
        y: (event.clientY - frame.top) * layoutHeight / frame.height };
}

function startLayoutDrag(event) {
    const context = layoutContext;
    if (!canChangeLayout(context) || event.button !== 0) return;
    const point = layoutPointer(event);
    const resizing = event.target === $("layout-resize");
    const index = resizing ? context.selected : context.layers.findLastIndex(({ x, y, width, height }) =>
        point.x >= x && point.x <= x + width && point.y >= y && point.y <= y + height);
    selectLayoutLayer(context, index);
    if (index < 0) return;
    context.drag = { point, layer: context.layers[index], pointer: event.pointerId, resizing };
    layoutShell.setPointerCapture(event.pointerId);
    layoutShell.dataset.dragging = "true";
}

function moveLayoutDrag(event) {
    const context = layoutContext;
    const drag = context?.drag;
    if (!drag || drag.pointer !== event.pointerId || !canChangeLayout(context)) return;
    const point = layoutPointer(event);
    const dx = point.x - drag.point.x;
    const dy = point.y - drag.point.y;
    const layer = drag.resizing ? resizedLayer(drag.layer, drag.layer.width + dx, drag.layer.height + dy)
        : positionedLayer(drag.layer, drag.layer.x + dx, drag.layer.y + dy);
    updateSelectedLayer(context, layer);
}

function finishLayoutDrag(event) {
    if (layoutContext?.drag?.pointer !== event.pointerId) return;
    layoutContext.drag = null;
    delete layoutShell.dataset.dragging;
}

function arrangeLayoutLayer(direction) {
    const context = layoutContext;
    if (!canChangeLayout(context)) return;
    const current = context.selected;
    const next = current + direction;
    if (current < 0 || next < 0 || next >= context.layers.length) return;
    [context.layers[current], context.layers[next]] = [context.layers[next], context.layers[current]];
    selectLayoutLayer(context, next);
    scheduleLayoutPaint(context);
}

function changeLayoutGeometry(field) {
    const context = layoutContext;
    const layer = context?.layers[context.selected];
    if (!canChangeLayout(context) || !layer) return;
    const value = field.valueAsNumber;
    if (!Number.isFinite(value)) {
        updateLayoutFields(layer);
        return;
    }
    const changed = { ...layer, [field.dataset.geometry]: value };
    const positioned = positionedLayer(layer, changed.x, changed.y);
    updateSelectedLayer(context, resizedLayer(positioned, changed.width, changed.height));
}

function changeLayoutText(property, value) {
    const context = layoutContext;
    const layer = context?.layers[context.selected];
    if (!canChangeLayout(context) || layer?.type !== "text") return;
    const updated = { ...layer, [property]: value };
    updateSelectedLayer(context, updated, false);
    layoutLayerList.selectedOptions[0].textContent = layoutLayerName(updated, context.selected);
}

async function saveLayoutDraft(context) {
    const result = await api("/slides/" + context.slide + "/layout", "POST",
        { edit_revision: context.revision, layers: context.layers });
    context.revision = result.edit_revision;
    context.saved = JSON.stringify(context.layers);
}

async function layoutPng(context) {
    await Promise.all(context.pendingImages.values());
    if (context.layers.some((layer) => layer.type === "image" && !context.images.has(layer.assetId))) {
        throw new Error("请重新打开布局，确认所有图片已加载后再生成。");
    }
    const canvas = document.createElement("canvas");
    canvas.width = layoutWidth;
    canvas.height = layoutHeight;
    paintPageLayout(canvas, context.layers, context.images);
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/png"));
    if (!blob) throw new Error("无法生成整页图片。");
    return new File([blob], "page-" + context.position + ".png", { type: "image/png" });
}

async function submitPageLayout(generate) {
    const context = layoutContext;
    if (!canChangeLayout(context)) return;
    context.busy = true;
    resetLayoutSources(context);
    updateLayoutControls(context);
    layoutStatus.textContent = generate ? "正在生成整页图片…" : "正在保存布局…";
    let saved = false;
    try {
        await saveLayoutDraft(context);
        saved = true;
        if (generate) {
            const file = await layoutPng(context);
            const result = await api("/slides/" + context.slide + "/upload", "POST", file);
            if (state.deck === context.deck && state.slide === context.slide) state.node = result.id;
        }
        if (layoutIsOpen(context)) {
            if (generate) {
                layoutDialog.close();
                toast("已生成整页候选图，可以采用后导出。");
            } else {
                layoutStatus.textContent = "布局已保存。";
            }
        }
    } catch (error) {
        if (layoutIsOpen(context)) layoutStatus.textContent = saved ? "布局已保存。" + error.message : error.message;
    } finally {
        context.busy = false;
        if (saved && state.deck === context.deck) void refresh(true).catch(() => {});
        if (layoutIsOpen(context)) updateLayoutControls(context);
    }
}

function closePageLayout() {
    const context = layoutContext;
    if (context?.busy) return;
    const unsaved = context?.ready && context.saved !== JSON.stringify(context.layers);
    if (!unsaved || window.confirm("布局还有未保存的修改。关闭并放弃这些修改？")) layoutDialog.close();
}

$("layout-close").onclick = closePageLayout;
layoutDialog.oncancel = (event) => {
    event.preventDefault();
    closePageLayout();
};
layoutDialog.onclose = () => {
    if (layoutDialog.open) return;
    layoutContext = null;
    delete layoutShell.dataset.dragging;
};

$("layout-candidates").onclick = () => void showLayoutSources("candidates");
$("layout-materials").onclick = () => void showLayoutSources("materials");
$("layout-add-text").onclick = () => {
    const context = layoutContext;
    if (!canChangeLayout(context)) return;
    resetLayoutSources(context);
    const count = context.layers.length;
    addLayoutLayer(context, { type: "text", text: "输入文字", width: 640, height: 168,
        fontSize: 54, color: "#172033" });
    if (context.layers.length > count) {
        $("layout-text").focus();
        $("layout-text").select();
    }
};
layoutLayerList.onchange = () => {
    if (canChangeLayout(layoutContext)) {
        selectLayoutLayer(layoutContext, layoutLayerList.value === "" ? -1 : Number(layoutLayerList.value));
    }
};
layoutShell.onpointerdown = startLayoutDrag;
layoutShell.onpointermove = moveLayoutDrag;
layoutShell.onpointerup = finishLayoutDrag;
layoutShell.onpointercancel = finishLayoutDrag;
layoutShell.onlostpointercapture = finishLayoutDrag;
layoutShell.ondblclick = () => {
    if (canChangeLayout(layoutContext) && layoutContext.layers[layoutContext.selected]?.type === "text") {
        $("layout-text").focus();
    }
};
for (const field of geometryFields) field.onchange = () => changeLayoutGeometry(field);
$("layout-text").oninput = (event) => changeLayoutText("text", event.target.value);
$("layout-color").oninput = (event) => changeLayoutText("color", event.target.value);
$("layout-size").onchange = (event) => {
    const value = clampLayout(event.target.valueAsNumber || 54, 12, 180);
    event.target.value = value;
    changeLayoutText("fontSize", value);
};
$("layout-forward").onclick = () => arrangeLayoutLayer(1);
$("layout-backward").onclick = () => arrangeLayoutLayer(-1);
$("layout-remove").onclick = () => {
    const context = layoutContext;
    if (!canChangeLayout(context) || context.selected < 0) return;
    context.layers.splice(context.selected, 1);
    selectLayoutLayer(context, -1);
    scheduleLayoutPaint(context);
};
$("layout-save").onclick = () => void submitPageLayout(false);
$("layout-generate").onclick = () => void submitPageLayout(true);
