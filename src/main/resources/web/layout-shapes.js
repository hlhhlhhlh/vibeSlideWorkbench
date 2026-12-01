"use strict";

const layoutShapeNames = {
    rect: "矩形", rounded: "圆角矩形", ellipse: "椭圆", triangle: "三角形",
    diamond: "菱形", line: "直线", arrow: "箭头"
};

function paintLayoutShape(ctx, layer) {
    const { x, y, width, height, shape, color, stroke, strokeWidth, direction } = layer;
    ctx.save();
    ctx.translate(x, y);
    ctx.lineWidth = strokeWidth || 1;
    ctx.lineJoin = "round";
    ctx.lineCap = "round";
    ctx.strokeStyle = stroke;
    ctx.fillStyle = color;
    ctx.beginPath();
    ctx.rect(0, 0, width, height);
    ctx.clip();
    ctx.beginPath();
    if (shape === "line" || shape === "arrow") {
        paintLayoutLine(ctx, shape, width, height, strokeWidth, direction);
    } else {
        const pad = Math.min(strokeWidth / 2, width / 3, height / 3);
        traceLayoutShape(ctx, shape, pad, width - 2 * pad, height - 2 * pad);
        ctx.fill();
        if (strokeWidth) ctx.stroke();
    }
    ctx.restore();
}

function traceLayoutShape(ctx, shape, pad, width, height) {
    if (shape === "ellipse") {
        ctx.ellipse(pad + width / 2, pad + height / 2, width / 2, height / 2, 0, 0, Math.PI * 2);
    } else if (shape === "rounded") {
        ctx.roundRect(pad, pad, width, height, Math.min(width, height) * 0.18);
    } else if (shape === "triangle") {
        ctx.moveTo(pad + width / 2, pad);
        ctx.lineTo(pad + width, pad + height);
        ctx.lineTo(pad, pad + height);
        ctx.closePath();
    } else if (shape === "diamond") {
        ctx.moveTo(pad + width / 2, pad);
        ctx.lineTo(pad + width, pad + height / 2);
        ctx.lineTo(pad + width / 2, pad + height);
        ctx.lineTo(pad, pad + height / 2);
        ctx.closePath();
    } else {
        ctx.rect(pad, pad, width, height);
    }
}

function paintLayoutLine(ctx, shape, width, height, strokeWidth, direction) {
    const pad = strokeWidth / 2;
    const vertical = direction === "up" || direction === "down";
    const backwards = direction === "up" || direction === "left";
    const length = vertical ? height : width;
    const cross = vertical ? width : height;
    const end = backwards ? pad : length - pad;
    const start = backwards ? length - pad : pad;
    const middle = cross / 2;
    const point = (method, along, across) => {
        if (vertical) ctx[method](across, along);
        else ctx[method](along, across);
    };
    point("moveTo", start, middle);
    point("lineTo", end, middle);
    if (shape === "arrow") {
        const head = Math.min(36, (length - strokeWidth) / 3, (cross - strokeWidth) / 2);
        const rear = end + (backwards ? head : -head);
        point("moveTo", rear, middle - head);
        point("lineTo", end, middle);
        point("lineTo", rear, middle + head);
    }
    ctx.stroke();
}
