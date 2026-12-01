"use strict";

const layoutWidth = 1600;
const layoutHeight = 900;
const layoutMinSize = 24;
const layoutFont = '"Microsoft YaHei", "PingFang SC", sans-serif';

function parsePageLayout(page) {
    return page ? JSON.parse(page.layout_json ?? "[]") : [];
}

function layoutImageUrl(slide, asset, deck, version) {
    if (version == null) return "/api/slides/" + slide + "/layout-images/" + asset;
    return "/api" + versionPath(deck, version) + "/pages/" + slide + "/layout-images/" + asset;
}

function masterImageUrl(deck, asset, version) {
    const scope = version == null ? "/decks/" + deck : versionPath(deck, version);
    return "/api" + scope + "/master-images/" + asset;
}

function effectiveLayout(layers, master, position) {
    const shared = master.map((layer) => layer.type === "text"
        ? { ...layer, text: layer.text.replaceAll("{页码}", String(position)) } : layer);
    return [...layers, ...shared];
}

function layoutAssetIds(layers) {
    return [...new Set(layers.filter((layer) => layer.type === "image").map((layer) => layer.assetId))];
}

async function loadLayoutImages(layers, url, images, onError) {
    await Promise.all(layoutAssetIds(layers).filter((asset) => !images.has(asset)).map(async (asset) => {
        try {
            images.set(asset, await loadLayoutImage(url(asset)));
        } catch (error) {
            if (!onError) throw error;
            onError(error);
        }
    }));
}

function loadLayoutImage(url) {
    return new Promise((resolve, reject) => {
        const image = new Image();
        image.onload = () => resolve(image);
        image.onerror = () => reject(new Error("有一张布局图片无法读取。"));
        image.src = url;
    });
}

function paintPageLayout(canvas, layers, images) {
    const ctx = canvas.getContext("2d");
    ctx.save();
    ctx.scale(canvas.width / layoutWidth, canvas.height / layoutHeight);
    ctx.fillStyle = "#ffffff";
    ctx.fillRect(0, 0, layoutWidth, layoutHeight);
    for (const layer of layers) {
        switch (layer.type) {
            case "image":
                paintLayoutImage(ctx, layer, images.get(layer.assetId));
                break;
            case "text":
                paintLayoutText(ctx, layer);
                break;
            case "rect":
                ctx.fillStyle = layer.color;
                ctx.fillRect(layer.x, layer.y, layer.width, layer.height);
                break;
            case "shape":
                paintLayoutShape(ctx, layer);
                break;
        }
    }
    ctx.restore();
}

function paintLayoutImage(ctx, layer, image) {
    const { x, y, width, height } = layer;
    if (!image) {
        ctx.fillStyle = "#e5e7eb";
        ctx.fillRect(x, y, width, height);
        return;
    }
    const horizontalScale = width / image.naturalWidth;
    const verticalScale = height / image.naturalHeight;
    const scale = layer.background ? Math.max(horizontalScale, verticalScale) : Math.min(horizontalScale, verticalScale);
    const imageWidth = image.naturalWidth * scale;
    const imageHeight = image.naturalHeight * scale;
    ctx.drawImage(image, x + (width - imageWidth) / 2, y + (height - imageHeight) / 2, imageWidth, imageHeight);
}

function paintLayoutText(ctx, layer) {
    const { x, y, width, height, fontSize, text, color } = layer;
    ctx.save();
    ctx.beginPath();
    ctx.rect(x, y, width, height);
    ctx.clip();
    ctx.font = "600 " + fontSize + "px " + layoutFont;
    ctx.fillStyle = color;
    ctx.textBaseline = "top";
    const lines = text.split(/\r?\n/u).flatMap((line) => layoutTextLines(ctx, line, width));
    for (const [index, line] of lines.entries()) {
        const offset = index * fontSize * 1.25;
        if (offset >= height) break;
        ctx.fillText(line, x, y + offset);
    }
    ctx.restore();
}

function layoutTextLines(ctx, text, width) {
    const lines = [];
    let line = "";
    const pieces = text.match(/[A-Za-z0-9_]+|\s+|[^A-Za-z0-9_\s]/gu) ?? [];
    for (const piece of pieces) {
        if (line && ctx.measureText(line + piece).width > width) {
            lines.push(line.trimEnd());
            line = "";
        }
        if (ctx.measureText(piece).width <= width || !piece.trim()) {
            line += line ? piece : piece.trimStart();
            continue;
        }
        for (const character of piece) {
            if (line && ctx.measureText(line + character).width > width) {
                lines.push(line);
                line = "";
            }
            line += character;
        }
    }
    lines.push(line);
    return lines;
}

async function renderedLayoutFile(layers, images, position) {
    if (layoutAssetIds(layers).some((asset) => !images.has(asset))) {
        throw new Error("请确认所有布局图片都已加载。");
    }
    const canvas = document.createElement("canvas");
    canvas.width = layoutWidth;
    canvas.height = layoutHeight;
    paintPageLayout(canvas, layers, images);
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/png"));
    if (!blob) throw new Error("无法生成整页图片。");
    return new File([blob], "page-" + position + ".png", { type: "image/png" });
}

function pageLayoutPreview(page, layers, deck, version, master = []) {
    const canvas = element("canvas", undefined, "layout-preview");
    canvas.width = 640;
    canvas.height = 360;
    canvas.setAttribute("role", "img");
    canvas.setAttribute("aria-label", "第 " + page.position + " 页的可编辑布局预览");
    const images = new Map();
    const composed = effectiveLayout(layers, master, page.position);
    const showError = (error) => { canvas.title = error.message; };
    paintPageLayout(canvas, composed, images);
    const requests = [
        loadLayoutImages(layers, (asset) => layoutImageUrl(page.source_slide_id, asset, deck, version), images, showError),
        loadLayoutImages(master, (asset) => masterImageUrl(deck, asset, version), images, showError)
    ];
    void Promise.all(requests).then(() => paintPageLayout(canvas, composed, images));
    return canvas;
}
