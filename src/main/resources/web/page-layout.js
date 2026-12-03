"use strict";

const layoutDialog = $("page-layout-dialog");
const layoutCanvas = $("layout-canvas");
const layoutShell = $("layout-canvas-shell");
const layoutSelection = $("layout-selection");
const layoutProperties = $("layout-properties");
const layoutSourceList = $("layout-sources");
const layoutLayerList = $("layout-layer-list");
const layoutStatus = $("layout-status");
const layoutText = $("layout-text");
const textFormatFields = { fontFamily: $("layout-font"), fontSize: $("layout-size"), color: $("layout-color") };
const geometryFields = [...layoutProperties.querySelectorAll("[data-geometry]")];
const maxLayoutLayers = 24;
let layoutContext;

async function openPageLayout(deck, slide, position, {background, candidate} = {}) {
    if (layoutDialog.open) return;
    const context = {
        deck, slide, position, layers: [], selected: -1, images: new Map(), pendingImages: new Map(),
        ready: false, busy: false, source: null, sourceRequest: 0, painting: false, drag: null,
        history: new LayoutEditHistory(), propertyEdit: null, textEdit: null, masterLayers: []
    };
    layoutContext = context;
    $("layout-heading").textContent = "第 " + position + " 页 · 页面布局";
    $("layout-close").disabled = false;
    $("layout-workspace").hidden = true;
    $("layout-actions").hidden = true;
    $("layout-snap").checked = true;
    showLayoutGuides();
    resetLayoutSources(context);
    layoutStatus.textContent = "正在加载页面布局…";
    layoutDialog.showModal();
    try {
        await flushHistoryEdits(deck);
        const result = await api(layoutEditorPath(context));
        if (!layoutIsOpen(context)) return;
        context.layers = result.layers;
        context.revision = result.edit_revision;
        context.masterLayers = result.master_layers ?? [];
        if (result.position) {
            context.position = result.position;
            $("layout-heading").textContent = "第 " + result.position + " 页 · 页面布局";
        }
        context.saved = serializedLayout(context);
        context.editing = result.access !== "viewer";
        context.ready = true;
        requestPageLayoutAssets(context);
        requestLegacyMasterAssets(context);
        $("layout-workspace").hidden = false;
        layoutStatus.textContent = context.editing ? "" : "仅查看";
        if (context.editing) {
            if (background) putLayoutBackground(context, background);
            else if (candidate) previewCandidateInLayout(context, candidate);
        }
        updateLayoutControls(context);
        scheduleLayoutPaint(context);
    } catch (error) {
        if (layoutIsOpen(context)) layoutStatus.textContent = error.message;
    }
}

function layoutEditorPath(context) {
    return "/slides/" + context.slide + "/layout";
}

function serializedLayout(context) {
    return JSON.stringify(context.layers);
}

function requestPageLayoutAssets(context) {
    for (const asset of layoutAssetIds(context.layers)) {
        requestLayoutAsset(context, asset, layoutImageUrl(context.slide, asset));
    }
}

function syncOpenPageLayout(deck, data) {
    const context = layoutContext;
    if (!context?.ready || context.busy || context.deck !== deck || !layoutIsOpen(context)) return;
    const index = data.slides.findIndex((item) => item.id === context.slide);
    const page = data.slides[index];
    if (!page || page.edit_revision <= context.revision) return;
    const next = parsePageLayout(page);
    const saved = JSON.stringify(next);
    const master = page.use_master ? JSON.parse(data.deck.master_layout_json) : [];
    if (saved === context.saved && JSON.stringify(master) === JSON.stringify(context.masterLayers)) {
        context.revision = page.edit_revision;
        return;
    }
    if (context.drag || serializedLayout(context) !== context.saved) {
        layoutStatus.textContent = "页面已有新的已保存布局。当前未保存的编辑已保留，请重新打开后核对。";
        return;
    }
    context.layers = next;
    context.saved = saved;
    context.revision = page.edit_revision;
    context.position = index + 1;
    context.masterLayers = master;
    context.selected = -1;
    context.propertyEdit = null;
    context.textEdit = null;
    context.history = new LayoutEditHistory();
    requestPageLayoutAssets(context);
    requestLegacyMasterAssets(context);
    updateLayoutControls(context);
    scheduleLayoutPaint(context);
    $("layout-heading").textContent = "第 " + context.position + " 页 · 页面布局";
    layoutStatus.textContent = "已同步最新布局。";
}

