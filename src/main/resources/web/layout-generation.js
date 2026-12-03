"use strict";

let editableGeneration = null;

function renderLayoutGeneration(data, editing) {
    const current = editableGeneration?.deck === state.deck ? editableGeneration : null;
    const working = current?.working ?? false;
    $("generate-all").disabled = !editing || !data?.slides.length || working;
    $("text-submit").disabled = !editing || working;
    $("text-submit-label").textContent = working ? "正在生成布局…" : "生成可编辑页面";
    const status = $("layout-generation-status");
    status.hidden = !data || !current?.text;
    status.textContent = current?.text ?? "";
}

function reportEditableGeneration(task, text) {
    task.text = text;
    if (state.deck === task.deck) renderLayoutGeneration(state.data, canEditProject());
}

function submitEditableLayout(slide, revision, replace) {
    return api("/slides/" + slide + "/generate-layout", "POST", { edit_revision: revision, replace });
}

async function runEditableGeneration(deck, generate) {
    if (state.busy || !canEditProject() || !state.data) return false;
    const task = { deck, working: true, text: "" };
    editableGeneration = task;
    state.busy = true;
    reportEditableGeneration(task, "正在准备生成可编辑页面…");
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
    const generated = await runEditableGeneration(deck, async (task) => {
        const page = await api("/slides/" + slide + "/layout");
        position = page.position;
        const replace = page.layers.length > 0;
        if (replace && !window.confirm("第 " + position + " 页已有可编辑布局。用新生成的组件替换该页布局？")) {
            reportEditableGeneration(task, "");
            return false;
        }
        reportEditableGeneration(task, "正在生成第 " + position + " 页的可编辑组件…");
        await submitEditableLayout(slide, page.edit_revision, replace);
        if (state.deck === deck && state.slide === slide) state.node = null;
        reportEditableGeneration(task, "第 " + position + " 页已生成可编辑组件。");
        return true;
    });
    if (generated && state.deck === deck && state.slide === slide) await openPageLayout(deck, slide, position);
}

async function generateProjectLayouts() {
    const deck = state.deck;
    await runEditableGeneration(deck, async (task) => {
        const { slides } = await api("/decks/" + deck);
        const pages = slides.map((page, index) => ({ page, position: index + 1 }))
            .filter(({ page }) => page.content.trim() || page.required_text.trim());
        if (!pages.length) throw new Error("先为要生成的页面填写内容。");
        const replacing = pages.filter(({ page }) => parsePageLayout(page).length);
        if (replacing.length && !window.confirm("将为 " + pages.length + " 页生成组件，并替换其中 "
                + replacing.length + " 页的已有布局。继续吗？")) {
            reportEditableGeneration(task, "");
            return false;
        }
        let completed = 0;
        for (const { page, position } of pages) {
            if (state.deck !== deck) {
                reportEditableGeneration(task, "已切换项目，完成 " + completed + " / " + pages.length + " 页。");
                return false;
            }
            reportEditableGeneration(task, "正在生成第 " + position + " 页（" + completed + " / " + pages.length + "）…");
            try {
                await submitEditableLayout(page.id, page.edit_revision, parsePageLayout(page).length > 0);
            } catch (error) {
                throw new Error("已完成 " + completed + " / " + pages.length + " 页。第 " + position + " 页：" + error.message);
            }
            if (state.deck === deck && state.slide === page.id) state.node = null;
            completed++;
        }
        reportEditableGeneration(task, "已生成 " + completed + " 页可编辑布局。");
        return true;
    });
}

$("text-form").onsubmit = (event) => void generateCurrentLayout(event);
$("generate-all").onclick = () => void generateProjectLayouts();
