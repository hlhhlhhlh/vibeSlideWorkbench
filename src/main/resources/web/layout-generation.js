"use strict";

let editableGeneration = null;
const layoutOptionsDialog = $("layout-options-dialog");
let layoutOptionsContext;

async function openLayoutOptions(deck, slide, position) {
    if (layoutOptionsDialog.open) return;
    const context = { deck, slide };
    layoutOptionsContext = context;
    $("layout-options-heading").textContent = "第 " + position + " 页 · 布局方案";
    layoutOptionsDialog.showModal();
    await loadLayoutOptions(context);
}

async function loadLayoutOptions(context) {
    const status = $("layout-options-status");
    const list = $("layout-options-list");
    list.replaceChildren();
    status.hidden = false;
    status.textContent = "正在加载布局方案…";
    try {
        const result = await api("/slides/" + context.slide + "/layout-options");
        if (!layoutOptionsDialog.open || layoutOptionsContext !== context) return;
        context.revision = result.edit_revision;
        $("layout-options-heading").textContent = "第 " + result.position + " 页 · 布局方案";
        const page = { source_slide_id: context.slide, position: result.position };
        list.replaceChildren(...result.options.map((option) => layoutOptionCard(context, page, result, option)));
        status.hidden = result.options.length > 0;
        status.textContent = result.options.length ? "" : "本页还没有生成布局方案。";
    } catch (error) {
        if (layoutOptionsDialog.open && layoutOptionsContext === context) status.textContent = error.message;
    }
}

function layoutOptionCard(context, page, result, option) {
    const card = element("article", undefined, "layout-option");
    const preview = pageLayoutPreview(page, option.layers, context.deck, null, result.master_layers);
    preview.setAttribute("aria-label", "方案 " + option.sequence + " 预览");
    card.append(preview);
    const details = element("div", undefined, "layout-option-details");
    const suffix = option.source === "previous" ? " · 原布局" : option.source === "revised" ? " · 整页修改" : "";
    const label = "方案 " + option.sequence + suffix;
    const info = element("div");
    const date = new Date(option.created_at).toLocaleString("zh-CN", {
        month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit"
    });
    info.append(element("strong", label), element("small", date, "muted"));
    details.append(info);
    if (option.current) {
        details.append(element("span", "当前布局", "muted"));
    } else if (result.access !== "viewer") {
        details.append(button("应用到本页", () => void applyLayoutOption(context, option.id), "ghost"));
    }
    card.append(details);
    return card;
}

async function applyLayoutOption(context, id) {
    if (state.busy || layoutOptionsContext !== context || state.deck !== context.deck) return;
    await act(async () => {
        await api("/slides/" + context.slide + "/layout-options", "POST", { id, edit_revision: context.revision });
        if (state.slide === context.slide) state.node = null;
        toast("已应用布局方案。");
        layoutOptionsDialog.close();
    });
    if (layoutOptionsDialog.open && layoutOptionsContext === context) await loadLayoutOptions(context);
}

function renderLayoutGeneration(data, editing) {
    const current = editableGeneration?.deck === state.deck ? editableGeneration : null;
    const working = current?.working ?? false;
    $("generate-all").disabled = !editing || !data?.slides.length || working;
    $("text-submit").disabled = !editing || working;
    $("text-submit-label").textContent = working ? "正在生成布局…" : "生成可编辑页面";
    const revision = $("page-revision-submit");
    if (revision) {
        revision.disabled = !editing || working;
        revision.textContent = working ? "正在处理…" : "修改整页";
    }
    const status = $("layout-generation-status");
    status.hidden = !data || !current?.text;
    status.textContent = current?.text ?? "";
}

function reportEditableGeneration(task, text) {
    task.text = text;
    if (state.deck === task.deck) renderLayoutGeneration(state.data, canEditProject());
}

async function submitEditableLayout(task, slide, revision, instruction = null) {
    const started = performance.now();
    const label = task.text;
    const timer = setInterval(() => {
        const elapsed = Math.floor((performance.now() - started) / 1000);
        reportEditableGeneration(task, label + "已等待 " + elapsed + " 秒。");
    }, 10000);
    try {
        const action = instruction === null ? "generate-layout" : "revise-layout";
        const body = { edit_revision: revision };
        if (instruction !== null) body.instruction = instruction;
        return await api("/slides/" + slide + "/" + action, "POST", body);
    } finally {
        clearInterval(timer);
    }
}

async function runEditableGeneration(deck, generate, initialStatus = "正在准备生成可编辑页面…") {
    if (state.busy || !canEditProject() || !state.data) return false;
    const task = { deck, working: true, text: "" };
    editableGeneration = task;
    state.busy = true;
    reportEditableGeneration(task, initialStatus);
    try {
        await saveText();
        return await generate(task);
    } catch (error) {
        reportEditableGeneration(task, error.message);
        toast(error.message);
        return false;
    } finally {
        task.working = false;
        state.busy = false;
        if (state.deck === deck) {
            renderLayoutGeneration(state.data, canEditProject());
            await refresh(true).catch(() => {});
        }
    }
}