function requestLegacyMasterAssets(context) {
    for (const asset of layoutAssetIds(context.masterLayers)) {
        requestLayoutAsset(context, asset, masterImageUrl(context.deck, asset));
    }
}

function editorLayout(context) {
    return effectiveLayout(context.layers, context.masterLayers, context.position);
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
        paintPageLayout(layoutCanvas, editorLayout(context), context.images);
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
        $("layout-resize").hidden = layer.background === true;
    }
}

function layoutLayerName(layer, index) {
    if (layer.background) return (index + 1) + " · 底图（锁定）";
    if (layer.type === "image") return (index + 1) + " · 图片";
    if (layer.type === "rect") return (index + 1) + " · 矩形";
    if (layer.type === "shape") return (index + 1) + " · " + layoutShapeNames[layer.shape];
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
    $("layout-generate").disabled = !active || !editorLayout(context).length;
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
    $("layout-forward").disabled = !layer || layer.background || context.selected >= context.layers.length - 1;
    $("layout-backward").disabled = !layer || context.selected <= 0 || context.layers[context.selected - 1].background;
    $("layout-duplicate").disabled = !layer || layer.background || context.layers.length >= maxLayoutLayers;
    $("layout-remove").textContent = layer?.background ? "移除底图" : "删除元素";
    if (layer) updateLayoutFields(layer);
    updateTextFormatControls();
    updateLayoutHistoryControls(context);
    positionLayoutSelection(context);
}

function updateLayoutFields(layer) {
    for (const field of geometryFields) field.value = layer[field.dataset.geometry];
    $("layout-background-note").hidden = !layer.background;
    $("layout-geometry-fields").hidden = layer.background === true;
    $("layout-text-properties").hidden = layer.type !== "text";
    if (layer.type === "text" && layoutText.value !== layer.text) layoutText.value = layer.text;
}

function selectLayoutLayer(context, index) {
    finishLayoutPropertyEdit(context);
    const changed = context.selected !== index;
    context.selected = index;
    context.textEdit = null;
    updateLayoutControls(context);
    if (changed) {
        layoutText.setSelectionRange(0, 0);
        updateTextFormatControls();
    }
}

function addLayoutLayer(context, layer) {
    if (!canChangeLayout(context) || !hasLayoutSpace(context)) return false;
    const before = beginLayoutEdit(context);
    const offset = (context.layers.length % 6) * 35;
    context.layers.push({ ...layer, x: 100 + offset, y: 100 + offset });
    selectLayoutLayer(context, context.layers.length - 1);
    commitLayoutEdit(context, before);
    scheduleLayoutPaint(context);
    return true;
}

function hasLayoutSpace(context) {
    if (context.layers.length < maxLayoutLayers) return true;
    layoutStatus.textContent = "每页最多可放 24 个布局元素。";
    return false;
}

function putLayoutBackground(context, node) {
    const replacing = context.layers[0]?.background === true;
    if (!replacing && !hasLayoutSpace(context)) return;
    const before = beginLayoutEdit(context);
    context.layers.splice(0, replacing ? 1 : 0, layoutBackgroundLayer(node));
    requestLayoutAsset(context, node.asset_id, "/api/nodes/" + node.id);
    selectLayoutLayer(context, -1);
    commitLayoutEdit(context, before);
    layoutStatus.textContent = "已将候选图 #" + node.id + " 设为底图。";
}

function previewCandidateInLayout(context, node) {
    const source = layoutCandidateSlot(node, context.layers);
    if (source == null || source === node.asset_id) return;
    const before = beginLayoutEdit(context);
    context.layers = context.layers.map((layer) => layer.type === "image" && layer.assetId === source
        ? { ...layer, assetId: node.asset_id } : layer);
    requestLayoutAsset(context, node.asset_id, "/api/nodes/" + node.id);
    commitLayoutEdit(context, before);
    layoutStatus.textContent = "正在预览候选图 #" + node.id + "。保存布局后会替换原图。";
}

function layoutBackgroundLayer(node) {
    return { type: "image", x: 0, y: 0, width: layoutWidth, height: layoutHeight,
        assetId: node.asset_id, background: true };
}

function beginLayoutEdit(context) {
    finishLayoutPropertyEdit(context);
    return layoutEditSnapshot(context);
}

