"use strict";

// Paint the hills and sky once. Only the small moving brush marks need a new frame.
(() => {
    const sky = document.getElementById("night-paint");
    const light = document.getElementById("night-light");
    const banner = sky.closest(".home-head");
    const motion = matchMedia("(prefers-reduced-motion: reduce)");
    const { sin, cos, PI } = Math;
    const tau = 2 * PI;
    const paint = sky.getContext("2d");
    const glow = light.getContext("2d");
    if (!paint || !glow) return;
    paint.scale(1.5, 1.5);
    paint.lineCap = glow.lineCap = "round";
    let seed = 804;
    function random() {
        seed = (Math.imul(1664525, seed) + 1013904223) >>> 0;
        return seed / 4294967296;
    }
    const pick = colors => colors[Math.floor(random() * colors.length)];
    const blue = ["#164392", "#154db2", "#4388cf", "#2285b9", "#5482c6", "#0e326b"];
    const foam = ["#80cce2", "#c3dece", "#478cc0", "#e5edbb", "#64adcc", "#3681c7"];
    const gold = ["#fff0a0", "#efac36", "#ffffc2", "#ffdf61", "#ffe99a"];
    function stroke(ctx, x, y, a, length, width, color, bend = 0) {
        const dx = cos(a), dy = sin(a);
        ctx.strokeStyle = color;
        ctx.lineWidth = width;
        ctx.beginPath();
        ctx.moveTo(x, y);
        ctx.quadraticCurveTo(x + dx * length / 2 - dy * bend, y + dy * length / 2 + dx * bend,
            x + dx * length, y + dy * length);
        ctx.stroke();
    }
    function disk(ctx, x, y, radius, color) {
        ctx.fillStyle = color;
        ctx.beginPath();
        ctx.arc(x, y, radius, 0, tau);
        ctx.fill();
    }
    function halo(ctx, x, y, r, color) {
        const sun = ctx.createRadialGradient(x, y, 0, x, y, r);
        sun.addColorStop(0, color);
        sun.addColorStop(1, "transparent");
        disk(ctx, x, y, r, sun);
    }
    const base = paint.createLinearGradient(0, 0, 0, 340);
    base.addColorStop(0, "#071c5c");
    base.addColorStop(.63, "#246cba");
    base.addColorStop(.82, "#97cdd0");
    base.addColorStop(1, "#111e46");
    paint.fillStyle = base;
    paint.fillRect(0, 0, 1240, 340);
    for (let i = 0; i < 19500; i++) {
        const x = random() * 1260 - 20, y = random() * 313;
        const a = .38 * sin(x / 62 + y / 58) + .17 * cos(y / 31);
        paint.globalAlpha = .16 + random() * .5;
        stroke(paint, x, y, a, 4 + random() * 22, .6 + random() * 3, pick(blue), sin(x / 35));
    }

    // Each curve is sampled both by the paintbrush and by the travelling highlights.
    const curls = [
        t => {
            const a = 2.65 + t * 10.7, r = (1 - t) ** 1.35;
            return [766 + 250 * r * cos(a), 136 + 119 * r * sin(a)];
        },
        t => {
            const a = 3.8 - t * 10.5, r = (1 - t) ** 1.28;
            return [949 + 148 * r * cos(a), 172 + 80 * r * sin(a)];
        },
        t => [310 + t * 1060, 232 + 23 * cos(t * 14) - 88 * t ** 4],
        t => [156 + t * 1140, 20 + 42 * sin(t * 9) + 15 * cos(t * 19)]
    ];
    function mark(ctx, curve, t, offset, w, color, length) {
        const [x, y] = curve(t);
        const [nx, ny] = curve(t + .0001);
        const a = Math.atan2(ny - y, nx - x);
        stroke(ctx, x - offset * sin(a), y + offset * cos(a), a, length, w, color, -.45);
    }
    curls.forEach((curve, i) => {
        for (let k = 0; k < 2800; k++) {
            const t = random() * .994;
            const spread = i < 2 ? 32 * (1 - t) + 2 : 16;
            const d = random() * 2 - 1;
            paint.globalAlpha = (.35 + .59 * random()) * (i === 3 ? .43 : 1);
            mark(paint, curve, t, d * spread, .6 + random() * 2.8,
                pick(Math.abs(d) < .48 ? foam : blue), (4 + random() * 21) * (i < 2 ? 1 - .82 * t : 1));
        }
    });
    const stars = [[120,58,12],[366,38,12],[492,143,19],[575,46,11],[682,167,9],
        [802,46,15],[909,77,9],[1006,31,13],[1131,87,39],[1198,161,10],[1037,139,8]];
    for (const [x, y, r] of stars) {
        paint.globalAlpha = 1;
        halo(paint, x, y, 3.4 * r, "#ffde55");
        for (let i = 0; i < 28 * r; i++) {
            const a = random() * tau, d = r * (.48 + random() * 1.95);
            paint.globalAlpha = .25 + random() * .57;
            stroke(paint, x + cos(a) * d, y + sin(a) * d, a + PI / 2,
                Math.min(d * .5, 3 + random() * 10), .6 + random() * 2.4, pick(d > r * 1.45 ? foam : gold), 1.1);
        }
        paint.globalAlpha = 1;
        disk(paint, x, y, r * .77, "#ffe466");
        if (r > 30) {
            disk(paint, x, y, r * .91, "#ffca32");
            disk(paint, x - 12, y - 8, r * .74, "#e99627");
            for (let i = 0; i < 165; i++) {
                const a = random() * 3.3 - 1.35, d = r * (.63 + .25 * random());
                stroke(paint, x + cos(a) * d, y + sin(a) * d, a + PI / 2, 7, 1.8, pick(gold), .4);
            }
        } else disk(paint, x, y, r * .45, "#fffed0");
    }

    function hill(height, color, colors) {
        paint.fillStyle = color;
        paint.beginPath();
        paint.moveTo(0, 340);
        for (let x = 0; x <= 1240; x++) paint.lineTo(x, height(x));
        paint.lineTo(1240, 340);
        paint.fill();
        for (let i = 0; i < 3200; i++) {
            const x = random() * 1240;
            stroke(paint, x, height(x) + random() * 54, Math.atan((height(x + 5) - height(x)) / 5),
                5 + random() * 17, .6 + random() * 2, pick(colors));
        }
    }
    hill(x => 261 + 15 * sin(x / 51) + 7 * sin(x / 21) - 40 * Math.exp(-(((x - 1160) / 120) ** 2)),
        "#254799", ["#3b66a5","#0e3c85","#4376af","#307ead"]);
    hill(x => 291 + 13 * sin(x / 59) + 6 * cos(x / 29), "#102958", ["#164278","#092555","#195985"]);
    function house(x, y, w, h, roof) {
        paint.fillStyle = pick(["#59869c","#315676","#788fa0","#28496b"]);
        paint.fillRect(x, y - h, w, h);
        paint.fillStyle = "#091b41";
        paint.beginPath();
        paint.moveTo(x - 3, y - h);
        paint.lineTo(x + w * .55, y - h - roof);
        paint.lineTo(x + w + 3, y - h);
        paint.fill();
        for (let a = 3; a < w - 3; a += 7) {
            paint.fillStyle = pick(gold);
            paint.fillRect(x + a, y - 9, 3, 5);
        }
    }
    for (let i = 0; i < 43; i++) house(580 + random() * 660, 305 + random() * 29, 12 + random() * 20, 10 + random() * 12, 8);
    house(880, 315, 18, 49, 49);
    hill(x => 328 + 8 * cos(x / 27) + 14 * sin(x / 77), "#08152b", ["#091937","#0e3153","#0f3442"]);
    function cypress(cx, height, width) {
        for (let k = 0; k < 1650; k++) {
            const t = random();
            const x = cx + 6 * sin(t * 11) + width * (random() - .5) * (1 - t ** 2);
            stroke(paint, x, 355 - t * height, -1.58 + .19 * cos(t * 17), random() * 29 + 5,
                random() * 3 + 1, pick(["#061528","#061129","#0e2430","#09233c","#163638"]), 3 * sin(t * 21));
        }
    }
    cypress(565, 223, 54);
    cypress(596, 148, 34);
    cypress(535, 108, 23);
    cypress(1220, 112, 28);

    // Reuse the painted sky outside the slide. Never draw on the user's preview.
    document.getElementById("workspace")?.style.setProperty("--studio-sky",
        "url(" + sky.toDataURL("image/jpeg", .84) + ")");

    const journey = banner.querySelector(".ai-sky");
    // Retain the vector fallback on browsers that can't decode the illustration.
    const art = new Image();
    art.onload = () => journey.classList.add("illustrated");
    // Preserve the native button and its accessible name, replacing only the ornament.
    document.querySelectorAll("#home-new > .peek-cat, #import-deck > .peek-cat").forEach(cat => {
        const charm = document.createElement("i");
        charm.className = "story-charm";
        charm.setAttribute("aria-hidden", "true");
        cat.replaceWith(charm);
    });
    const capeStage = document.querySelector(".home-head .ai-steps");
    if (capeStage && !capeStage.querySelector(".cape-glimmer")) {
        const ns = "http://www.w3.org/2000/svg";
        const glimmer = document.createElementNS(ns, "svg");
        glimmer.setAttribute("class", "cape-glimmer");
        glimmer.setAttribute("viewBox", "0 0 1000 385");
        glimmer.setAttribute("aria-hidden", "true");
        // Diffuse amber light travels independently of the embroidered line.
        const halo = document.createElementNS(ns, "g");
        halo.setAttribute("class", "cape-halo");
        glimmer.append(halo);
        for (const d of [
            "M14 108 Q34 17 126 56 T259 94 C340 111 308 -23 434 19 S540 130 706 132",
            "M22 298 C133 370 181 219 289 267 S373 372 473 303 S589 274 649 268 Q703 250 745 183"
        ]) {
            const seam = document.createElementNS(ns, "path");
            seam.setAttribute("d", d);
            seam.setAttribute("pathLength", "100");
            halo.append(seam.cloneNode(false));
            glimmer.append(seam);
        }
        capeStage.prepend(glimmer);
    }
    art.src = "/sunlit-studio.png?v=mantle";
    const steps = [...journey.querySelectorAll(".ai-step")];
    const example = journey.querySelector(".ai-example strong");
    const compareLight = journey.querySelector(".compare-light");
    function compareOriginal(original) {
        journey.classList.toggle("show-original", original);
        compareLight.textContent = original ? "看改图" : "看原图";
    }
    compareLight.addEventListener("click", () => {
        compareOriginal(!journey.classList.contains("show-original"));
        dwell = 0;
    });
    const examples = [
        "导入《追光计划》文稿，准备沙漠摄影展提案",
        "AI 根据文稿生成沙漠日落主题的幻灯片",
        "把日落换成星夜，保留树和沙丘的轮廓"
    ];
    let step = 1, dwell = 0;
    function selectStep(index) {
        step = index;
        dwell = 0;
        journey.dataset.step = String(index);
        compareLight.hidden = index !== 2;
        compareOriginal(false);
        steps.forEach((button, i) => button.setAttribute("aria-pressed", String(i === index)));
        example.textContent = examples[index];
    }
    steps.forEach((button, index) => {
        button.setAttribute("aria-label", button.querySelector("span").textContent + "，" + examples[index]);
        button.addEventListener("click", () => selectStep(index));
    });

    // Only diffuse, gently drifting highlights follow the painted brushwork.

    const sparks = Array.from({ length: 290 }, (_, i) => ({
        curve: curls[i % curls.length], offset: random() * 16 - 8,
        phase: random(), speed: .023 + random() * .037, length: 3 + random() * 9
    }));
    let elapsed = 0, last = 0, frame = 0, visible = false;
    function animate(now) {
        frame = requestAnimationFrame(animate);
        if (now - last < 33) return;
        const dt = Math.min(80, now - last) / 1000;
        elapsed += dt * .38;
        if (!journey.matches(":hover, :focus-within, .show-original")) dwell += dt;
        if (dwell >= 6.5) selectStep((step + 1) % steps.length);
        last = now;
        glow.clearRect(0, 0, 1240, 340);
        glow.globalCompositeOperation = "lighter";
        glow.globalAlpha = 1;
        for (const spark of sparks) {
            const t = (spark.phase + elapsed * spark.speed) % 1;
            glow.globalAlpha = .42 * sin(PI * t) ** 2;
            mark(glow, spark.curve, t, spark.offset, 1.6, "#d1faff", spark.length * (1 - t * .66));
        }
        for (const [x, y, r] of stars) {
            glow.globalAlpha = .38 + .29 * sin(elapsed * 1.45 + x);
            halo(glow, x, y, r * 2.8, "#ffd444");
            if (r > 30) continue;
            stroke(glow, x, y - r * 1.5, PI / 2, 3 * r, 1.4, "#fffdd4");
            stroke(glow, x - r, y, 0, 2 * r, 1.4, "#fffdd4");
        }
    }
    function sync() {
        cancelAnimationFrame(frame);
        if (motion.matches) glow.clearRect(0, 0, 1240, 340);
        if (visible && !document.hidden && !motion.matches && !banner.classList.contains("paused")) {
            frame = requestAnimationFrame(animate);
        }
    }
    new IntersectionObserver(([entry]) => {
        visible = entry.isIntersecting;
        sync();
    }).observe(sky);
    document.addEventListener("visibilitychange", sync);
    motion.addEventListener("change", sync);
    document.getElementById("motion-toggle").addEventListener("click", sync);
})();

