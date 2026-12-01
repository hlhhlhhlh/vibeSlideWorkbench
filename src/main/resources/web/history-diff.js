"use strict";

const historyDiffCellLimit = 120000;

function historyTextDiff(before, after) {
    const left = Array.from(before);
    const right = Array.from(after);
    const shortest = Math.min(left.length, right.length);
    let prefix = 0;
    let suffix = 0;
    while (prefix < shortest && left[prefix] === right[prefix]) prefix++;
    while (suffix < shortest - prefix && left[left.length - 1 - suffix] === right[right.length - 1 - suffix]) suffix++;

    const parts = [];
    appendDiffPart(parts, "same", left.slice(0, prefix).join(""));
    const oldText = left.slice(prefix, left.length - suffix);
    const newText = right.slice(prefix, right.length - suffix);
    if (!oldText.length || !newText.length || oldText.length * newText.length > historyDiffCellLimit) {
        appendDiffPart(parts, "removed", oldText.join(""));
        appendDiffPart(parts, "added", newText.join(""));
    } else {
        diffHistoryMiddle(oldText, newText, parts);
    }
    appendDiffPart(parts, "same", left.slice(left.length - suffix).join(""));
    return parts;
}

function diffHistoryMiddle(left, right, parts) {
    const columns = right.length + 1;
    const shared = new Uint16Array((left.length + 1) * columns);
    for (let row = left.length - 1; row >= 0; row--) {
        for (let column = right.length - 1; column >= 0; column--) {
            const index = row * columns + column;
            shared[index] = left[row] === right[column] ? 1 + shared[index + columns + 1]
                : Math.max(shared[index + columns], shared[index + 1]);
        }
    }
    let row = 0;
    let column = 0;
    while (row < left.length || column < right.length) {
        if (row < left.length && column < right.length && left[row] === right[column]) {
            appendDiffPart(parts, "same", left[row++]);
            column++;
        } else if (row < left.length && (column === right.length
                || shared[(row + 1) * columns + column] >= shared[row * columns + column + 1])) {
            appendDiffPart(parts, "removed", left[row++]);
        } else {
            appendDiffPart(parts, "added", right[column++]);
        }
    }
}

function appendDiffPart(parts, kind, text) {
    if (!text) return;
    const last = parts.at(-1);
    if (last?.kind === kind) last.text += text;
    else parts.push({ kind, text });
}