function renderPageRevision(editor, slide, position) {
    const key = "page:" + slide.id;
    const form = element("form", undefined, "edit-form page-revision-form");
    const head = element("div", undefined, "edit-head");
    const label = element("label", undefined);
    label.htmlFor = "page-revision-instruction";
    label.append(icon("edit"), element("span", "修改这一页"));
    head.append(label);
    const input = element("textarea");
    input.id = "page-revision-instruction";
    input.dataset.nodeId = key;
    input.maxLength = 4000;
    input.placeholder = "例如：标题加大，人物照片移到左下角，右上角加一句说明。";
    input.value = state.drafts.get(key) ?? "";
    input.oninput = () => state.drafts.set(key, input.value);
    input.onkeydown = (event) => {
        if (event.key === "Enter" && (event.ctrlKey || event.metaKey)) {
            event.preventDefault();
            form.requestSubmit();
        }
    };
    const controls = element("div", undefined, "editor-actions");
    const hint = element("span", "以已保存的页面为起点。", "hint");
    const submit = element("button", "修改整页", "primary");
    submit.id = "page-revision-submit";
    submit.type = "submit";
    controls.append(hint, submit);
    form.append(head, input, controls);
    form.onsubmit = (event) => {
        event.preventDefault();
        const instruction = input.value.trim();
        if (!instruction) {
            toast("写下要修改的内容。");
            input.focus();
            return;
        }
        void reviseCurrentPage(state.deck, slide.id, position, key, instruction);
    };
    editor.append(form);
}

async function reviseCurrentPage(deck, slide, position, key, instruction) {
    const result = await runEditableGeneration(deck, async (task) => {
        const current = await api("/slides/" + slide + "/layout");
        reportEditableGeneration(task, "正在修改第 " + position + " 页…");
        const revised = await submitEditableLayout(task, slide, current.edit_revision, instruction);
        state.drafts.delete(key);
        if (revised.applied && state.deck === deck && state.slide === slide) state.node = null;
        reportEditableGeneration(task, revised.applied ? "整页修改已应用，原布局可在布局方案中查看。"
            : "整页修改已保存为布局方案。");
        return revised;
    }, "正在准备修改整页…");
    if (result && !result.applied && state.deck === deck && state.slide === slide) {
        await openLayoutOptions(deck, slide, position);
    }
}

async function generateCurrentLayout(event) {
    event.preventDefault();
    const text = readText();
    if (!text.content.trim() && !text.required_text.trim()) {
        toast("先写下这页的内容");
        $("text-content").focus();
        return;
    }
    const { deck, slide } = state;
    if (slide === null) return;
    let position;
    let applied = false;
    const generated = await runEditableGeneration(deck, async (task) => {
        const page = await api("/slides/" + slide + "/layout");
        position = page.position;
        reportEditableGeneration(task, "正在生成第 " + position + " 页的可编辑组件…");
        const result = await submitEditableLayout(task, slide, page.edit_revision);
        applied = result.applied;
        if (applied && state.deck === deck && state.slide === slide) state.node = null;
        reportEditableGeneration(task, "第 " + position + " 页已生成新的布局方案。");
        return true;
    });
    if (generated && state.deck === deck && state.slide === slide) {
        if (!applied) {
            await openLayoutOptions(deck, slide, position);
            return;
        }
        const page = state.data?.slides.find((item) => item.id === slide);
        if (!parsePageLayout(page).some((layer) => layer.type === "image")) {
            await openPageLayout(deck, slide, position);
        }
    }
}

async function generateProjectLayouts() {
    const deck = state.deck;
    await runEditableGeneration(deck, async (task) => {
        const { slides } = await api("/decks/" + deck);
        const pages = slides.map((page, index) => ({ page, position: index + 1 }))
            .filter(({ page }) => page.content.trim() || page.required_text.trim());
        if (!pages.length) throw new Error("先为要生成的页面填写内容。");
        let completed = 0;
        for (const { page, position } of pages) {
            if (state.deck !== deck) {
                reportEditableGeneration(task, "已切换项目，完成 " + completed + " / " + pages.length + " 页。");
                return false;
            }
            reportEditableGeneration(task, "正在生成第 " + position + " 页（" + completed + " / " + pages.length + "）…");
            try {
                const result = await submitEditableLayout(task, page.id, page.edit_revision);
                if (result.applied && state.deck === deck && state.slide === page.id) state.node = null;
            } catch (error) {
                throw new Error("已完成 " + completed + " / " + pages.length + " 页。第 " + position + " 页：" + error.message);
            }
            completed++;
        }
        reportEditableGeneration(task, "已为 " + completed + " 页生成布局方案。");
        return true;
    });
}

$("text-form").onsubmit = (event) => void generateCurrentLayout(event);
$("generate-all").onclick = () => void generateProjectLayouts();
