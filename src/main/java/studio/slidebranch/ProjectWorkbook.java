package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipInputStream;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

final class ProjectWorkbook {
    static final String MIME_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_EXPANDED_BYTES = 32 * 1024 * 1024;
    private static final int MAX_PAGES = 500;
    private static final String PROJECT_SHEET = "项目";
    private static final String PAGES_SHEET = "页面";
    private static final List<String> PAGE_FIELDS = List.of("title", "page_type", "required_text", "content", "local_style");
    private static final List<String> PAGE_HEADERS = List.of("标题", "类型", "必须出现的文字", "内容要求", "页面风格");

    private ProjectWorkbook() {}

    static JsonObject read(byte[] bytes) {
        try {
            checkZipBudget(bytes);
            try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                var projectSheet = workbook.getSheet(PROJECT_SHEET);
                var pageSheet = workbook.getSheet(PAGES_SHEET);
                if (projectSheet == null || pageSheet == null) {
                    throw new Problem(400, "请按模板保留「项目」和「页面」两个工作表。");
                }
                var format = new DataFormatter(Locale.ROOT);
                if (!"项目标题".equals(text(projectSheet.getRow(0), 0, format))
                        || !"整稿风格".equals(text(projectSheet.getRow(1), 0, format))) {
                    throw new Problem(400, "「项目」工作表须保留项目标题和整稿风格两行。");
                }
                for (int col = 0; col < PAGE_HEADERS.size(); col++) {
                    if (!PAGE_HEADERS.get(col).equals(text(pageSheet.getRow(0), col, format))) {
                        throw new Problem(400, "「页面」工作表的首行须与模板一致。");
                    }
                }
                if (pageSheet.getLastRowNum() > MAX_PAGES) {
                    throw new Problem(400, "Excel 文稿最多包含 " + MAX_PAGES + " 页。");
                }

                var deck = new JsonObject();
                deck.addProperty("title", text(projectSheet.getRow(0), 1, format));
                deck.addProperty("style", text(projectSheet.getRow(1), 1, format));
                var pages = new JsonArray();
                for (int index = 1; index <= pageSheet.getLastRowNum(); index++) {
                    var row = pageSheet.getRow(index);
                    var page = new JsonObject();
                    for (int col = 0; col < PAGE_FIELDS.size(); col++) {
                        String value = text(row, col, format);
                        if (!value.isBlank()) {
                            page.addProperty(PAGE_FIELDS.get(col), value);
                        }
                    }
                    if (page.size() > 0) {
                        pages.add(page);
                    }
                }
                deck.add("slides", pages);
                return deck;
            }
        } catch (IOException | org.apache.poi.openxml4j.exceptions.OpenXML4JRuntimeException
                | IllegalArgumentException invalid) {
            throw new Problem(400, "无法读取 .xlsx 文稿，请检查文件格式并对照模板。");
        }
    }

    private static void checkZipBudget(byte[] workbook) throws IOException {
        try (var entries = new ZipInputStream(new ByteArrayInputStream(workbook))) {
            int entryCount = 0;
            int expanded = 0;
            var buffer = new byte[8192];
            while (entries.getNextEntry() != null) {
                if (++entryCount > 128) {
                    throw new Problem(400, "Excel 文件中的数据项过多。");
                }
                int count;
                while ((count = entries.read(buffer)) != -1) {
                    expanded += count;
                    if (expanded > MAX_EXPANDED_BYTES) {
                        throw new Problem(400, "Excel 解压后的数据不能超过 32 MB。");
                    }
                }
            }
            if (entryCount == 0) {
                throw new IOException("Missing XLSX package entries");
            }
        }
    }

    private static String text(Row row, int column, DataFormatter format) {
        var cell = row == null ? null : row.getCell(column);
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR) {
            throw new Problem(400, "请将单元格 " + cell.getAddress() + " 改为普通文本或数值。");
        }
        return format.formatCellValue(cell).strip();
    }

    static byte[] template() throws IOException {
        return write("示例演示稿", "", List.of(Map.of(
                "title", "首页", "page_type", "封面", "required_text", "示例演示稿",
                "content", "替换这一行，按页添加文字要求。", "local_style", "")));
    }

    static byte[] export(Database db, long deck) throws Exception {
        var records = db.transaction(() -> new Document(
                db.one("SELECT title,style FROM decks WHERE id=? AND deleted_at IS NULL", deck),
                db.rows("""
                        SELECT title,page_type,required_text,content,local_style
                        FROM slide_details WHERE deck_id=? AND deleted_at IS NULL ORDER BY position LIMIT ?
                        """, deck, MAX_PAGES + 1)));
        if (records.pages().isEmpty()) {
            throw new Problem(409, "请先添加页面，再导出 Excel 文稿。");
        }
        if (records.pages().size() > MAX_PAGES) {
            throw new Problem(409, "Excel 文稿最多包含 " + MAX_PAGES + " 页。");
        }
        return write((String) records.project().get("title"), (String) records.project().get("style"), records.pages());
    }

    private record Document(Map<String, Object> project, List<Map<String, Object>> pages) {}

    private static byte[] write(String title, String style, List<Map<String, Object>> pages) throws IOException {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var project = workbook.createSheet(PROJECT_SHEET);
            project.setColumnWidth(0, 16 * 256);
            project.setColumnWidth(1, 60 * 256);
            addRow(project.createRow(0), List.of("项目标题", title));
            addRow(project.createRow(1), List.of("整稿风格", style));
            var pageSheet = workbook.createSheet(PAGES_SHEET);
            pageSheet.createFreezePane(0, 1);
            var headerStyle = workbook.createCellStyle();
            var bold = workbook.createFont();
            bold.setBold(true);
            headerStyle.setFont(bold);
            var header = pageSheet.createRow(0);
            addRow(header, PAGE_HEADERS);
            for (int col = 0; col < PAGE_HEADERS.size(); col++) {
                header.getCell(col).setCellStyle(headerStyle);
                pageSheet.setColumnWidth(col, (col < 2 ? 16 : 36) * 256);
            }
            int index = 1;
            for (var page : pages) {
                addRow(pageSheet.createRow(index++), PAGE_FIELDS.stream().map(key -> (String) page.get(key)).toList());
            }
            workbook.write(output);
            return output.toByteArray();
        }
    }

    private static void addRow(Row row, List<String> values) {
        for (int col = 0; col < values.size(); col++) {
            row.createCell(col).setCellValue(values.get(col));
        }
    }
}
