package studio.slidebranch;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static studio.slidebranch.Database.number;

final class Studio {
    final Database db;
    final LocalSettings settings;
    volatile Images images;
    final Path assets;
    final Path exports;

    Studio(Database db, Path data) throws Exception {
        this.db = db;
        settings = new LocalSettings(data);
        images = settings.images();
        assets = Files.createDirectories(data.resolve("assets"));
        exports = Files.createDirectories(data.resolve("exports"));
        db.transaction(() -> {
            for (String table : List.of("generation_jobs", "exports")) {
                db.execute("UPDATE " + table + " SET status='failed', error_message=?, finished_at=CURRENT_TIMESTAMP "
                        + "WHERE status='running'", "服务曾中断，请重新提交。");
            }
            return null;
        });
    }

    long createDeck(String title, String style, Long owner) throws Exception {
        return db.insert("INSERT INTO decks(title,style,owner_id) VALUES(?,?,?)", title, style, owner);
    }

    // 首页的项目列表：页数、封面（第一页采用的图片）和最近修改时间
    List<Map<String, Object>> decks(Collaboration.Client client) throws Exception {
        var rows = db.rows("""
                WITH client(id,local) AS (VALUES (?,?))
                SELECT d.id, d.title, d.created_at,
                    CASE WHEN d.owner_id IS NULL OR d.owner_id=client.id THEN 'owner' ELSE m.permission END AS access,
                    (SELECT COUNT(*) FROM slides s WHERE s.deck_id=d.id AND s.deleted_at IS NULL) AS slide_count,
                    (SELECT s.selected_node_id FROM slides s WHERE s.deck_id=d.id AND s.deleted_at IS NULL
                        ORDER BY s.position LIMIT 1) AS cover_node_id,
                    COALESCE((SELECT MAX(n.created_at) FROM image_node_details n JOIN slides s ON s.id=n.slide_id
                        WHERE s.deck_id=d.id), d.created_at) AS updated_at
                FROM decks d CROSS JOIN client LEFT JOIN deck_members m ON m.deck_id=d.id AND m.user_id=client.id
                WHERE d.deleted_at IS NULL AND (d.owner_id=client.id OR m.user_id IS NOT NULL
                    OR (client.local AND d.owner_id IS NULL))
                ORDER BY updated_at DESC, d.id DESC
                """, client.accountId(), client.local());
        for (var row : rows) {
            row.put("storage", new ProjectActions(this).storage(number(row, "id")));
        }
        return rows;
    }

    private void activeDeck(long id) throws SQLException {
        db.one("SELECT id FROM decks WHERE id=? AND deleted_at IS NULL", id);
    }

    Map<String, Object> deck(long id) throws Exception {
        return db.transaction(() -> Map.of(
                "deck", db.one("""
                        SELECT id,title,style,owner_id,created_at,deleted_at,purge_after,purged_at
                        FROM decks WHERE id=? AND deleted_at IS NULL
                        """, id),
                "slides", db.rows("""
                        SELECT s.*, s.requirements_revision AS board_id FROM slide_details s
                        WHERE deck_id=? AND deleted_at IS NULL ORDER BY position
                        """, id),
                "trash", db.rows("""
                        SELECT id,title FROM slides WHERE deck_id=? AND deleted_at IS NOT NULL AND purged_at IS NULL
                        ORDER BY deleted_at DESC,id DESC
                        """, id),
                "boards", db.rows("""
                        SELECT requirements_revision AS id, id AS slide_id, page_type, required_text,
                            content, local_style, 1 AS active
                        FROM slide_details WHERE deck_id=? AND deleted_at IS NULL ORDER BY position
                        """, id),
                "nodes", db.rows("""
                        SELECT n.*, n.job_id AS generation_job_id, j.source_node_id AS parent_id,
                            json_extract(COALESCE(j.requirements_snapshot_json, n.requirements_snapshot_json), '$.revision') AS board_id,
                            j.instruction, j.provider
                        FROM image_node_details n JOIN slides s ON s.id=n.slide_id
                        LEFT JOIN generation_job_details j ON j.id=n.job_id
                        WHERE s.deck_id=? AND s.deleted_at IS NULL AND n.deleted_at IS NULL AND n.cleared_at IS NULL
                        ORDER BY n.id
                        """, id),
                "jobs", db.rows("""
                        SELECT j.*, j.source_node_id AS parent_node_id
                        FROM generation_job_details j JOIN slides s ON s.id=j.slide_id
                        WHERE s.deck_id=? AND s.deleted_at IS NULL ORDER BY j.id DESC
                        """, id),
                "exports", db.rows("""
                        SELECT e.*, (SELECT COUNT(*) FROM export_items i WHERE i.export_id=e.id) AS slide_count
                        FROM exports e WHERE deck_id=? ORDER BY id DESC
                        """, id),
                "costs", costs(id)));
    }

