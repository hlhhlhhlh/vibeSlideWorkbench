"use strict";

const layoutHistoryLimit = 50;
const layoutSnapPixels = 7;

function layoutEditSnapshot(context) {
    // 编辑时替换元素对象，快照只需复制图层数组。
    return { layers: [...context.layers], selected: context.selected, useMaster: context.useMaster };
}

function layoutChanged(before, current) {
    if (before.layers.length !== current.layers.length || before.useMaster !== current.useMaster) return true;
    return before.layers.some((layer, index) => {
        const next = current.layers[index];
        return layer !== next && JSON.stringify(layer) !== JSON.stringify(next);
    });
}

class LayoutEditHistory {
    past = [];
    future = [];

    record(before, current) {
        if (!layoutChanged(before, current)) return;
        this.past.push(before);
        if (this.past.length > layoutHistoryLimit) this.past.shift();
        this.future.length = 0;
    }

    undo(current) {
        if (!this.past.length) return null;
        this.future.push(current);
        return this.past.pop();
    }

    redo(current) {
        if (!this.future.length) return null;
        this.past.push(current);
        return this.future.pop();
    }
}

function snapLayoutLayer(layer, neighbors, resizing, tolerance) {
    const x = snapLayoutAxis(layer.x, layer.width, layoutWidth, tolerance.x, resizing,
        neighbors.flatMap(({ x, width }) => layoutAnchors(x, width)));
    const y = snapLayoutAxis(layer.y, layer.height, layoutHeight, tolerance.y, resizing,
        neighbors.flatMap(({ y, height }) => layoutAnchors(y, height)));
    const geometry = resizing ? { width: layer.width + x.delta, height: layer.height + y.delta }
        : { x: layer.x + x.delta, y: layer.y + y.delta };
    return { layer: { ...layer, ...geometry }, x: x.guide, y: y.guide };
}

function layoutAnchors(start, size) {
    return [start, start + size / 2, start + size];
}

function snapLayoutAxis(start, size, limit, tolerance, resizing, otherGuides) {
    const anchors = resizing ? [start + size] : layoutAnchors(start, size);
    const guides = [...new Set([...layoutAnchors(0, limit), ...otherGuides])];
    const minDelta = resizing ? layoutMinSize - size : -start;
    const maxDelta = limit - start - size;
    let nearest = { distance: Infinity, delta: 0, guide: null };
    for (const guide of guides) {
        for (const anchor of anchors) {
            const distance = Math.abs(guide - anchor);
            const delta = Math.round(guide - anchor);
            if (distance <= tolerance && distance < nearest.distance && delta >= minDelta && delta <= maxDelta) {
                nearest = { distance, delta, guide };
            }
        }
    }
    return nearest;
}
