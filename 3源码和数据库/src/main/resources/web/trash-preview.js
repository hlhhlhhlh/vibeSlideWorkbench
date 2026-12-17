"use strict";

const trashImageDialog = $("trash-image-dialog");
const trashImagePreview = $("trash-image-preview");
const trashContentsDialog = $("trash-contents-dialog");
const trashContentsBody = $("trash-contents-body");
let trashContentsRequest = 0;

function trashThumbnail(path, title, onPreview) {
    const preview = button(undefined, onPreview, "trash-thumbnail");
    preview.setAttribute("aria-label", "预览" + title);
    const image = element("img");
    image.alt = "";
    image.loading = "lazy";
    image.decoding = "async";
    const fallback = element("span", "预览不可用", "muted");
    fallback.hidden = true;
    image.onerror = () => {
        image.hidden = true;
        fallback.hidden = false;
    };
    image.src = "/api" + path + "/thumbnail";
    preview.append(image, fallback);
    return preview;
}

function openTrashImage(path, title, candidate = null) {
    $("trash-image-title").textContent = title;
    const status = element("p", "正在加载图片…", "muted");
    status.setAttribute("role", "status");
    const image = element("img");
    image.alt = title;
    image.hidden = true;
    image.onload = () => {
        status.hidden = true;
        image.hidden = false;
    };
    image.onerror = () => { status.textContent = "这张图片暂时无法预览。"; };
    trashImagePreview.replaceChildren(status, image);
    const actions = $("trash-image-actions");
    actions.replaceChildren();
    actions.hidden = !candidate;
    if (candidate) {
        actions.append(...trashCandidateActions({
            ...candidate,
            onChange: async () => {
                if (image.isConnected && trashImageDialog.open) trashImageDialog.close();
                await candidate.onChange?.();
            }
        }));
    }
    trashImageDialog.showModal();
    image.src = "/api" + path + "/image";
}

function trashRestoreButton(item, text, dialog, anchor) {
    const control = button(text, () => restoreTrashItem(item, control, () => {
        if (anchor.isConnected && dialog.open) dialog.close();
    }), "primary");
    return control;
}

async function openTrashContents(item, title) {
    trashContentsBody.replaceChildren();
    $("trash-contents-title").textContent = title;
    trashContentsDialog.showModal();
    await loadTrashContents(item);
}

async function loadTrashContents(item) {
    const request = ++trashContentsRequest;
    const path = "/trash/" + item.kind + "/" + item.id;
    const previous = [...trashContentsBody.querySelectorAll("details[data-slide-id]")];
    const expanded = new Set(previous.filter((section) => section.open).map((section) => Number(section.dataset.slideId)));
    const status = element("p", "正在加载内容…", "muted");
    status.setAttribute("role", "status");
    trashContentsBody.replaceChildren(status);
    const actions = $("trash-contents-actions");
    actions.replaceChildren();
    try {
        const contents = await api(path + "/contents");
        if (request !== trashContentsRequest || !trashContentsDialog.open) return;
        $("trash-contents-title").textContent = contents.title;
        const pages = element("div", undefined, "trash-preview-pages");
        const onChange = () => {
            if (pages.isConnected && trashContentsDialog.open) return loadTrashContents(item);
        };
        contents.pages.forEach((page, index) => {
            const open = previous.length ? expanded.has(page.id) : index === 0;
            pages.append(trashPreviewPage(page, path, open, item, onChange));
        });
        if (!contents.pages.length) pages.append(element("p", "这个项目没有页面。", "muted"));
        trashContentsBody.replaceChildren(pages);
        actions.append(trashRestoreButton(item, "恢复" + trashKinds[item.kind], trashContentsDialog, pages));
    } catch (error) {
        if (request === trashContentsRequest && trashContentsDialog.open) status.textContent = error.message;
    }
}

function trashPreviewPage(page, path, expanded, root, onChange) {
    const section = element("details", undefined, "trash-preview-page");
    section.dataset.slideId = page.id;
    section.open = expanded;
    const title = page.title || "第 " + page.position + " 页";
    section.append(element("summary", title + " · " + page.page_type + " · " + page.images.length + " 张图片"));
    const fields = element("dl", undefined, "trash-page-fields");
    for (const [label, value] of [["内容要求", page.content], ["必含文字", page.required_text], ["本页风格", page.local_style]]) {
        if (value) fields.append(element("dt", label), element("dd", value));
    }
    if (fields.childElementCount) section.append(fields);
    if (!page.images.length) {
        section.append(element("p", "这页没有图片。", "muted"));
        return section;
    }
    const gallery = element("div", undefined, "trash-page-images");
    for (const image of page.images) {
        gallery.append(trashPreviewImage(path, image.id, page.selected_node_id === image.id, root, onChange));
    }
    section.append(gallery);
    return section;
}

function trashPreviewImage(path, node, adopted, root, onChange) {
    const item = element("div", undefined, "trash-page-image");
    const imagePath = path + "/images/" + node;
    const title = "图片 #" + node;
    const candidate = adopted ? null : { root, node, title, onChange };
    item.append(trashThumbnail(imagePath, title, () => openTrashImage(imagePath, title, candidate)),
        element("small", (adopted ? "采用图" : "候选图") + " #" + node, adopted ? "trash-adopted" : "muted"));
    if (candidate) {
        const actions = element("div", undefined, "trash-candidate-actions");
        actions.append(...trashCandidateActions(candidate));
        item.append(actions);
    }
    return item;
}

trashImageDialog.addEventListener("close", () => {
    if (!trashImageDialog.open) trashImagePreview.replaceChildren();
});
trashContentsDialog.addEventListener("close", () => {
    if (!trashContentsDialog.open) trashContentsBody.replaceChildren();
});
