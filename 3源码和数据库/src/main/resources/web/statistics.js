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
    statisticsResults.replaceChildren();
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
    appendStatisticsRows(body, rows);
    scroll.append(table);
    container.append(scroll);
    return body;
}

function appendStatisticsRows(body, rows) {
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
}

function renderPageCosts(report) {
    if (!report.costs.length) return;
    const details = element("section");
    details.id = "statistics-jobs";
    details.hidden = true;
    const deck = statisticsDeck;
    let active = null;

    function toggle(control, row) {
        if (active) active.setAttribute("aria-expanded", "false");
        details.replaceChildren();
        details.hidden = active === control;
        active = details.hidden ? null : control;
        if (!active) return;
        control.setAttribute("aria-expanded", "true");
        const back = button("收起", () => {
            toggle(control, row);
            control.focus();
        }, "ghost");
        const heading = element("div", undefined, "statistics-detail-heading");
        heading.append(element("strong", control.textContent), back);
        const status = element("p", undefined, "muted");
        status.setAttribute("role", "status");
        const list = element("div");
        const more = button("加载更早任务", loadMore);
        more.id = "statistics-more";
        const params = new URLSearchParams({ from: report.from, until: report.until, slide: row.slide_id });
        let body;
        details.append(heading, status, list, more);
        async function loadMore() {
            setPending(more, true);
            status.textContent = "正在读取任务…";
            try {
                const result = await api("/decks/" + deck + "/statistics-jobs?" + params);
                if (!list.isConnected || !statisticsDialog.open) return;
                const rows = result.jobs.map((job) => {
                    const cost = job.billing_status === "estimated"
                        ? statisticsMoney.format(job.estimated_cost_cents / 100)
                        : job.billing_status === "pending" ? "待确认" : "未知";
                    return ["#" + job.id, job.created_at, job.provider + " / " + job.model,
                        job.retry_of_job_id ? "重试 #" + job.retry_of_job_id : "首次",
                        statuses[job.status], cost];
                });
                if (!body) {
                    body = statisticsTable(list, "任务明细", ["编号", "提交时间（UTC）", "服务商 / 模型", "来源", "状态", "费用估算"], rows);
                    details.scrollIntoView({ block: "nearest" });
                } else {
                    appendStatisticsRows(body, rows);
                }
                more.textContent = "加载更早任务";
                more.hidden = result.nextBefore == null;
                if (!more.hidden) params.set("before", result.nextBefore);
                status.textContent = "已显示 " + (body?.rows.length ?? 0) + " 条任务";
            } catch (error) {
                status.textContent = error.message;
                more.textContent = "重新加载";
            } finally {
                setPending(more, false);
            }
        }
        loadMore();
        back.focus({ preventScroll: true });
        details.scrollIntoView({ block: "nearest" });
    }

    const costs = report.costs.map((row) => {
        const title = "#" + row.slide_id + " " + (row.title || "未命名页面") + (row.deleted_at ? "（已删除）" : "");
        const control = button(title, () => toggle(control, row), "ghost statistics-page");
        control.title = title + " · 查看任务明细";
        control.setAttribute("aria-controls", details.id);
        control.setAttribute("aria-expanded", "false");
        const money = element("span", statisticsMoney.format(row.cents / 100));
        if (row.unpriced) money.append(element("small", "另有 " + row.unpriced + " 项未计入", "muted"));
        return [row.cost_rank, control, row.jobs, row.retries, money,
            row.share_pct == null ? "—" : row.share_pct + "%", statisticsMoney.format(row.cumulative_cents / 100)];
    });
    statisticsTable(statisticsResults, "页面费用排行", ["排名", "页面（点击查看任务）", "任务", "重试", "费用估算", "占比", "累计费用"], costs);
    statisticsResults.append(element("p", "按已知费用从高到低累计，待确认和未知费用不计入。总额为零时不计算占比。", "muted"), details);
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
    renderPageCosts(report);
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