function commitLayoutEdit(context, before) {
    context.history.record(before, layoutEditSnapshot(context));
    updateLayoutHistoryControls(context);
}

function finishLayoutPropertyEdit(context) {
    if (!context?.propertyEdit) return;
    const before = context.propertyEdit;
    context.propertyEdit = null;
    commitLayoutEdit(context, before);
}

function updateLayoutHistoryControls(context) {
    const active = canChangeLayout(context) && !context.drag;
    const pending = context.propertyEdit && layoutChanged(context.propertyEdit, context);
    $("layout-undo").disabled = !active || (!context.history.past.length && !pending);
    $("layout-redo").disabled = !active || pending || !context.history.future.length;
}

function stepLayoutHistory(action) {
    const context = layoutContext;
    if (!canChangeLayout(context) || context.drag) return;
    const before = beginLayoutEdit(context);
    const next = context.history[action](before);
    if (!next) return;
    context.layers = next.layers;
    selectLayoutLayer(context, next.selected);
    layoutStatus.textContent = action === "undo" ? "已撤销。" : "已重做。";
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
        if (addLayoutLayer(context, { type: "image", assetId: item.asset, width: 560, height: 315 })) {
            requestLayoutAsset(context, item.asset, item.path);
            resetLayoutSources(context);
        }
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

function layoutPointer(event, frame = layoutCanvas.getBoundingClientRect()) {
    return { x: (event.clientX - frame.left) * layoutWidth / frame.width,
        y: (event.clientY - frame.top) * layoutHeight / frame.height };
}

function startLayoutDrag(event) {
    const context = layoutContext;
    if (!canChangeLayout(context) || context.drag || event.button !== 0) return;
    const point = layoutPointer(event);
    const resizing = event.target === $("layout-resize");
    const index = resizing ? context.selected : context.layers.findLastIndex(({ x, y, width, height, background }) =>
        !background && point.x >= x && point.x <= x + width && point.y >= y && point.y <= y + height);
    selectLayoutLayer(context, index);
    if (index < 0 || context.layers[index].background) return;
    context.drag = { point, layer: context.layers[index], pointer: event.pointerId, resizing,
        before: layoutEditSnapshot(context) };
    layoutShell.setPointerCapture(event.pointerId);
    layoutShell.dataset.dragging = "true";
    updateLayoutHistoryControls(context);
}

function moveLayoutDrag(event) {
    const context = layoutContext;
    const drag = context?.drag;
    if (!drag || drag.pointer !== event.pointerId || !canChangeLayout(context)) return;
    const frame = layoutCanvas.getBoundingClientRect();
    const point = layoutPointer(event, frame);
    const dx = point.x - drag.point.x;
    const dy = point.y - drag.point.y;
    const layer = drag.resizing ? resizedLayer(drag.layer, drag.layer.width + dx, drag.layer.height + dy)
        : positionedLayer(drag.layer, drag.layer.x + dx, drag.layer.y + dy);
    if (!$("layout-snap").checked || event.altKey) {
        showLayoutGuides();
        updateSelectedLayer(context, layer);
        return;
    }
    const neighbors = context.layers.filter((other, index) => index !== context.selected && !other.background);
    const precision = { x: layoutSnapPixels * layoutWidth / frame.width, y: layoutSnapPixels * layoutHeight / frame.height };
    const snapped = snapLayoutLayer(layer, neighbors, drag.resizing, precision);
    showLayoutGuides(snapped.x, snapped.y);
    updateSelectedLayer(context, snapped.layer);
}

function showLayoutGuides(x = null, y = null) {
    const vertical = $("layout-guide-x");
    const horizontal = $("layout-guide-y");
    vertical.hidden = x === null;
    horizontal.hidden = y === null;
    if (x !== null) vertical.style.left = x === layoutWidth ? "calc(100% - 1px)" : x / layoutWidth * 100 + "%";
    if (y !== null) horizontal.style.top = y === layoutHeight ? "calc(100% - 1px)" : y / layoutHeight * 100 + "%";
}

function finishLayoutDrag(event) {
    const context = layoutContext;
    const drag = context?.drag;
    if (drag?.pointer !== event.pointerId) return;
    context.drag = null;
    delete layoutShell.dataset.dragging;
    showLayoutGuides();
    if (event.type === "pointercancel") {
        context.layers = drag.before.layers;
        updateLayoutControls(context);
        scheduleLayoutPaint(context);
    } else {
        commitLayoutEdit(context, drag.before);
    }
}

function arrangeLayoutLayer(direction) {
    const context = layoutContext;
    if (!canChangeLayout(context)) return;
    const current = context.selected;
    const next = current + direction;
    if (current < 0 || next < 0 || next >= context.layers.length) return;
    if (context.layers[current].background || context.layers[next].background) return;
    const before = beginLayoutEdit(context);
    [context.layers[current], context.layers[next]] = [context.layers[next], context.layers[current]];
    selectLayoutLayer(context, next);
    commitLayoutEdit(context, before);
    scheduleLayoutPaint(context);
}

function duplicateLayoutLayer() {
    const context = layoutContext;
    const layer = context?.layers[context.selected];
    if (!canChangeLayout(context) || !layer || layer.background || !hasLayoutSpace(context)) return;
    const before = beginLayoutEdit(context);
    const offset = 28;
    const x = layer.x + (layer.x + layer.width + offset <= layoutWidth ? offset : -offset);
    const y = layer.y + (layer.y + layer.height + offset <= layoutHeight ? offset : -offset);
    const index = context.selected + 1;
    context.layers.splice(index, 0, positionedLayer(layer, x, y));
    selectLayoutLayer(context, index);
    commitLayoutEdit(context, before);
    scheduleLayoutPaint(context);
}

function changeLayoutGeometry(field) {
    const context = layoutContext;
    const layer = context?.layers[context.selected];
    if (!canChangeLayout(context) || !layer || layer.background) return;
    const value = field.valueAsNumber;
    if (!Number.isFinite(value)) {
        updateLayoutFields(layer);
        return;
    }
    const before = beginLayoutEdit(context);
    const changed = { ...layer, [field.dataset.geometry]: value };
    const positioned = positionedLayer(layer, changed.x, changed.y);
    updateSelectedLayer(context, resizedLayer(positioned, changed.width, changed.height));
    commitLayoutEdit(context, before);
}

function updateTextFormatControls() {
    const context = layoutContext;
    const layer = context?.layers[context.selected];
    const start = layoutText.selectionStart;
    const end = layoutText.selectionEnd;
    const active = canChangeLayout(context) && layer?.type === "text" && start < end;
    $("layout-apply-color").disabled = !active;
    for (const field of Object.values(textFormatFields)) field.disabled = !active;
    if (layer?.type !== "text") return;
    const selected = layoutCharacterStyles(layer).slice(start, end);
    const style = selected[0] ?? baseLayoutTextStyle(layer);
    for (const [property, field] of Object.entries(textFormatFields)) {
        const mixed = selected.some((entry) => entry[property] !== style[property]);
        field.value = mixed && property !== "color" ? "" : style[property];
    }
    textFormatFields.fontSize.placeholder = selected.length && !textFormatFields.fontSize.value ? "混合" : "";
}

function editLayoutText() {
    const context = layoutContext;
    const layer = context?.layers[context.selected];
    if (!canChangeLayout(context) || layer?.type !== "text") return;
    const updated = replaceLayoutText(layer, layoutText.value, context.textEdit);
    context.textEdit = null;
    if (updated === layer) return;
    context.propertyEdit ??= layoutEditSnapshot(context);
    updateSelectedLayer(context, updated, false);
    layoutLayerList.selectedOptions[0].textContent = layoutLayerName(updated, context.selected);
    updateLayoutHistoryControls(context);
    updateTextFormatControls();
}

function changeSelectedTextFormat(property, value) {
    const context = layoutContext;
    const layer = context?.layers[context.selected];
    const start = layoutText.selectionStart;
    const end = layoutText.selectionEnd;
    if (!canChangeLayout(context) || layer?.type !== "text" || start === end) return;
    const before = beginLayoutEdit(context);
    updateSelectedLayer(context, formatLayoutText(layer, start, end, property, value), false);
    commitLayoutEdit(context, before);
    updateTextFormatControls();
}

async function saveLayoutDraft(context) {
    const data = { edit_revision: context.revision, layers: context.layers };
    const result = await api(layoutEditorPath(context), "POST", data);
    context.revision = result.edit_revision;
    context.saved = serializedLayout(context);
}

async function layoutPng(context) {
    if (context.masterLayers.length) {
        const page = await api(layoutEditorPath(context));
        if (page.edit_revision !== context.revision) throw new Error("页面已更新，请重新打开后再生成。");
        context.masterLayers = page.master_layers;
        context.position = page.position;
        requestLegacyMasterAssets(context);
    }
    await Promise.all(context.pendingImages.values());
    return renderedLayoutFile(editorLayout(context), context.images, context.position);
}

async function submitPageLayout(action) {
    const context = layoutContext;
    if (!canChangeLayout(context) || context.drag) return;
    finishLayoutPropertyEdit(context);
    context.busy = true;
    resetLayoutSources(context);
    updateLayoutControls(context);
    const generate = action === "generate";
    const message = "布局已保存。";
    layoutStatus.textContent = generate ? "正在生成整页图片…" : "正在保存…";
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
                layoutStatus.textContent = message;
            }
        }
    } catch (error) {
        if (layoutIsOpen(context)) layoutStatus.textContent = saved ? message + error.message : error.message;
    } finally {
        context.busy = false;
        if (saved && state.deck === context.deck) void refresh(true).catch(() => {});
        if (layoutIsOpen(context)) updateLayoutControls(context);
    }
}

