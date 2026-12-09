package studio.slidebranch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import static studio.slidebranch.Database.number;

final class ProjectStatistics {
    static final String WORD_MIME_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String JOBS = """
            WITH project_jobs AS (
                SELECT j.created_at,j.provider,j.model,j.status,j.estimated_cost_cents,j.billing_status
                FROM generation_job_details j JOIN slides s ON s.id=j.slide_id
                WHERE s.deck_id=? AND j.created_at>=? AND j.created_at<?
            )
            """;
    private static final String TOTALS = """
            count(*) AS jobs,
            count(*) FILTER (WHERE status='succeeded') AS succeeded,
            count(*) FILTER (WHERE status='failed') AS failed,
            count(*) FILTER (WHERE status IN ('queued','running')) AS unfinished,
            coalesce(sum(estimated_cost_cents),0) AS cents,
            count(*) FILTER (WHERE billing_status='pending') AS pending,
            count(*) FILTER (WHERE billing_status='unknown') AS unknown
            """;

    private final Database db;
    private final Collaboration collaboration;

    ProjectStatistics(Database db, Collaboration collaboration) {
        this.db = db;
        this.collaboration = collaboration;
    }

    record Range(LocalDate from, LocalDate until) {
        static Range parse(String from, String until) {
            LocalDate today = LocalDate.now(ZoneOffset.UTC);
            if (from.isEmpty() && until.isEmpty()) {
                return new Range(today.minusDays(29), today);
            }
            if (!from.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || !until.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                throw new Problem(400, "请填写有效的开始和结束日期。");
            }
            try {
                LocalDate start = LocalDate.parse(from);
                LocalDate end = LocalDate.parse(until);
                if (start.isBefore(LocalDate.of(1, 1, 1)) || end.isAfter(LocalDate.of(9999, 12, 30))
                        || start.isAfter(end) || ChronoUnit.DAYS.between(start, end) >= 366) {
                    throw new Problem(400, "日期范围须为正序且最多 366 天。");
                }
                return new Range(start, end);
            } catch (DateTimeParseException invalid) {
                throw new Problem(400, "请填写有效的开始和结束日期。");
            }
        }
    }

    record Report(String title, String from, String until, Map<String, Object> totals,
                  List<Map<String, Object>> days, List<Map<String, Object>> models, List<Map<String, Object>> pages) {}

    Report load(Collaboration.Client user, long deck, Range range) throws Exception {
        return db.transaction(() -> {
            collaboration.projectAccess(user, deck);
            var project = db.one("SELECT title FROM decks WHERE id=? AND deleted_at IS NULL", deck);
            String from = range.from().toString();
            String until = range.until().toString();
            Object[] filter = {deck, from, range.until().plusDays(1).toString()};
            return new Report((String) project.get("title"), from, until,
                    db.one(JOBS + "SELECT " + TOTALS + " FROM project_jobs", filter),
                    db.rows(JOBS + "SELECT date(created_at) AS day," + TOTALS
                            + " FROM project_jobs GROUP BY day ORDER BY day", filter),
                    db.rows(JOBS + "SELECT provider,model," + TOTALS
                            + " FROM project_jobs GROUP BY provider,model ORDER BY jobs DESC,provider,model", filter),
                    db.rows("""
                            SELECT page_type, count(*) AS pages,
                                   count(selected_node_id) AS adopted
                            FROM slide_details WHERE deck_id=? AND deleted_at IS NULL
                            GROUP BY page_type ORDER BY page_type
                            """, deck));
        });
    }

    static byte[] word(Report report) throws IOException {
        try (var document = new XWPFDocument(); var output = new ByteArrayOutputStream()) {
            document.getProperties().getCoreProperties().setTitle("SlideBranch 项目统计");
            paragraph(document, report.title() + " · 项目统计", "Title");
            paragraph(document, "任务提交时间（UTC） " + report.from() + " 至 " + report.until(), null);
            paragraph(document, "任务涵盖已删除页面及重试记录。已知费用为估算，按美元计。", null);
            paragraph(document, "任务汇总", "Heading1");
            table(document, jobHeaders(), List.of(jobColumns(report.totals())));
            paragraph(document, "按模型", "Heading1");
            table(document, labeled("服务商 / 模型", jobHeaders()), report.models().stream()
                    .map(row -> labeled(row.get("provider") + " / " + row.get("model"), jobColumns(row))).toList());
            paragraph(document, "按提交日期（UTC）", "Heading1");
            table(document, labeled("日期", jobHeaders()), report.days().stream()
                    .map(row -> labeled((String) row.get("day"), jobColumns(row))).toList());
            paragraph(document, "当前页面及采用图", "Heading1");
            table(document, List.of("页面类型", "页数", "已采用"), report.pages().stream()
                    .map(row -> List.of(row.get("page_type").toString(), row.get("pages").toString(),
                            row.get("adopted").toString())).toList());
            document.write(output);
            return output.toByteArray();
        }
    }

    private static List<String> jobHeaders() {
        return List.of("任务", "成功", "失败", "未完成", "估算 USD", "待确认", "未知");
    }

    private static List<String> jobColumns(Map<String, Object> row) {
        return List.of(row.get("jobs").toString(), row.get("succeeded").toString(),
                row.get("failed").toString(), row.get("unfinished").toString(),
                BigDecimal.valueOf(number(row, "cents"), 2).toPlainString(),
                row.get("pending").toString(), row.get("unknown").toString());
    }

    private static List<String> labeled(String label, List<String> columns) {
        var row = new java.util.ArrayList<String>();
        row.add(label);
        row.addAll(columns);
        return row;
    }

    private static void paragraph(XWPFDocument document, String text, String style) {
        var paragraph = document.createParagraph();
        if (style != null) {
            paragraph.setStyle(style);
        }
        paragraph.createRun().setText(text);
    }

    private static void table(XWPFDocument document, List<String> headers, List<List<String>> rows) {
        if (rows.isEmpty()) {
            paragraph(document, "暂无记录", null);
            return;
        }
        var table = document.createTable(1, headers.size());
        table.setWidth("100%");
        table.getRow(0).setRepeatHeader(true);
        for (int i = 0; i < headers.size(); i++) {
            var cell = table.getRow(0).getCell(i);
            cell.setColor("E8EAF5");
            cell.setText(headers.get(i));
        }
        for (var values : rows) {
            var row = table.createRow();
            for (int i = 0; i < values.size(); i++) {
                row.getCell(i).setText(values.get(i));
            }
        }
    }
}
