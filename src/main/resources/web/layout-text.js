"use strict";

const defaultLayoutFont = "Microsoft YaHei";

function baseLayoutTextStyle(layer) {
    return { fontSize: layer.fontSize, color: layer.color, fontFamily: layer.fontFamily ?? defaultLayoutFont };
}

function sameLayoutTextStyle(first, second) {
    return first.fontSize === second.fontSize && first.color === second.color && first.fontFamily === second.fontFamily;
}

function layoutCharacterStyles(layer) {
    const base = baseLayoutTextStyle(layer);
    const styles = Array(layer.text.length).fill(base);
    for (const { start, end, ...style } of layer.runs ?? []) {
        styles.fill({ ...base, ...style }, start, end);
    }
    return styles;
}

function styledLayoutText(layer, text, styles) {
    const base = baseLayoutTextStyle(layer);
    const runs = [];
    for (let start = 0; start < styles.length;) {
        const style = styles[start];
        let end = start + 1;
        while (end < styles.length && sameLayoutTextStyle(style, styles[end])) end++;
        if (!sameLayoutTextStyle(style, base)) runs.push({ start, end, ...style });
        start = end;
    }
    const updated = { ...layer, text };
    if (runs.length) updated.runs = runs;
    else delete updated.runs;
    return updated;
}

function formatLayoutText(layer, start, end, property, value) {
    const styles = layoutCharacterStyles(layer);
    for (let index = start; index < end; index++) {
        styles[index] = { ...styles[index], [property]: value };
    }
    return styledLayoutText(layer, layer.text, styles);
}

function layoutTextEditRange(previous, text, edit) {
    const change = text.length - previous.length;
    if (edit) {
        let { start, end } = edit;
        if (start === end && change < 0) {
            if (edit.type.endsWith("Backward")) start = Math.max(0, start + change);
            if (edit.type.endsWith("Forward")) end = Math.min(previous.length, end - change);
        }
        const insertedEnd = end + change;
        if (insertedEnd >= start && previous.slice(0, start) === text.slice(0, start)
                && previous.slice(end) === text.slice(insertedEnd)) {
            return { start, end, insertedEnd };
        }
    }
    let start = 0;
    for (const character of previous) {
        if (!text.startsWith(character, start)) break;
        start += character.length;
    }
    let end = previous.length;
    let insertedEnd = text.length;
    for (const character of [...previous.slice(start)].reverse()) {
        if (insertedEnd - character.length < start || !text.slice(0, insertedEnd).endsWith(character)) break;
        end -= character.length;
        insertedEnd -= character.length;
    }
    return { start, end, insertedEnd };
}

function replaceLayoutText(layer, text, edit) {
    const previous = layer.text;
    if (text === previous) return layer;
    const { start, end, insertedEnd } = layoutTextEditRange(previous, text, edit);
    const styles = layoutCharacterStyles(layer);
    const inherited = styles[start === end && start > 0 ? start - 1 : start] ?? baseLayoutTextStyle(layer);
    styles.splice(start, end - start, ...Array(insertedEnd - start).fill(inherited));
    return styledLayoutText(layer, text, styles);
}