    long addSlide(long deck, String title, Long after) throws Exception {
        return db.transaction(() -> {
            activeDeck(deck);
            long max = maxPosition(deck);
            long position = max + 1;
            if (after != null) {
                var anchor = activeSlide(after);
                if (number(anchor, "deck_id") != deck) {
                    throw new Problem(400, "插入位置不属于这套演示稿。");
                }
                position = number(anchor, "position") + 1;
                long offset = max + 1;
                db.execute("UPDATE slides SET position=position+? WHERE deck_id=? AND deleted_at IS NULL AND position>=?",
                        offset, deck, position);
                db.execute("UPDATE slides SET position=position-?+1 WHERE deck_id=? AND deleted_at IS NULL AND position>?",
                        offset, deck, max);
            }
            return insertSlide(deck, position, title, "内容", "", "", "");
        });
    }

    long insertSlide(long deck, long position, String title, String type, String text, String content, String style)
            throws SQLException {
        long id = db.insert("INSERT INTO slides(deck_id,position,title) VALUES(?,?,?)", deck, position, title);
        insertRequirements(id, 1, type, text, content, style);
        return id;
    }

    void insertRequirements(long slide, long revision, String type, String text, String content, String style)
            throws SQLException {
        db.execute("""
                INSERT INTO slide_requirements(slide_id,revision,page_type,required_text,content,local_style)
                VALUES(?,?,?,?,?,?)
                """, slide, revision, type, text, content, style);
    }

    boolean move(long slide, String direction) throws Exception {
        if (!List.of("up", "down").contains(direction)) {
            throw new Problem(400, "移动方向无效。");
        }
        return db.transaction(() -> {
            var current = activeSlide(slide);
            long deck = number(current, "deck_id");
            long position = number(current, "position");
            String order = "position < ? ORDER BY position DESC";
            if (direction.equals("down")) {
                order = "position > ? ORDER BY position ASC";
            }
            var neighbors = db.rows("SELECT id, position FROM slides WHERE deck_id=? AND deleted_at IS NULL AND "
                    + order + " LIMIT 1", deck, position);
            if (neighbors.isEmpty()) {
                return false;
            }
            var neighbor = neighbors.getFirst();
            db.execute("UPDATE slides SET position=? WHERE id=?", maxPosition(deck) + 1, slide);
            db.execute("UPDATE slides SET position=? WHERE id=?", position, number(neighbor, "id"));
            db.execute("UPDATE slides SET position=? WHERE id=?", number(neighbor, "position"), slide);
            return true;
        });
    }

    // 拖拽排序：把页面移到第 target 位（从 1 开始），其余页面依次顺延
    boolean moveTo(long slide, long target) throws Exception {
        return db.transaction(() -> {
            long deck = number(activeSlide(slide), "deck_id");
            var ids = new java.util.ArrayList<Long>();
            for (var row : db.rows("SELECT id FROM slides WHERE deck_id=? AND deleted_at IS NULL ORDER BY position", deck)) {
                ids.add(number(row, "id"));
            }
            if (target < 1 || target > ids.size()) {
                throw new Problem(400, "目标位置无效。");
            }
            if (ids.indexOf(slide) == target - 1) return false;
            ids.remove(Long.valueOf(slide));
            ids.add((int) target - 1, slide);
            // 先整体挪到现有位置之后，避免与唯一索引冲突
            long offset = maxPosition(deck);
            db.execute("UPDATE slides SET position=position+? WHERE deck_id=? AND deleted_at IS NULL", offset, deck);
            for (int index = 0; index < ids.size(); index++) {
                db.execute("UPDATE slides SET position=? WHERE id=?", index + 1, ids.get(index));
            }
            return true;
        });
    }

