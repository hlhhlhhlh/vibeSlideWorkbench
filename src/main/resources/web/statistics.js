"use strict";

const statisticsDialog = $("statistics-dialog");
const statisticsFilter = $("statistics-filter");
const statisticsSubmit = statisticsFilter.querySelector("button[type=submit]");
const statisticsDownload = $("statistics-download");
const statisticsFrom = $("statistics-from");
const statisticsUntil = $("statistics-until");
const statisticsResults = $("statistics-results");
const statisticsStatus = $("statistics-status");
let statisticsRequest = 0;
let statisticsDeck = null;

$("statistics-button").onclick = () => {
    statisticsDeck = state.deck;
    const today = new Date();
    const start = new Date(today);
    start.setUTCDate(start.getUTCDate() - 29);
    statisticsFrom.value = start.toISOString().slice(0, 10);
    statisticsUntil.value = today.toISOString().slice(0, 10);
    $("exports-dialog").close();
    statisticsDialog.showModal();
    loadProjectStatistics();
};

statisticsFilter.onsubmit = (event) => {
    event.preventDefault();
    loadProjectStatistics();
};

statisticsFilter.oninput = () => {
    statisticsRequest++;
    setPending(statisticsSubmit, false);
    statisticsDownload.hidden = true;
    statisticsStatus.textContent = "点击「筛选」更新报表。";
};

async function loadProjectStatistics() {
    const request = ++statisticsRequest;
    setPending(statisticsSubmit, true);
    const path = "/decks/" + statisticsDeck + "/statistics";
    const params = new URLSearchParams({ from: statisticsFrom.value, until: statisticsUntil.value });
    statisticsStatus.textContent = "正在读取统计数据…";
    statisticsResults.replaceChildren();
    statisticsDownload.hidden = true;
    try {
        const report = await api(path + "?" + params);
        if (request !== statisticsRequest || !statisticsDialog.open) return;
        renderProjectStatistics(report);
        statisticsStatus.textContent = "任务按提交日期统计，含已删除页面及重试。费用为美元估算值。";
        statisticsDownload.href = "/api" + path + "-docx?" + params;
        statisticsDownload.hidden = false;
    } catch (error) {
        if (request === statisticsRequest && statisticsDialog.open) {
            statisticsStatus.textContent = error.message;
        }
    } finally {
        if (request === statisticsRequest) {
            setPending(statisticsSubmit, false);
        }
    }
}

const statisticsMoney = new Intl.NumberFormat("zh-CN", { style: "currency", currency: "USD" });

function statisticsTable(container, title, headers, rows) {
    container.append(element("h3", title));
    if (!rows.length) {
        container.append(element("p", "暂无记录", "muted"));
        return;
    }
    const scroll = element("div", undefined, "statistics-table");
    const table = element("table");
    table.setAttribute("aria-label", title);
    const head = table.createTHead().insertRow();
    for (const header of headers) {
        const cell = element("th", header);
        cell.scope = "col";
        head.append(cell);
    }
    const body = table.createTBody();
    for (const row of rows) {
        const tr = body.insertRow();
        for (const value of row) {
            const cell = tr.insertCell();
            if (value instanceof Node) {
                cell.append(value);
            } else {
                cell.textContent = value;
            }
        }
    }
    scroll.append(table);
    container.append(scroll);
}

function renderProjectStatistics(report) {
    const totals = report.totals;
    const cards = element("dl", undefined, "statistics-cards");
    for (const [label, value] of [
        ["提交任务", totals.jobs],
        ["已成功", totals.succeeded],
        ["失败", totals.failed],
        ["未完成", totals.unfinished],
        ["费用估算", statisticsMoney.format(totals.cents / 100)]
    ]) {
        const card = element("div");
        card.append(element("dt", label), element("dd", value));
        cards.append(card);
    }
    statisticsResults.append(cards, element(
        "p", "费用待确认 " + totals.pending + " 项 · 费用未知 " + totals.unknown + " 项", "muted"
    ));
    const maximum = Math.max(...report.days.map((row) => row.jobs), 1);
    const dailyRows = report.days.map((row) => {
        const bar = element("div", undefined, "statistics-bar");
        const meter = element("meter");
        meter.max = maximum;
        meter.value = row.jobs;
        meter.setAttribute("aria-label", row.day + " 提交任务数");
        bar.append(meter, element("span", row.jobs));
        return [row.day, bar, row.succeeded, row.failed, row.unfinished,
            statisticsMoney.format(row.cents / 100), row.pending, row.unknown];
    });
    const jobHeaders = ["任务", "成功", "失败", "未完成", "费用估算", "待确认", "未知"];
    statisticsResults.append(element("h3", "当前页面与采用图"));
    if (report.pages.length) {
        const pages = element("ul", undefined, "statistics-pages");
        for (const row of report.pages) {
            pages.append(element("li", row.page_type + " · " + row.adopted + " / " + row.pages + " 页已采用"));
        }
        statisticsResults.append(pages);
    } else {
        statisticsResults.append(element("p", "暂无页面", "muted"));
    }
    statisticsTable(statisticsResults, "按模型", ["服务商", "模型", ...jobHeaders], report.models.map((row) =>
        [row.provider, row.model, row.jobs, row.succeeded, row.failed, row.unfinished,
            statisticsMoney.format(row.cents / 100), row.pending, row.unknown]));
    statisticsTable(statisticsResults, "按提交日期（UTC）", ["日期", ...jobHeaders], dailyRows);
}