// Keep feedback outside the controls so it survives a redraw or an opening dialog.
(() => {
    const reduced = matchMedia("(prefers-reduced-motion: reduce)");
    const ns = "http://www.w3.org/2000/svg";
    const stories = [
        ["#theme-button", "lantern"],
        ["#settings-button", "telescope"],
        ["#cloud-button", "atlas"],
        ["#trash-button", "baobab"],
        ["#exports-button", "plane"],
        ["#add-slide, .add-slide-tile", "sheep"],
        ["#upload-button, #library-add", "well"],
        ["#generate-all", "volcano"],
        ["#members-button", "birds"],
        ["#style-button, #deck-style-link", "rose"],
        ["#screen-start, #text-form [type=submit]", "dusk"],
        ["#cloud-account-button", "king"],
        ["#library-button", "friends"],
        ["#history-button, #library-close", "orbit"],
        ["#history-save, .edit-form [type=submit]", "garden"],
        ["#commands", "comet"]
    ];
    const atlas = new Image();
    const cells = ["lantern", "telescope", "atlas", "baobab", "plane", "sheep", "well", "volcano", "birds"];
    const fallback = ["dusk", "king", "orbit", "friends", "comet", "reader", "rose", "dusk", "garden"];
    function loadAtlas() {
        if (document.body.dataset.view === "deck" && !atlas.src) atlas.src = "/journeys.png";
    }
    new MutationObserver(loadAtlas).observe(document.body, { attributes: true, attributeFilter: ["data-view"] });
    loadAtlas();
    function storyFor(button) {
        return stories.find(([selector]) => button.matches(selector))?.[1] || "traveler";
    }
    function makeStory(button) {
        let story = storyFor(button);
        const index = cells.indexOf(story);
        if (index >= 0 && atlas.naturalWidth) {
            const art = document.createElement("i");
            art.className = "journey-cell";
            art.dataset.story = story;
            art.setAttribute("aria-hidden", "true");
            art.style.backgroundPosition = (index % 3 * 50) + "% " + (Math.floor(index / 3) * 50) + "%";
            return art;
        }
        if (index >= 0) story = fallback[index];
        const symbol = document.getElementById(story === "traveler" ? "sky-rover" : "story-" + story);
        const svg = document.createElementNS(ns, "svg");
        svg.setAttribute("viewBox", symbol.getAttribute("viewBox"));
        svg.setAttribute("aria-hidden", "true");
        svg.dataset.story = story;
        for (const child of symbol.children) svg.append(child.cloneNode(true));
        return svg;
    }
    let peek;
    function clearPeek() {
        peek?.remove();
        peek = null;
    }
    const hoverTargets = ".topbar button:enabled:not(#fox-toggle), #workspace .panel-header button:enabled, #workspace button.primary:enabled, #trash-button:enabled, #deck-style-link:enabled, .add-slide-tile:enabled, #screen-start:enabled";
    function appear(event) {
        if (reduced.matches || document.body.dataset.view !== "deck" || event.pointerType === "touch") return;
        const button = event.target.closest(hoverTargets);
        if (!button || button.contains(event.relatedTarget)) return;
        const rect = button.getBoundingClientRect();
        clearPeek();
        peek = makeStory(button);
        peek.classList.add("traveler-peek");
        const size = Math.min(68, Math.max(32, rect.top - 3));
        peek.style.setProperty("--scene-size", size + "px");
        peek.style.left = Math.min(innerWidth - 42, Math.max(42, rect.left + rect.width / 2)) + "px";
        peek.style.top = Math.max(2, rect.top - size - 1) + "px";
        document.body.append(peek);
    }
    function leave(event) {
        const button = event.target.closest(hoverTargets);
        if (button && !button.contains(event.relatedTarget)) clearPeek();
    }
    document.addEventListener("pointerover", appear);
    document.addEventListener("pointerout", leave);
    document.addEventListener("focusin", event => {
        if (event.target.matches(":focus-visible")) appear(event);
    });
    document.addEventListener("focusout", leave);
    document.addEventListener("scroll", clearPeek, true);
    window.addEventListener("blur", clearPeek);
    window.addEventListener("resize", clearPeek);
    window.addEventListener("hashchange", clearPeek);
    document.addEventListener("click", event => {
        clearPeek();
        const button = event.target.closest(".topbar button, #workspace button");
        if (!button || button.disabled || button.id === "fox-toggle" || !button.getClientRects().length ||
            document.body.dataset.view !== "deck" || reduced.matches) return;
        const rect = button.getBoundingClientRect();
        const x = Math.max(56, Math.min(innerWidth - 56, rect.left + rect.width / 2));
        const size = Math.min(80, Math.max(32, rect.top - 7));
        const y = Math.max(size + 6, rect.top);
        const host = document.createElement("span");
        host.className = "orbit-feedback";
        host.style.setProperty("--scene-size", size + "px");
        host.setAttribute("aria-hidden", "true");
        host.style.left = x + "px";
        host.style.top = y + "px";
        const hasStory = button.matches(hoverTargets) || button.matches("[type=submit]");
        if (hasStory) host.append(makeStory(button));
        for (let i = -1; i <= 1; i++) {
            if (!i && hasStory) continue;
            const spark = document.createElement("span");
            spark.textContent = i ? "✦" : "★";
            spark.style.setProperty("--offset", (i * (hasStory ? size * .56 : 24)) + "px");
            spark.style.fontSize = i ? "19px" : "32px";
            host.append(spark);
        }
        host.style.setProperty("--lift", -(size / 2 + 3) + "px");
        document.body.append(host);
        // A modal opened by this same click lives above every normal z-index.
        requestAnimationFrame(() => {
            const dialog = document.querySelector("dialog:modal");
            if (!dialog || !host.isConnected) return;
            if (host.showPopover) {
                host.popover = "manual";
                host.showPopover();
            } else dialog.append(host);
        });
        setTimeout(() => host.remove(), 1420);
    }, true);
})();
// The fox delegates to the real controls, including permission and confirmation checks.
(() => {
    const trigger = document.getElementById("fox-toggle");
    const menu = document.getElementById("fox-menu");
    const grid = menu.querySelector(".fox-actions");
    const prompts = [
        "将标题放在左上方，主要插图移到右侧，正文左对齐。保留所有文字、数字和配色。",
        "把背景改成深蓝色的月夜，在远处加入柔和的星光。保持主体、构图和文字不变，确保文字清晰。",
        "将正文精简成三条要点，原样保留标题、专有名词、数值和单位。留出更多空白。"
    ];
    const chips = menu.querySelectorAll(".fox-prompts button");
    const hint = menu.querySelector("#fox-hint");
    const shortcuts = [
        ["add-slide", "新增一页", "plus"],
        ["text-content", "填写文稿", "upload"],
        ["generate-all", "批量生成", "sparkle"],
        ["instruction", "一句话改图", "edit"],
        ["style-button", "项目风格", "palette"],
        ["library-button", "素材库", "image"],
        ["history-button", "版本管理", "restore"],
        ["exports-button", "导出演示稿", "download"]
    ];
    const open = () => menu.matches(":popover-open");
    if (!menu.showPopover) {
        menu.hidden = true;
        trigger.hidden = true;
        return;
    }
    trigger.setAttribute("popovertarget", menu.id);
    const targetFor = id => document.getElementById(id);
    const available = control => Boolean(control && !control.disabled && !control.readOnly &&
        !control.closest("[hidden]") && control.getClientRects().length);
    function position() {
        const anchor = trigger.getBoundingClientRect();
        const width = Math.min(324, innerWidth - 20);
        menu.style.width = width + "px";
        menu.style.left = Math.max(10, Math.min(innerWidth - width - 10, anchor.left + anchor.width / 2 - width / 2)) + "px";
        const top = Math.max(8, anchor.bottom + 10);
        menu.style.top = top + "px";
        menu.style.maxHeight = Math.max(110, innerHeight - top - 12) + "px";
    }
    function close() {
        if (open()) menu.hidePopover();
        trigger.focus({ preventScroll: true });
    }
    function invoke(id) {
        const control = targetFor(id);
        if (id !== "commands" && !available(control)) return refresh();
        close();
        if (id === "instruction" || id === "text-content") {
            control.scrollIntoView({ block: "center", behavior: "instant" });
            control.focus();
        } else control.click();
    }
    for (const [id, label, glyph] of shortcuts) {
        const button = document.createElement("button");
        button.type = "button";
        button.dataset.shortcut = id;
        const symbol = document.createElement("span");
        const source = targetFor(id)?.querySelector("svg.i");
        if (source) symbol.append(source.cloneNode(true));
        else if (typeof icon === "function" && glyph !== "edit") symbol.append(icon(glyph));
        else symbol.textContent = "✎";
        symbol.setAttribute("aria-hidden", "true");
        button.append(symbol, label);
        button.addEventListener("click", () => invoke(id));
        grid.append(button);
    }
    function refresh() {
        const field = targetFor("instruction");
        const editable = available(field);
        let fits = false;
        chips.forEach((chip, i) => {
            const length = (field?.value || "").length + (field?.value ? 1 : 0) + prompts[i].length;
            chip.disabled = !editable || (field.maxLength >= 0 && length > field.maxLength);
            chip.title = prompts[i];
            fits ||= !chip.disabled;
        });
        hint.textContent = !editable ? "选中图片后可用" : fits ? "只填入，不提交" : "指令长度不足";
        for (const item of grid.children) {
            const id = item.dataset.shortcut;
            item.disabled = !available(targetFor(id));
            item.title = item.disabled ? (id === "instruction" ? "生成或选择一张图片后可改图" : "当前页面或权限暂不支持") : "";
        }
    }
    const watcher = new MutationObserver(() => {
        if (document.body.dataset.view !== "deck") {
            if (open()) menu.hidePopover();
        } else refresh();
    });
    menu.addEventListener("beforetoggle", event => {
        const showing = event.newState === "open";
        trigger.setAttribute("aria-expanded", String(showing));
        watcher.disconnect();
        if (!showing) return;
        position();
        refresh();
        watcher.observe(document.body, { attributes: true, attributeFilter: ["data-view"] });
        for (const area of document.querySelectorAll("#workspace, .project-tools")) {
            watcher.observe(area, { subtree: true, childList: true, attributes: true, attributeFilter: ["hidden","disabled","readonly"] });
        }
    });
    menu.addEventListener("toggle", () => {
        if (open()) grid.querySelector("button:enabled")?.focus({ preventScroll: true });
    });
    window.addEventListener("resize", () => { if (open()) position(); });
    document.getElementById("fox-close").addEventListener("click", close);
    document.getElementById("fox-all").addEventListener("click", () => invoke("commands"));
    chips.forEach((chip, i) => chip.addEventListener("click", () => {
        refresh();
        if (chip.disabled) return;
        const field = targetFor("instruction");
        field.value += (field.value ? "\n" : "") + prompts[i];
        field.dispatchEvent(new Event("input", { bubbles: true }));
        invoke("instruction");
    }));
    menu.addEventListener("keydown", event => {
        if (event.key === "Escape") {
            event.preventDefault();
            event.stopPropagation();
            close();
            return;
        }
        const delta = { ArrowDown: 2, ArrowUp: -2, ArrowLeft: -1, ArrowRight: 1 }[event.key];
        if (!delta || !grid.contains(event.target)) return;
        event.preventDefault();
        const items = Array.from(grid.children);
        let i = items.indexOf(document.activeElement);
        for (let n = 0; n < items.length; n++) {
            i = (i + delta + items.length) % items.length;
            if (!items[i].disabled) return items[i].focus();
        }
    });
})();