    private long maxPosition(long deck) throws SQLException {
        return number(db.one("SELECT COALESCE(MAX(position), 0) AS last FROM slides WHERE deck_id=? "
                + "AND deleted_at IS NULL", deck), "last");
    }

    Map<String, Object> activeSlide(long id) throws SQLException {
        return db.one("""
                SELECT s.*, d.owner_id FROM slides s JOIN decks d ON d.id=s.deck_id
                WHERE s.id=? AND s.deleted_at IS NULL AND d.deleted_at IS NULL
                """, id);
    }

    void select(long slide, Long node) throws Exception {
        select(slide, node, null);
    }

    void select(long slide, Long node, Long expected) throws Exception {
        db.transaction(() -> {
            long revision = expected != null ? expected : number(activeSlide(slide), "edit_revision");
            if (node != null) {
                db.one("""
                        SELECT id FROM image_node_details WHERE id=? AND slide_id=? AND deleted_at IS NULL AND cleared_at IS NULL
                        """, node, slide);
            }
            if (db.execute("UPDATE slides SET selected_node_id=? WHERE id=? AND edit_revision=? AND deleted_at IS NULL",
                    node, slide, revision) != 1) {
                throw new Problem(409, "页面已更新，请核对当前采用图后重试。");
            }
            return null;
        });
    }

    private Map<String, Object> requirements(long slide, Long expected) throws SQLException {
        var current = db.one("""
                SELECT s.*, d.style FROM slide_details s JOIN decks d ON d.id=s.deck_id
                WHERE s.id=? AND s.deleted_at IS NULL AND d.deleted_at IS NULL
                """, slide);
        if (expected != null && expected != number(current, "requirements_revision")) {
            throw new Problem(409, "页面要求已更新，请刷新后再试。");
        }
        return current;
    }

    long saveRequirements(long slide, long expected, String type, String text, String content, String style) throws Exception {
        if (!List.of("封面", "内容", "章节", "总结").contains(type)) {
            throw new Problem(400, "页面类型无效。");
        }
        return db.transaction(() -> {
            var current = requirements(slide, expected);
            if (type.equals(current.get("page_type")) && text.equals(current.get("required_text"))
                    && content.equals(current.get("content")) && style.equals(current.get("local_style"))) {
                return number(current, "requirements_revision");
            }
            long revision = expected + 1;
            // The deferred FK is checked after both the pointer and new requirements row are written.
            if (db.execute("UPDATE slides SET requirements_revision=? WHERE id=? AND requirements_revision=? AND deleted_at IS NULL",
                    revision, slide, expected) != 1) {
                throw new Problem(409, "页面要求已更新，请刷新后再试。");
            }
            insertRequirements(slide, revision, type, text, content, style);
            return revision;
        });
    }

    long upload(long slide, Long expected, byte[] bytes) throws Exception {
        return db.transaction(() -> {
            Images.Asset file = Images.save(assets, bytes);
            var current = requirements(slide, expected);
            return insertImageWithSnapshot(saveAsset(file), current);
        });
    }

    long addRestoredImage(long slide, long asset) throws SQLException {
        return insertImageWithSnapshot(asset, requirements(slide, null));
    }

    private long insertImageWithSnapshot(long asset, Map<String, Object> current) throws SQLException {
        return db.insert("INSERT INTO image_nodes(own_asset_id,requirements_id,project_style_at_upload) VALUES(?,?,?)",
                asset, current.get("requirements_id"), current.get("style"));
    }