function closePageLayout() {
    const context = layoutContext;
    if (context?.busy) return;
    const unsaved = context?.ready && context.saved !== serializedLayout(context);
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
    showLayoutGuides();
};
layoutDialog.addEventListener("keydown", (event) => {
    if ((!event.ctrlKey && !event.metaKey) || event.altKey
            || event.target.closest("textarea, input:not([type=checkbox])")) return;
    const key = event.key.toLowerCase();
    if (key !== "z" && key !== "y") return;
    event.preventDefault();
    stepLayoutHistory(key === "y" || event.shiftKey ? "redo" : "undo");
});

$("layout-candidates").onclick = () => void showLayoutSources("candidates");
$("layout-materials").onclick = () => void showLayoutSources("materials");
function addEditorText() {
    const context = layoutContext;
    if (!canChangeLayout(context)) return;
    resetLayoutSources(context);
    if (addLayoutLayer(context, { type: "text", text: "输入文字",
        width: 640, height: 168, fontSize: 54, color: "#172033" })) {
        layoutText.focus();
        layoutText.select();
        updateTextFormatControls();
    }
}

$("layout-add-text").onclick = addEditorText;
$("layout-undo").onclick = () => stepLayoutHistory("undo");
$("layout-redo").onclick = () => stepLayoutHistory("redo");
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
        layoutText.focus();
    }
};
for (const field of geometryFields) field.onchange = () => changeLayoutGeometry(field);
layoutText.onbeforeinput = (event) => {
    if (layoutContext) {
        layoutContext.textEdit = { start: layoutText.selectionStart, end: layoutText.selectionEnd, type: event.inputType };
    }
};
layoutText.oninput = editLayoutText;
layoutText.onblur = () => finishLayoutPropertyEdit(layoutContext);
for (const event of ["select", "selectionchange", "focus", "keyup", "pointerup"]) {
    layoutText.addEventListener(event, updateTextFormatControls);
}
textFormatFields.fontFamily.onchange = () => changeSelectedTextFormat("fontFamily", textFormatFields.fontFamily.value);
textFormatFields.fontSize.onchange = () => {
    const value = textFormatFields.fontSize.valueAsNumber;
    if (Number.isFinite(value)) changeSelectedTextFormat("fontSize", clampLayout(value, 12, 180));
    else updateTextFormatControls();
};
const applySelectedTextColor = () => changeSelectedTextFormat("color", textFormatFields.color.value);
textFormatFields.color.onchange = applySelectedTextColor;
$("layout-apply-color").onclick = applySelectedTextColor;
$("layout-forward").onclick = () => arrangeLayoutLayer(1);
$("layout-backward").onclick = () => arrangeLayoutLayer(-1);
$("layout-duplicate").onclick = duplicateLayoutLayer;
$("layout-remove").onclick = () => {
    const context = layoutContext;
    if (!canChangeLayout(context) || context.selected < 0) return;
    const before = beginLayoutEdit(context);
    context.layers.splice(context.selected, 1);
    selectLayoutLayer(context, -1);
    commitLayoutEdit(context, before);
    scheduleLayoutPaint(context);
};
$("layout-save").onclick = () => void submitPageLayout("save");
$("layout-generate").onclick = () => void submitPageLayout("generate");