    long enqueue(long slide, Long expected, Long parent, String instruction) throws Exception {
        return db.transaction(() -> {
            var current = requirements(slide, expected);
            String prompt = instruction;
            if (parent == null) {
                var lines = new java.util.ArrayList<String>();
                for (String field : List.of("required_text", "content", "style", "local_style")) {
                    String value = (String) current.get(field);
                    if (!value.isBlank()) {
                        String label = switch (field) {
                            case "required_text" -> "必须原样出现的文字";
                            case "content" -> "内容要求";
                            case "style" -> "项目风格";
                            default -> "本页风格";
                        };
                        lines.add(label + "：" + value);
                    }
                }
                if (!instruction.isBlank()) {
                    lines.add(instruction);
                }
                lines.add("页面类型：" + current.get("page_type"));
                prompt = String.join("\n", lines);
            } else {
                var source = db.one("""
                        SELECT COALESCE(j.requirements_snapshot_json, n.requirements_snapshot_json) AS snapshot
                        FROM image_node_details n LEFT JOIN generation_job_details j ON j.id=n.job_id
                        WHERE n.id=? AND n.slide_id=? AND n.deleted_at IS NULL AND n.cleared_at IS NULL
                        """, parent, slide);
                if (instruction.isBlank()) {
                    prompt = requirementChanges((String) source.get("snapshot"), current);
                    if (prompt.isEmpty()) {
                        throw new Problem(400, "请填写修改指令，或先修改页面要求。");
                    }
                }
            }
            return insertJob(number(current, "requirements_id"), parent, null, (String) current.get("style"), prompt);
        });
    }

    private static String requirementChanges(String snapshot, Map<String, Object> current) {
        var source = JsonParser.parseString(snapshot).getAsJsonObject();
        var changes = new java.util.ArrayList<String>();
        for (String field : List.of("page_type", "required_text", "content", "local_style")) {
            String original = source.get(field).getAsString();
            if (original.equals(current.get(field))) {
                continue;
            }
            String label = switch (field) {
                case "page_type" -> "页面类型";
                case "required_text" -> "必须出现的文字";
                case "content" -> "内容要求";
                default -> "本页风格";
            };
            changes.add(label + "由「" + original + "」改为「" + current.get(field) + "」。");
        }
        return String.join("\n", changes);
    }

    private long saveAsset(Images.Asset file) throws SQLException {
        db.execute("""
                INSERT INTO assets(sha256, storage_key, mime_type, width, height, byte_size)
                VALUES(?,?,?,?,?,?) ON CONFLICT(sha256) DO UPDATE SET purged_at=NULL, file_deleted_at=NULL
                """, file.hash(), file.key(), file.mime(), file.width(), file.height(), file.size());
        return number(db.one("SELECT id FROM assets WHERE sha256=?", file.hash()), "id");
    }

    List<Map<String, Object>> library(String query, String tag) throws SQLException {
        var values = new ArrayList<Object>();
        String filter = "";
        if (!query.isBlank()) {
            filter += " AND instr(lower(l.name), lower(?)) > 0";
            values.add(query);
        }
        if (!tag.isBlank()) {
            filter += " AND EXISTS (SELECT 1 FROM library_item_tags t WHERE t.library_item_id=l.id AND t.tag=?)";
            values.add(tag);
        }
        var rows = db.rows("""
                SELECT l.*, a.mime_type, a.width, a.height, a.byte_size,
                    (SELECT COUNT(*) FROM image_node_details n JOIN slides s ON s.id=n.slide_id
                        JOIN decks d ON d.id=s.deck_id WHERE n.library_item_id=l.id
                        AND s.deleted_at IS NULL AND d.deleted_at IS NULL
                        AND n.deleted_at IS NULL AND n.cleared_at IS NULL) AS usage_count
                FROM library_item_details l JOIN assets a ON a.id=l.asset_id WHERE l.deleted_at IS NULL
                """ + filter + " ORDER BY l.id DESC", values.toArray());
        for (var row : rows) {
            addTags(row);
        }
        return rows;
    }

    Map<String, Object> libraryItem(long id) throws SQLException {
        var row = db.one("""
                SELECT l.*, a.mime_type, a.width, a.height, a.byte_size,
                    (SELECT COUNT(*) FROM image_node_details n JOIN slides s ON s.id=n.slide_id
                        JOIN decks d ON d.id=s.deck_id WHERE n.library_item_id=l.id
                        AND s.deleted_at IS NULL AND d.deleted_at IS NULL
                        AND n.deleted_at IS NULL AND n.cleared_at IS NULL) AS usage_count
                FROM library_item_details l JOIN assets a ON a.id=l.asset_id
                WHERE l.id=? AND l.deleted_at IS NULL
                """, id);
        addTags(row);
        return row;
    }

    private static void addTags(Map<String, Object> row) {
        var tags = new ArrayList<String>();
        for (var tag : JsonParser.parseString((String) row.remove("tags_json")).getAsJsonArray()) {
            tags.add(tag.getAsString());
        }
        row.put("tags", tags);
    }

    long uploadLibrary(byte[] bytes, String name, List<String> tags) throws Exception {
        String title = libraryName(name);
        var cleanTags = libraryTags(tags);
        return db.transaction(() -> {
            Images.Asset file = Images.save(assets, bytes);
            long item = db.insert("INSERT INTO library_items(asset_id,name) VALUES(?,?)", saveAsset(file), title);
            insertLibraryTags(item, cleanTags);
            return item;
        });
    }

    void updateLibrary(long id, String name, List<String> tags) throws Exception {
        db.transaction(() -> {
            db.one("SELECT id FROM library_items WHERE id=? AND deleted_at IS NULL", id);
            if (name != null) {
                db.execute("UPDATE library_items SET name=? WHERE id=?", libraryName(name), id);
            }
            if (tags != null) {
                var cleanTags = libraryTags(tags);
                db.execute("DELETE FROM library_item_tags WHERE library_item_id=?", id);
                insertLibraryTags(id, cleanTags);
            }
            return null;
        });
    }

    private void insertLibraryTags(long item, List<String> tags) throws SQLException {
        for (int index = 0; index < tags.size(); index++) {
            db.execute("INSERT INTO library_item_tags(library_item_id,tag,position) VALUES(?,?,?)",
                    item, tags.get(index), index + 1);
        }
    }

    Map<String, Object> libraryAsset(long id) throws SQLException {
        return db.one("""
                SELECT a.* FROM assets a JOIN library_items l ON l.asset_id=a.id
                WHERE l.id=? AND l.deleted_at IS NULL
                """, id);
    }

    long useLibrary(long slide, long item, Long expected) throws Exception {
        return db.transaction(() -> {
            var current = requirements(slide, expected);
            db.one("SELECT id FROM library_items WHERE id=? AND deleted_at IS NULL", item);
            return db.insert("""
                    INSERT INTO image_nodes(library_item_id,requirements_id,project_style_at_upload) VALUES(?,?,?)
                    """, item, current.get("requirements_id"), current.get("style"));
        });
    }

    private static String libraryName(String name) {
        String result = name.strip();
        if (result.isEmpty() || result.length() > 100) {
            throw new Problem(400, "素材名称须在 1 到 100 个字符之间。");
        }
        return result;
    }

    private static List<String> libraryTags(List<String> tags) {
        if (tags.size() > 20) {
            throw new Problem(400, "每个素材最多设置 20 个标签。");
        }
        var result = new ArrayList<String>();
        for (String tag : tags) {
            String value = tag.strip();
            if (value.isEmpty() || value.length() > 40) {
                throw new Problem(400, "标签须在 1 到 40 个字符之间。");
            }
            if (!result.contains(value)) {
                result.add(value);
            }
        }
        return result;
    }

    long retry(long slide, Long jobId) throws Exception {
        return db.transaction(() -> {
            activeSlide(slide);
            if (jobId == null) {
                throw new Problem(400, "请选择要重试的任务。");
            }
            var job = job(jobId);
            if (number(job, "slide_id") != slide || !"failed".equals(job.get("status"))) {
                throw new Problem(404, "找不到本页的失败任务。");
            }
            if (job.get("source_node_id") != null) {
                visibleNodeAsset(((Number) job.get("source_node_id")).longValue());
            }
            return insertJob(null, null, jobId, null, null);
        });
    }

    private long insertJob(Long requirements, Long source, Long retryOf, String style, String instruction)
            throws SQLException {
        Images configured = images;
        String provider = configured.provider();
        String model = configured.model();
        return db.insert("""
                INSERT INTO generation_jobs(requirements_id,source_node_id,retry_of_job_id,project_style_at_submission,
                    instruction,provider,model,image_size,unit_price_cents,status)
                VALUES(?,?,?,?,?,?,?,?,?,'queued')
                """, requirements, source, retryOf, style, instruction, provider, model, configured.size(),
                unitPrice(provider, model));
    }

    private static Integer unitPrice(String provider, String model) {
        if (provider.equals("demo")) {
            return 0;
        }
        return switch (model) {
            case "gpt-image-2" -> 10;
            case "gpt-image-2.5-flare", "gpt-image-2.5-sunburst",
                    "gpt-image-2.6-flare", "gpt-image-2.6-sunburst" -> 20;
            default -> null;
        };
    }

    // The list view expands all retry trees. Point reads follow one chain by primary key.
    // The original job supplies the input; the requested attempt supplies its own execution data.
    static final String JOB_BY_ID = """
            WITH RECURSIVE chain(id, previous) AS (
                SELECT id, retry_of_job_id FROM generation_jobs WHERE id=?1
                UNION ALL
                SELECT p.id, p.retry_of_job_id FROM chain c JOIN generation_jobs p ON p.id=c.previous
            )
            SELECT j.id,r.slide_id,root.source_node_id,j.retry_of_job_id,root.instruction,j.provider,j.model,j.image_size,
                j.provider_task_id,j.unit_price_cents,'USD' AS currency,
                CASE WHEN j.unit_price_cents=0 OR j.status='succeeded' THEN j.unit_price_cents END AS estimated_cost_cents,
                CASE WHEN j.unit_price_cents IS NULL THEN 'unknown'
                     WHEN j.unit_price_cents=0 OR j.status='succeeded' THEN 'estimated' ELSE 'pending' END AS billing_status,
                j.status,j.error_message,j.created_at,j.started_at,j.finished_at,r.revision AS board_id,
                json_object('revision',r.revision,'page_type',r.page_type,'required_text',r.required_text,
                    'content',r.content,'local_style',r.local_style,'style',root.project_style_at_submission)
                    AS requirements_snapshot_json
            FROM generation_jobs j
            JOIN generation_jobs root ON root.id=(SELECT id FROM chain WHERE previous IS NULL)
            JOIN slide_requirements r ON r.id=root.requirements_id
            WHERE j.id=?1
            """;

    Map<String, Object> job(long id) throws SQLException {
        return db.one(JOB_BY_ID, id);
    }

    Map<String, Object> costs(long deck) throws SQLException {
        db.one("SELECT id FROM decks WHERE id=?", deck);
        return db.one("""
                SELECT 'USD' AS currency, COALESCE(SUM(j.estimated_cost_cents),0) AS estimated_cost_cents,
                    COUNT(*) AS job_count,
                    COUNT(CASE WHEN j.billing_status='pending' THEN 1 END) AS pending_job_count,
                    COUNT(CASE WHEN j.billing_status='unknown' THEN 1 END) AS unknown_job_count
                FROM generation_job_details j JOIN slides s ON s.id=j.slide_id WHERE s.deck_id=?
                """, deck);
    }

    Map<String, Object> claim(String table) throws Exception {
        return db.transaction(() -> {
            var queued = db.rows("SELECT * FROM " + table + " WHERE status='queued' ORDER BY id LIMIT 1");
            if (queued.isEmpty()) {
                return null;
            }
            var row = queued.getFirst();
            String started = "";
            if (table.equals("generation_jobs")) {
                started = ", started_at=CURRENT_TIMESTAMP";
            }
            long id = number(row, "id");
            db.execute("UPDATE " + table + " SET status='running'" + started + " WHERE id=?", id);
            return table.equals("generation_jobs") ? job(id) : row;
        });
    }

    void runGeneration(Map<String, Object> job) throws Exception {
        long jobId = number(job, "id");
        long slide = number(job, "slide_id");
        Object parent = job.get("source_node_id");
        try {
            activeSlide(slide);
            Path input = null;
            if (parent != null) {
                input = assets.resolve((String) nodeAsset(((Number) parent).longValue()).get("storage_key"));
            }
            String size = (String) job.get("image_size");
            if (size == null) {
                // Historical queued tasks used the configured size at execution time.
                size = images.size();
            }
            byte[] output = images.generate((String) job.get("provider"), (String) job.get("model"),
                    size, input, (String) job.get("instruction"), jobId,
                    task -> recordProviderTask(jobId, task));
            db.transaction(() -> {
                var file = Images.save(assets, output);
                // Keep completed results and their cost even if the page was deleted during the API call.
                db.insert("""
                        INSERT INTO image_nodes(own_asset_id,job_id) VALUES(?,?)
                        """, saveAsset(file), jobId);
                db.execute("""
                        UPDATE generation_jobs SET status='succeeded', finished_at=CURRENT_TIMESTAMP WHERE id=?
                        """, jobId);
                return null;
            });
        } catch (Exception failure) {
            fail("generation_jobs", jobId, failure);
        }
    }

    private void recordProviderTask(long jobId, String task) {
        try {
            db.execute("UPDATE generation_jobs SET provider_task_id=? WHERE id=?", task, jobId);
        } catch (SQLException failure) {
            throw new IllegalStateException("无法保存供应商任务号。", failure);
        }
    }

    Map<String, Object> nodeAsset(long node) throws SQLException {
        return db.one("SELECT a.* FROM assets a JOIN image_node_details n ON n.asset_id=a.id WHERE n.id=? AND n.cleared_at IS NULL AND a.purged_at IS NULL", node);
    }

    Map<String, Object> visibleNodeAsset(long node) throws SQLException {
        return db.one("""
                SELECT a.* FROM assets a JOIN image_node_details n ON n.asset_id=a.id
                JOIN slides s ON s.id=n.slide_id JOIN decks d ON d.id=s.deck_id
                WHERE n.id=? AND n.deleted_at IS NULL AND n.cleared_at IS NULL AND a.purged_at IS NULL
                    AND s.deleted_at IS NULL AND d.deleted_at IS NULL
                """, node);
    }

    long enqueueExport(long deck, String format) throws Exception {
        if (!List.of("pptx", "pdf").contains(format)) {
            throw new Problem(400, "请选择 PPTX 或 PDF。");
        }
        return db.transaction(() -> {
            activeDeck(deck);
            var slides = db.rows("SELECT selected_node_id FROM slides WHERE deck_id=? AND deleted_at IS NULL ORDER BY position", deck);
            if (slides.isEmpty() || slides.stream().anyMatch(slide -> slide.get("selected_node_id") == null)) {
                throw new Problem(409, "请先添加页面，并为每一页选用图片。");
            }
            long id = db.insert("INSERT INTO exports(deck_id, format, status) VALUES(?,?,'queued')", deck, format);
            int position = 1;
            for (var slide : slides) {
                db.execute("INSERT INTO export_items(export_id, position, node_id) VALUES(?,?,?)",
                        id, position, slide.get("selected_node_id"));
                position++;
            }
            return id;
        });
    }

    void runExport() throws Exception {
        var job = claim("exports");
        if (job == null) {
            return;
        }
        long id = number(job, "id");
        String format = (String) job.get("format");
        try {
            var rows = db.rows("""
                    SELECT a.* FROM export_items i JOIN image_node_details n ON i.node_id=n.id
                    JOIN assets a ON a.id=n.asset_id WHERE i.export_id=? ORDER BY i.position
                    """, id);
            ExportWriter.write(exportFile(id, format), format, assets, rows);
            db.execute("UPDATE exports SET status='succeeded', finished_at=CURRENT_TIMESTAMP WHERE id=?", id);
        } catch (Exception failure) {
            fail("exports", id, failure);
        }
    }

    Path exportFile(long id, String format) {
        return exports.resolve(id + "." + format);
    }

    private void fail(String table, long id, Exception failure) throws SQLException {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            message = failure.getClass().getSimpleName();
        }
        db.execute("UPDATE " + table + " SET status='failed', error_message=?, finished_at=CURRENT_TIMESTAMP WHERE id=?",
                message.substring(0, Math.min(400, message.length())), id);
    }
}
