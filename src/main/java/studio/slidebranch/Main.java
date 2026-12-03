package studio.slidebranch;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.sql.SQLException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import static studio.slidebranch.Database.number;

public final class Main {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final Pattern TRASH_IMAGE_PATH = Pattern.compile("/api/trash/candidates/([1-9][0-9]*)/(image|thumbnail)");
    private static final Pattern TRASH_CONTENT_PATH = Pattern.compile("/api/trash/(deck|slide)/([1-9][0-9]*)/contents");
    private static final Pattern TRASH_CONTENT_IMAGE_PATH = Pattern.compile(
            "/api/trash/(deck|slide)/([1-9][0-9]*)/images/([1-9][0-9]*)/(image|thumbnail)");
    private static final Pattern VERSION_PATH = Pattern.compile(
            "/api/decks/([1-9][0-9]*)/versions/([1-9][0-9]*)(/copy)?");
    private static final Pattern VERSION_IMAGE_PATH = Pattern.compile(
            "/api/decks/([1-9][0-9]*)/versions/([1-9][0-9]*)/images/([1-9][0-9]*)/(image|thumbnail)");
    private static final Pattern VERSION_PAGE_RESTORE_PATH = Pattern.compile(
            "/api/decks/([1-9][0-9]*)/versions/([1-9][0-9]*)/pages/([1-9][0-9]*)/restore");
    private static final Pattern LAYOUT_IMAGE_PATH = Pattern.compile(
            "/api/slides/([1-9][0-9]*)/layout-images/([1-9][0-9]*)");
    private static final Pattern VERSION_LAYOUT_IMAGE_PATH = Pattern.compile(
            "/api/decks/([1-9][0-9]*)/versions/([1-9][0-9]*)/pages/([1-9][0-9]*)/layout-images/([1-9][0-9]*)");
    private static final Pattern MASTER_IMAGE_PATH = Pattern.compile(
            "/api/decks/([1-9][0-9]*)(?:/versions/([1-9][0-9]*))?/master-images/([1-9][0-9]*)");
    private final Studio studio;
    private final Accounts accounts;
    private final Invitations invitations;
    private final Trash trash;
    private final TrashCleanup trashCleanup;
    private final ProjectHistory history;
    private final ProjectTimeline timeline;
    private final ProjectPages pages;
    private final PageLayouts layouts;
    private final LayoutGeneration layoutGeneration;
    private final DeckMasters masters;
    private final Executor requests;
    private URI shareAddress;
    private HttpServer sharingServer;

    private Main(Studio studio, Executor requests) {
        this.studio = studio;
        this.requests = requests;
        invitations = new Invitations(studio.db);
        accounts = new Accounts(studio.db, invitations);
        trashCleanup = new TrashCleanup(studio);
        var activity = new ProjectActivity(studio.db);
        timeline = new ProjectTimeline(studio.db, accounts);
        pages = new ProjectPages(studio, accounts, activity);
        layouts = new PageLayouts(studio, accounts);
        layoutGeneration = new LayoutGeneration(studio, accounts, layouts);
        masters = new DeckMasters(studio, accounts, layouts);
        trash = new Trash(studio, accounts, trashCleanup, activity);
        history = new ProjectHistory(studio, accounts, trashCleanup, activity);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        Path dir = Files.createDirectories(Path.of(Images.environment("SLIDEBRANCH_DATA", "data")).toAbsolutePath());
        int port = Integer.parseInt(Images.environment("SLIDEBRANCH_PORT", "8080"));
        start(dir, port, NetworkBinding.fromEnvironment());
    }

    static int start(Path dir, int port, NetworkBinding binding) throws Exception {
        var lockFile = FileChannel.open(dir.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        var lock = lockFile.tryLock();
        if (lock == null) {
            lockFile.close();
            throw new IllegalStateException("此数据目录已有运行中的应用。");
        }
        var db = new Database(dir.resolve("slidebranch.db"));
        var studio = new Studio(db, dir);
        var requests = Executors.newVirtualThreadPerTaskExecutor();
        var main = new Main(studio, requests);
        if (binding.isLan() && !main.accounts.enabled()) {
            requests.shutdownNow();
            db.close();
            lock.release();
            lockFile.close();
            throw new IllegalStateException("请先用本机模式注册首个账号，再启动局域网协作。");
        }
        var server = HttpServer.create(new InetSocketAddress(binding.address(), port), 32);
        var workers = Executors.newScheduledThreadPool(2);
        var generations = new GenerationQueue(studio);
        if (binding.isLan()) {
            main.shareAddress = binding.url(server.getAddress().getPort());
        }
        main.attach(server, binding);
        workers.scheduleWithFixedDelay(() -> run(generations::dispatch), 0, 350, TimeUnit.MILLISECONDS);
        workers.scheduleWithFixedDelay(() -> run(studio::runExport), 0, 350, TimeUnit.MILLISECONDS);
        workers.scheduleWithFixedDelay(() -> run(main.trashCleanup::sweep), 0, 1, TimeUnit.DAYS);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(0);
            main.stopSharing();
            workers.shutdownNow();
            requests.shutdownNow();
            run(() -> {
                generations.close();
                db.close();
                lock.release();
                lockFile.close();
            });
        }));
        server.start();
        String address = binding.url(server.getAddress().getPort()).toString();
        System.out.println("SlideBranch " + address.substring(0, address.length() - 1)
                + " [" + studio.images.provider() + "]");
        return server.getAddress().getPort();
    }

    @FunctionalInterface
    private interface Task {
        void run() throws Exception;
    }

    private static void run(Task task) {
        try {
            task.run();
        } catch (Exception failure) {
            failure.printStackTrace(System.err);
        }
    }

    private void attach(HttpServer server, NetworkBinding binding) {
        server.createContext("/", exchange -> handle(exchange, binding));
        server.setExecutor(requests);
    }

    private synchronized URI enableSharing() {
        if (shareAddress != null) {
            return shareAddress;
        }
        try {
            var binding = NetworkBinding.automaticLan();
            var listener = HttpServer.create(new InetSocketAddress(binding.address(), 0), 32);
            attach(listener, binding);
            listener.start();
            sharingServer = listener;
            shareAddress = binding.url(listener.getAddress().getPort());
            return shareAddress;
        } catch (IOException failure) {
            throw new Problem(409, "无法开启局域网共享。请确认主机已连接 Wi-Fi 或以太网。");
        }
    }

    private synchronized void stopSharing() {
        if (sharingServer != null) {
            sharingServer.stop(0);
        }
    }

    private void handle(HttpExchange exchange, NetworkBinding binding) throws IOException {
        try {
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'self'; style-src 'self' https://fonts.googleapis.com; "
                            + "font-src https://fonts.gstatic.com; img-src 'self' data:; "
                            + "object-src 'none'; frame-ancestors 'none'; base-uri 'none'");
            String method = exchange.getRequestMethod();
            if (!binding.permits(exchange)) {
                throw new Problem(403, "请使用工作台显示的访问地址。局域网模式仅接受同一子网的连接。");
            }
            if (!method.equals("GET") && !"1".equals(exchange.getRequestHeaders().getFirst("X-SlideBranch"))) {
                throw new Problem(403, "请求缺少应用标识。");
            }
            route(exchange, method, exchange.getRequestURI().getPath());
        } catch (Problem failure) {
            json(exchange, failure.status, Map.of("error", failure.getMessage()));
        } catch (IllegalArgumentException | JsonParseException failure) {
            json(exchange, 400, Map.of("error", "请求数据无效。"));
        } catch (Exception failure) {
            failure.printStackTrace(System.err);
            if (exchange.getResponseCode() == -1) {
                json(exchange, 500, Map.of("error", "操作失败，请查看服务器日志。"));
            }
        } finally {
            exchange.close();
        }
    }

    private void route(HttpExchange exchange, String method, String path) throws Exception {
        if (method.equals("GET") && !path.startsWith("/api/")) {
            staticFile(exchange, path);
            return;
        }
        if (path.equals("/api/account") || path.startsWith("/api/account/")) {
            accountRoute(exchange, method, path);
            return;
        }
        var user = accounts.requireSessionIfEnabled(exchange);
        if (path.equals("/api/trash") || path.startsWith("/api/trash/")) {
            trashRoute(exchange, method, path, user);
            return;
        }
        if (path.equals("/api/settings")) {
            settingsRoute(exchange, method, user);
            return;
        }
        if (layoutImageRoute(exchange, method, path, user) || restoreVersionPageRoute(exchange, method, path, user)
                || versionRoute(exchange, method, path, user) || collectionRoute(exchange, method, path, user)) {
            return;
        }
        resourceRoute(exchange, method, path, user);
    }

    private void settingsRoute(HttpExchange exchange, String method, Accounts.User user) throws Exception {
        if (user != null && !user.workspaceAdmin()) {
            throw new Problem(403, "只有工作区管理员可以管理本机设置。");
        }
        if (method.equals("GET")) {
            json(exchange, 200, studio.settings.view());
            return;
        }
        if (method.equals("POST")) {
            var data = body(exchange);
            String replacement = optionalText(data, "key");
            boolean remove = data.has("removeKey") && data.get("removeKey").getAsBoolean();
            synchronized (studio.settings) {
                int concurrency = studio.settings.generationConcurrency();
                if (data.has("generationConcurrency")) {
                    var value = data.get("generationConcurrency");
                    if (!value.isJsonPrimitive() || !value.getAsString().matches("[0-9]+")) {
                        throw new Problem(400, "并发任务数须为非负整数，0 表示不限。");
                    }
                    concurrency = Integer.parseInt(value.getAsString());
                }
                studio.settings.save(field(data, "model", 100), field(data, "size", 20), replacement, remove, concurrency,
                        layoutModelUpdate(data));
                studio.images = studio.settings.images();
                json(exchange, 200, Map.of("provider", studio.images.provider(), "model", studio.images.model()));
            }
            return;
        }
        throw new Problem(404, "地址不存在。");
    }

    private static LocalSettings.LayoutUpdate layoutModelUpdate(JsonObject data) {
        if (!data.has("layoutBase")) return null;
        boolean remove = data.has("removeLayoutKey") && booleanField(data, "removeLayoutKey");
        String base = optionalText(data, "layoutBase");
        if (base.length() > 500) throw new Problem(400, "组件生成的接口地址过长。");
        String key = data.has("layoutKey") ? optionalText(data, "layoutKey") : "";
        return new LocalSettings.LayoutUpdate(base, optionalText(data, "layoutModel"), key, remove);
    }

    private void trashRoute(HttpExchange exchange, String method, String path, Accounts.User user) throws Exception {
        if (method.equals("GET")) {
            readTrash(exchange, path, user);
            return;
        }
        if (!method.equals("POST")) {
            throw new Problem(404, "地址不存在。");
        }
        switch (path) {
            case "/api/trash/restore" -> {
                var item = trashItem(body(exchange));
                trash.restore(user, item.kind(), item.id());
                json(exchange, 200, Map.of("ok", true));
            }
            case "/api/trash/restore-batch" -> {
                int restored = trash.restoreBatch(user, trashItems(body(exchange)));
                json(exchange, 200, Map.of("restored", restored));
            }
            case "/api/trash/delete-batch" -> {
                int deleted = trash.deleteBatch(user, trashItems(body(exchange)));
                run(trashCleanup::removePendingFiles);
                json(exchange, 200, Map.of("deleted", deleted));
            }
            case "/api/trash/candidate/restore-to", "/api/trash/candidate/delete" -> changeTrashedImage(exchange, path, user);
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private void changeTrashedImage(HttpExchange exchange, String path, Accounts.User user) throws Exception {
        var data = body(exchange);
        var root = trashItem(data);
        Long node = optionalId(data, "node");
        if (node == null) {
            throw new Problem(400, "请选择候选图。");
        }
        switch (path) {
            case "/api/trash/candidate/restore-to" -> {
                Long target = optionalId(data, "slide");
                if (target == null) {
                    throw new Problem(400, "请选择目标页面。");
                }
                json(exchange, 200, Map.of("id", trash.restoreImageTo(user, root, node, target)));
            }
            case "/api/trash/candidate/delete" -> {
                trash.deleteImageInScope(user, root, node);
                run(trashCleanup::removePendingFiles);
                json(exchange, 200, Map.of("ok", true));
            }
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private void readTrash(HttpExchange exchange, String path, Accounts.User user) throws Exception {
        if (path.equals("/api/trash")) {
            json(exchange, 200, trash.list(user));
            return;
        }
        if (path.equals("/api/trash/destinations")) {
            json(exchange, 200, Map.of("pages", trash.destinations(user)));
            return;
        }
        var candidate = TRASH_IMAGE_PATH.matcher(path);
        if (candidate.matches()) {
            var asset = trash.candidateAsset(user, Long.parseLong(candidate.group(1)));
            imageResponse(exchange, asset, candidate.group(2).equals("thumbnail"));
            return;
        }
        var contents = TRASH_CONTENT_PATH.matcher(path);
        if (contents.matches()) {
            json(exchange, 200, trash.contents(user, contents.group(1), Long.parseLong(contents.group(2))));
            return;
        }
        var image = TRASH_CONTENT_IMAGE_PATH.matcher(path);
        if (image.matches()) {
            var asset = trash.contentAsset(user, image.group(1), Long.parseLong(image.group(2)),
                    Long.parseLong(image.group(3)));
            imageResponse(exchange, asset, image.group(4).equals("thumbnail"));
            return;
        }
        throw new Problem(404, "地址不存在。");
    }

    private static Trash.Item trashItem(JsonObject data) {
        Long id = optionalId(data, "id");
        if (id == null) {
            throw new Problem(400, "请选择回收站记录。");
        }
        return new Trash.Item(field(data, "kind", 12), id);
    }

    private static List<Trash.Item> trashItems(JsonObject data) {
        var items = data.get("items");
        if (items == null || !items.isJsonArray() || items.getAsJsonArray().isEmpty()) {
            throw new Problem(400, "请选择回收站记录。");
        }
        var unique = new LinkedHashSet<Trash.Item>();
        for (var item : items.getAsJsonArray()) {
            if (!item.isJsonObject()) {
                throw new Problem(400, "回收站记录无效。");
            }
            unique.add(trashItem(item.getAsJsonObject()));
        }
        return List.copyOf(unique);
    }

    private void imageResponse(HttpExchange exchange, Map<String, Object> asset, boolean thumbnail) throws IOException {
        Path source = studio.assets.resolve((String) asset.get("storage_key"));
        if (thumbnail) {
            bytes(exchange, 200, "image/png", Images.thumbnail(source));
            return;
        }
        file(exchange, source, (String) asset.get("mime_type"));
    }

    private boolean layoutImageRoute(HttpExchange exchange, String method, String path, Accounts.User user)
            throws Exception {
        if (!method.equals("GET")) return false;
        var master = MASTER_IMAGE_PATH.matcher(path);
        if (master.matches()) {
            Long version = master.group(2) == null ? null : Long.valueOf(master.group(2));
            var image = masters.image(user, Long.parseLong(master.group(1)), version, Long.parseLong(master.group(3)));
            imageResponse(exchange, image, false);
            return true;
        }
        var live = LAYOUT_IMAGE_PATH.matcher(path);
        if (live.matches()) {
            imageResponse(exchange, layouts.image(user, Long.parseLong(live.group(1)), Long.parseLong(live.group(2))), false);
            return true;
        }
        var saved = VERSION_LAYOUT_IMAGE_PATH.matcher(path);
        if (!saved.matches()) return false;
        var image = layouts.versionImage(user, Long.parseLong(saved.group(1)), Long.parseLong(saved.group(2)),
                Long.parseLong(saved.group(3)), Long.parseLong(saved.group(4)));
        imageResponse(exchange, image, false);
        return true;
    }

    private boolean restoreVersionPageRoute(HttpExchange exchange, String method, String path, Accounts.User user)
            throws Exception {
        var restore = VERSION_PAGE_RESTORE_PATH.matcher(path);
        if (!restore.matches()) return false;
        if (!method.equals("POST")) throw new Problem(404, "地址不存在。");
        Long expected = optionalId(body(exchange), "edit_revision");
        if (expected == null) throw new Problem(400, "请刷新对比后再恢复页面。");
        boolean changed = history.restorePage(user, Long.parseLong(restore.group(1)), Long.parseLong(restore.group(2)),
                Long.parseLong(restore.group(3)), expected);
        json(exchange, 200, Map.of("changed", changed));
        return true;
    }

    private boolean versionRoute(HttpExchange exchange, String method, String path, Accounts.User user)
            throws Exception {
        var version = VERSION_PATH.matcher(path);
        if (version.matches()) {
            versionAction(exchange, method, user, Long.parseLong(version.group(1)), Long.parseLong(version.group(2)),
                    version.group(3) != null);
            return true;
        }
        var image = VERSION_IMAGE_PATH.matcher(path);
        if (!image.matches()) {
            return false;
        }
        if (!method.equals("GET")) {
            throw new Problem(404, "地址不存在。");
        }
        var asset = history.image(user, Long.parseLong(image.group(1)), Long.parseLong(image.group(2)),
                Long.parseLong(image.group(3)));
        imageResponse(exchange, asset, image.group(4).equals("thumbnail"));
        return true;
    }

    private void versionAction(HttpExchange exchange, String method, Accounts.User user, long deck, long id,
            boolean copying) throws Exception {
        if (copying) {
            if (!method.equals("POST")) {
                throw new Problem(404, "地址不存在。");
            }
            created(exchange, history.copy(user, deck, id, field(body(exchange), "title", 100)));
            return;
        }
        switch (method) {
            case "GET" -> {
                String value = queryValue(queryParameters(exchange), "compare", "");
                if (!value.isEmpty() && !value.matches("[1-9][0-9]*")) {
                    throw new Problem(400, "对比版本无效。");
                }
                Long other = value.isEmpty() ? null : Long.valueOf(value);
                json(exchange, 200, history.detail(user, deck, id, other));
            }
            case "DELETE" -> {
                history.delete(user, deck, id);
                run(trashCleanup::removePendingFiles);
                json(exchange, 200, Map.of("ok", true));
            }
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private boolean collectionRoute(HttpExchange exchange, String method, String path, Accounts.User user)
            throws Exception {
        if (method.equals("POST") && path.equals("/api/decks/import")) {
            var input = JsonParser.parseString(new String(read(exchange, 8 * 1024 * 1024), StandardCharsets.UTF_8));
            if (!input.isJsonObject()) {
                throw new Problem(400, "文稿须为 JSON 对象。");
            }
            created(exchange, new ProjectActions(studio).importDeck(input.getAsJsonObject(), Accounts.id(user)));
            return true;
        }
        if (path.equals("/api/decks")) {
            if (method.equals("GET")) {
                json(exchange, 200, Map.of("decks", studio.decks(Accounts.id(user)),
                        "provider", studio.images.provider(), "model", studio.images.model()));
                return true;
            }
            if (method.equals("POST")) {
                String title = field(body(exchange), "title", 100);
                created(exchange, studio.createDeck(title, "", Accounts.id(user)));
                return true;
            }
        }
        return libraryCollection(exchange, method, path);
    }

    private boolean libraryCollection(HttpExchange exchange, String method, String path) throws Exception {
        if (method.equals("GET") && path.equals("/api/library/categories")) {
            json(exchange, 200, Map.of("categories", studio.libraryCategories()));
            return true;
        }
        if (method.equals("GET") && path.equals("/api/library")) {
            var parameters = queryParameters(exchange);
            String query = queryValue(parameters, "q", "");
            String tag = queryValue(parameters, "tag", "");
            String category = queryValue(parameters, "category", "");
            if (query.length() > 100 || tag.length() > 40) {
                throw new Problem(400, "筛选条件过长。");
            }
            if (!category.equals("uncategorized") && !category.isEmpty()) {
                materialCategoryId(category);
            }
            json(exchange, 200, Map.of("items", studio.library(query, tag, category),
                    "categories", studio.libraryCategories()));
            return true;
        }
        if (method.equals("POST") && path.equals("/api/library/upload")) {
            var parameters = queryParameters(exchange);
            String name = queryValue(parameters, "name", "未命名素材");
            var tags = parameters.getOrDefault("tag", List.of());
            String categoryId = queryValue(parameters, "category_id", "");
            String categoryName = parameters.containsKey("category_name") ? queryValue(parameters, "category_name", "") : null;
            var category = new Studio.MaterialCategory(categoryId.isEmpty() ? null : materialCategoryId(categoryId), categoryName);
            created(exchange, studio.uploadLibrary(read(exchange, Images.MAX_BYTES), name, tags, category));
            return true;
        }
        return false;
    }

    private static long materialCategoryId(String id) {
        if (!id.matches("[1-9][0-9]*")) {
            throw new Problem(400, "素材分类无效。");
        }
        return Long.parseLong(id);
    }

    private static Studio.MaterialCategory materialCategory(JsonObject data) {
        if (!data.has("category_id") && !data.has("category_name")) return null;
        return new Studio.MaterialCategory(optionalId(data, "category_id"),
                data.has("category_name") ? field(data, "category_name", 60) : null);
    }

    private void resourceRoute(HttpExchange exchange, String method, String path, Accounts.User user)
            throws Exception {
        String[] parts = path.split("/");
        if (parts.length < 4 || parts.length > 5 || !parts[1].equals("api")) {
            throw new Problem(404, "地址不存在。");
        }
        long id = Long.parseLong(parts[3]);
        String resource = parts[2];
        String action = "";
        if (parts.length == 5) {
            action = parts[4];
        }
        if (resource.equals("library")) {
            libraryItemRoute(exchange, method, id, action);
            return;
        }
        if (method.equals("POST") && action.equals("save-material")
                && (resource.equals("slides") || resource.equals("nodes"))) {
            saveProjectMaterial(exchange, user, resource, id);
            return;
        }

        var access = authorizeProject(user, resource, id, method, action);
        if (resource.equals("decks")) {
            deckRoute(exchange, method, id, action, access, user);
            return;
        }
        if (method.equals("GET") && action.isEmpty()) {
            readProjectResource(exchange, resource, id);
            return;
        }
        if (method.equals("GET") && resource.equals("nodes") && action.equals("thumbnail")) {
            imageResponse(exchange, studio.visibleNodeAsset(id), true);
            return;
        }
        if (resource.equals("nodes") && method.equals("DELETE") && action.isEmpty()) {
            trash.deleteCandidate(user, id);
            json(exchange, 200, Map.of("ok", true));
            return;
        }
        if (resource.equals("slides")) {
            if (method.equals("POST") && action.equals("generate-layout")) {
                var data = body(exchange);
                Long revision = optionalId(data, "edit_revision");
                if (revision == null) throw new Problem(400, "请刷新后再生成页面。");
                boolean replace = data.has("replace") && booleanField(data, "replace");
                long updated = layoutGeneration.generate(user, id, revision, replace);
                json(exchange, 200, Map.of("edit_revision", updated));
                return;
            }
            if (method.equals("POST") && action.equals("rendered-master")) {
                var query = queryParameters(exchange);
                var target = new DeckMasters.RenderTarget(queryId(query, "revision"), queryId(query, "master"), queryId(query, "page"));
                created(exchange, masters.adoptRender(user, id, target, read(exchange, Images.MAX_BYTES)));
                return;
            }
            if (action.equals("layout")) {
                pageLayoutRoute(exchange, method, user, id);
                return;
            }
            if (method.equals("POST") && action.equals("restore")) {
                trash.restore(user, "slide", id);
                json(exchange, 200, Map.of("ok", true));
                return;
            }
            if (method.equals("POST")) {
                studio.activeSlide(id);
                slideAction(exchange, id, action, user);
                return;
            }
            if (method.equals("DELETE") && action.isEmpty()) {
                trash.deleteSlide(user, id);
                json(exchange, 200, Map.of("ok", true));
                return;
            }
        }
        throw new Problem(404, "地址不存在。");
    }

    private void pageLayoutRoute(HttpExchange exchange, String method, Accounts.User user, long slide) throws Exception {
        switch (method) {
            case "GET" -> json(exchange, 200, layouts.read(user, slide));
            case "POST" -> {
                var data = body(exchange);
                Long revision = optionalId(data, "edit_revision");
                if (revision == null) throw new Problem(400, "请重新打开页面布局后保存。");
                Boolean enabled = data.has("use_master") ? booleanField(data, "use_master") : null;
                long updated = layouts.save(user, slide, revision, data.get("layers"), enabled);
                json(exchange, 200, Map.of("edit_revision", updated));
            }
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private static boolean booleanField(JsonObject data, String key) {
        var value = data.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new Problem(400, "布尔设置无效。");
        }
        return value.getAsBoolean();
    }

    private static long queryId(Map<String, List<String>> query, String field) {
        String value = queryValue(query, field, "");
        if (!value.matches("[1-9][0-9]*")) throw new Problem(400, "请刷新后再生成页面。");
        return Long.parseLong(value);
    }

    private void saveProjectMaterial(HttpExchange exchange, Accounts.User user, String resource, long id)
            throws Exception {
        var data = body(exchange);
        String name = field(data, "name", 100);
        var labels = data.has("tags") ? tags(data) : List.<String>of();
        long item = studio.db.transaction(() -> {
            authorizeProject(user, resource, id, "POST", "save-material");
            return studio.saveProjectImage(id, resource.equals("slides"), optionalId(data, "node"),
                    name, labels, materialCategory(data));
        });
        created(exchange, item);
    }

    private void libraryItemRoute(HttpExchange exchange, String method, long id, String action) throws Exception {
        if (method.equals("GET") && action.equals("image")) {
            var asset = studio.libraryAsset(id);
            file(exchange, studio.assets.resolve((String) asset.get("storage_key")), (String) asset.get("mime_type"));
            return;
        }
        if (action.isEmpty()) {
            if (method.equals("GET")) {
                json(exchange, 200, studio.libraryItem(id));
                return;
            }
            if (method.equals("PATCH")) {
                var data = body(exchange);
                String name = null;
                List<String> tags = null;
                if (data.has("name")) {
                    name = field(data, "name", 100);
                }
                if (data.has("tags")) {
                    tags = tags(data);
                }
                studio.updateLibrary(id, name, tags, materialCategory(data));
                json(exchange, 200, studio.libraryItem(id));
                return;
            }
            if (method.equals("DELETE")) {
                studio.deleteLibrary(id);
                json(exchange, 200, Map.of("ok", true));
                return;
            }
        }
        throw new Problem(404, "地址不存在。");
    }

    private void deckRoute(HttpExchange exchange, String method, long id, String action, Accounts.Access access,
            Accounts.User user) throws Exception {
        if (action.equals("master-layout")) {
            masterLayoutRoute(exchange, method, user, id);
            return;
        }
        if (action.equals("master-enable") && method.equals("POST")) {
            json(exchange, 200, Map.of("count", masters.enableAll(user, id)));
            return;
        }
        if (action.equals("invitation")) {
            invitationRoute(exchange, method, id, access, user);
            return;
        }
        if (action.equals("members")) {
            memberRoute(exchange, method, id, access, user);
            return;
        }
        if (action.equals("versions")) {
            switch (method) {
                case "GET" -> json(exchange, 200, Map.of("versions", history.list(user, id)));
                case "POST" -> created(exchange, history.save(user, id, field(body(exchange), "name", 100)));
                default -> throw new Problem(404, "地址不存在。");
            }
            return;
        }
        if (action.equals("timeline") && method.equals("GET")) {
            var values = queryParameters(exchange);
            var filter = ProjectTimeline.Filter.parse(queryValue(values, "editor", ""), queryValue(values, "from", ""),
                    queryValue(values, "until", ""), queryValue(values, "before", ""));
            json(exchange, 200, timeline.list(user, id, filter));
            return;
        }
        switch (method) {
            case "GET" -> readDeck(exchange, id, action, access);
            case "POST" -> postDeckAction(exchange, id, action, user);
            case "DELETE" -> {
                if (!action.isEmpty()) {
                    throw new Problem(404, "地址不存在。");
                }
                trash.deleteDeck(user, id);
                json(exchange, 200, Map.of("ok", true));
            }
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private void masterLayoutRoute(HttpExchange exchange, String method, Accounts.User user, long deck) throws Exception {
        switch (method) {
            case "GET" -> json(exchange, 200, masters.read(user, deck));
            case "POST" -> {
                var data = body(exchange);
                Long revision = optionalId(data, "edit_revision");
                if (revision == null) throw new Problem(400, "请重新打开母版后保存。");
                json(exchange, 200, Map.of("edit_revision", masters.save(user, deck, revision, data.get("layers"))));
            }
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private void invitationRoute(HttpExchange exchange, String method, long id, Accounts.Access access,
            Accounts.User user) throws Exception {
        if (user == null) {
            throw new Problem(401, "请先登录以邀请成员。");
        }
        access.require(Accounts.Access.OWNER);
        switch (method) {
            case "GET" -> json(exchange, 200, invitations.status(id));
            case "POST" -> {
                String permission = field(body(exchange), "permission", 10);
                if (!List.of("editor", "viewer").contains(permission)) {
                    throw new Problem(400, "请选择有效的邀请权限。");
                }
                json(exchange, 201, invitations.issue(id, permission, enableSharing()));
            }
            case "DELETE" -> {
                invitations.revoke(id);
                json(exchange, 200, Map.of("ok", true));
            }
            default -> throw new Problem(405, "不支持此操作。");
        }
    }

    private void memberRoute(HttpExchange exchange, String method, long id, Accounts.Access access,
            Accounts.User user) throws Exception {
        if (user == null) {
            throw new Problem(403, "请先注册账号以启用共享。");
        }
        access.require(Accounts.Access.OWNER);
        if (method.equals("GET")) {
            json(exchange, 200, Map.of("members", accounts.members(id)));
            return;
        }
        if (method.equals("POST")) {
            var data = body(exchange);
            accounts.changeMember(user, id, field(data, "username", 32), field(data, "permission", 10));
            json(exchange, 200, Map.of("ok", true));
            return;
        }
        throw new Problem(404, "地址不存在。");
    }

    private void readDeck(HttpExchange exchange, long id, String action, Accounts.Access access) throws Exception {
        switch (action) {
            case "" -> {
                var deck = new LinkedHashMap<>(studio.deck(id));
                deck.put("access", access.nameForApi());
                json(exchange, 200, deck);
            }
            case "costs" -> json(exchange, 200, studio.costs(id));
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private void readProjectResource(HttpExchange exchange, String resource, long id) throws Exception {
        switch (resource) {
            case "jobs" -> json(exchange, 200, studio.job(id));
            case "nodes" -> {
                var asset = studio.visibleNodeAsset(id);
                file(exchange, studio.assets.resolve((String) asset.get("storage_key")), (String) asset.get("mime_type"));
            }
            case "exports" -> {
                var export = studio.db.one("SELECT * FROM exports WHERE id=? AND status='succeeded'", id);
                String format = (String) export.get("format");
                String type = "application/pdf";
                if (format.equals("pptx")) {
                    type = "application/vnd.openxmlformats-officedocument.presentationml.presentation";
                }
                exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"deck-" + id + "." + format + "\"");
                file(exchange, studio.exportFile(id, format), type);
            }
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private void postDeckAction(HttpExchange exchange, long id, String action, Accounts.User user) throws Exception {
        JsonObject data = body(exchange);
        switch (action) {
            case "discard-candidates" -> json(exchange, 200, Map.of("moved", trash.discardCandidates(user, id)));
            case "generate" -> json(exchange, 201, Map.of("jobs", new ProjectActions(studio).generateDeck(id, count(data))));
            case "style" -> {
                if (studio.db.execute("UPDATE decks SET style=? WHERE id=?", optionalText(data, "style"), id) == 0) {
                    throw new Problem(404, "演示稿不存在。");
                }
                json(exchange, 200, Map.of("ok", true));
            }
            case "slides" -> {
                String title = "";
                if (data.has("title")) {
                    title = field(data, "title", 100);
                }
                created(exchange, pages.add(user, id, title, optionalId(data, "after")));
            }
            case "exports" -> created(exchange, studio.enqueueExport(id, field(data, "format", 10)));
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private Accounts.Access authorizeProject(Accounts.User user, String resource, long id, String method, String action)
            throws SQLException {
        Long deck = switch (resource) {
            case "decks" -> id;
            case "slides" -> number(studio.db.one("SELECT deck_id FROM slides WHERE id=?", id), "deck_id");
            case "nodes" -> number(studio.db.one("""
                    SELECT s.deck_id FROM image_nodes n JOIN slides s ON s.id=n.slide_id WHERE n.id=?
                    """, id), "deck_id");
            case "jobs" -> number(studio.db.one("""
                    SELECT s.deck_id FROM generation_jobs j JOIN slides s ON s.id=j.slide_id WHERE j.id=?
                    """, id), "deck_id");
            case "exports" -> number(studio.db.one("SELECT deck_id FROM exports WHERE id=?", id), "deck_id");
            default -> null;
        };
        if (deck == null) {
            throw new Problem(404, "地址不存在。");
        }
        var access = accounts.projectAccess(user, deck);
        studio.db.one("SELECT id FROM decks WHERE id=? AND deleted_at IS NULL", deck);
        if (!method.equals("GET")) {
            boolean ownerOnly = resource.equals("decks")
                    && (method.equals("DELETE") || action.equals("members"));
            access.require(ownerOnly ? Accounts.Access.OWNER : Accounts.Access.EDITOR);
        }
        return access;
    }

    private void accountRoute(HttpExchange exchange, String method, String path) throws Exception {
        if (method.equals("GET") && path.equals("/api/account")) {
            var result = new LinkedHashMap<String, Object>();
            result.put("enabled", accounts.enabled());
            result.put("user", accounts.current(exchange));
            result.put("minimumPasswordLength", Accounts.MIN_PASSWORD_LENGTH);
            json(exchange, 200, result);
            return;
        }
        if (!method.equals("POST")) {
            throw new Problem(404, "地址不存在。");
        }
        if (path.equals("/api/account/accept-invitation")) {
            var user = accounts.requireSessionIfEnabled(exchange);
            long deck = invitations.accept(user, field(body(exchange), "token", 80));
            json(exchange, 200, Map.of("deck", deck));
            return;
        }
        if (path.equals("/api/account/logout")) {
            accounts.endSession(exchange);
            json(exchange, 200, Map.of("ok", true));
            return;
        }
        boolean register = path.equals("/api/account/register");
        if (!register && !path.equals("/api/account/login")) {
            throw new Problem(404, "地址不存在。");
        }
        var data = body(exchange);
        String username = field(data, "username", 32);
        var input = data.get("password");
        if (input == null || !input.isJsonPrimitive() || !input.getAsJsonPrimitive().isString()
                || input.getAsString().length() > 128) {
            throw new Problem(400, "请填写有效密码。");
        }
        String password = input.getAsString();
        var user = register ? accounts.register(username, password) : accounts.login(exchange, username, password);
        accounts.startSession(exchange, user);
        json(exchange, register ? 201 : 200, user);
    }

    private void slideAction(HttpExchange exchange, long id, String action, Accounts.User user) throws Exception {
        if (action.equals("upload")) {
            uploadSlide(exchange, id);
            return;
        }
        JsonObject data = body(exchange);
        switch (action) {
            case "generate" -> {
                String instruction = "";
                if (data.has("instruction")) {
                    instruction = optionalText(data, "instruction");
                }
                var jobs = new ProjectActions(studio).generate(id, expectedRevision(data), optionalId(data, "parent"), instruction, count(data));
                json(exchange, 201, Map.of("id", jobs.getFirst(), "jobs", jobs));
            }
            case "retry" -> created(exchange, studio.retry(id, optionalId(data,"job")));
            case "board", "requirements" -> {
                long revision = pages.saveRequirements(user, id, expectedRevision(data), field(data, "page_type", 20),
                        optionalText(data, "required_text"), optionalText(data, "content"), optionalText(data, "local_style"));
                json(exchange, 201, Map.of("id", revision, "revision", revision));
            }
            case "library" -> {
                Long item = optionalId(data, "item");
                if (item == null) {
                    throw new Problem(400, "请选择素材。");
                }
                created(exchange, studio.useLibrary(id, item, expectedRevision(data)));
            }
            case "move" -> {
                Long position = optionalId(data, "position");
                pages.move(user, id, position, position == null ? field(data, "direction", 10) : null);
                json(exchange, 200, Map.of("ok", true));
            }
            case "select" -> {
                Long node = optionalId(data, "node");
                if (node == null && (!data.has("node") || !data.get("node").isJsonNull())) {
                    throw new Problem(400, "请选择图片。");
                }
                pages.select(user, id, node);
                json(exchange, 200, Map.of("ok", true));
            }
            case "rename" -> {
                pages.rename(user, id, field(data, "title", 100));
                json(exchange, 200, Map.of("ok", true));
            }
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private void uploadSlide(HttpExchange exchange, long id) throws Exception {
        String revisionHeader = exchange.getRequestHeaders().getFirst("X-Requirements-Revision");
        if (revisionHeader == null) {
            revisionHeader = exchange.getRequestHeaders().getFirst("X-Board-Id");
        }
        Long revision = null;
        if (revisionHeader != null) {
            if (!revisionHeader.matches("[1-9][0-9]*")) {
                throw new Problem(400, "页面要求版本无效。");
            }
            revision = Long.valueOf(revisionHeader);
        }
        created(exchange, studio.upload(id, revision, read(exchange, Images.MAX_BYTES)));
    }

    private static int count(JsonObject data) {
        if (!data.has("count")) {
            return 1;
        }
        Long count = optionalId(data, "count");
        if (count == null || count > 16) {
            throw new Problem(400, "候选数量须为 1 到 16。");
        }
        return count.intValue();
    }

    private static Long expectedRevision(JsonObject data) {
        Long revision = optionalId(data, "revision");
        Long board = optionalId(data, "board");
        if (revision != null && board != null && !revision.equals(board)) {
            throw new Problem(400, "页面要求版本不一致。");
        }
        if (revision != null) {
            return revision;
        }
        return board;
    }

    private static List<String> tags(JsonObject data) {
        if (!data.get("tags").isJsonArray()) {
            throw new Problem(400, "标签须为字符串列表。");
        }
        var result = new ArrayList<String>();
        for (var tag : data.getAsJsonArray("tags")) {
            if (!tag.isJsonPrimitive() || !tag.getAsJsonPrimitive().isString()) {
                throw new Problem(400, "标签须为字符串列表。");
            }
            result.add(tag.getAsString());
        }
        return result;
    }

    private static Map<String, List<String>> queryParameters(HttpExchange exchange) {
        var result = new LinkedHashMap<String, List<String>>();
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null) {
            return result;
        }
        if (query.length() > 8192) {
            throw new Problem(400, "查询参数过长。");
        }
        for (String parameter : query.split("&")) {
            String[] pair = parameter.split("=", 2);
            String name = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
            String value = "";
            if (pair.length == 2) {
                value = URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
            }
            result.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
        }
        return result;
    }

    private static String queryValue(Map<String, List<String>> parameters, String name, String fallback) {
        var values = parameters.get(name);
        if (values == null) {
            return fallback;
        }
        return values.getFirst().strip();
    }

    private static Long optionalId(JsonObject data, String field) {
        var value = data.get(field);
        if (value == null || value.isJsonNull()) {
            return null;
        }
        if (!value.isJsonPrimitive() || !value.getAsString().matches("[1-9][0-9]*")) {
            throw new IllegalArgumentException("Invalid ID");
        }
        return Long.parseLong(value.getAsString());
    }

    private static String optionalText(JsonObject data, String name) {
        var value = data.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().length() > 4000) {
            throw new Problem(400,"文本须在 4000 个字符以内。");
        }
        return value.getAsString().strip();
    }

    private static String field(JsonObject data, String name, int max) {
        var value = data.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new Problem(400, "请填写必填文本。");
        }
        String text = value.getAsString().strip();
        if (text.isEmpty() || text.length() > max) {
            throw new Problem(400, "文本长度须在 1 到 " + max + " 个字符之间。");
        }
        return text;
    }

    private static JsonObject body(HttpExchange exchange) throws IOException {
        var value = JsonParser.parseString(new String(read(exchange, 64 * 1024), StandardCharsets.UTF_8));
        if (!value.isJsonObject()) {
            throw new Problem(400, "请输入 JSON 对象。");
        }
        return value.getAsJsonObject();
    }

    private static byte[] read(HttpExchange exchange, int limit) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(limit + 1);
        if (bytes.length > limit) {
            throw new Problem(413, "请求超过大小限制。");
        }
        return bytes;
    }

    private static void created(HttpExchange exchange, long id) throws IOException {
        json(exchange, 201, Map.of("id", id));
    }

    private static void json(HttpExchange exchange, int status, Object value) throws IOException {
        bytes(exchange, status, "application/json; charset=utf-8", JSON.toJson(value).getBytes(StandardCharsets.UTF_8));
    }

    private static void bytes(HttpExchange exchange, int status, String type, byte[] data) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, data.length);
        exchange.getResponseBody().write(data);
    }

    private static void file(HttpExchange exchange, Path path, String type) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new Problem(404, "文件不存在。");
        }
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, Files.size(path));
        Files.copy(path, exchange.getResponseBody());
    }

    private static void staticFile(HttpExchange exchange, String path) throws IOException {
        String resource = path;
        String type = switch (path) {
            case "/import-example.json" -> "application/json";
            case "/" -> "text/html";
            case "/app.css", "/page-layout.css" -> "text/css";
            case "/app.js", "/theme.js", "/accounts.js", "/trash.js", "/trash-preview.js",
                    "/trash-candidate.js", "/history.js", "/history-compare.js", "/history-diff.js",
                    "/library.js", "/layout-render.js", "/layout-editing.js", "/page-layout.js",
                    "/layout-shapes.js", "/deck-master.js", "/layout-generation.js" -> "text/javascript";
            default -> throw new Problem(404, "地址不存在。");
        };
        if (path.equals("/")) {
            resource = "/index.html";
        }
        try (var stream = Main.class.getResourceAsStream("/web" + resource)) {
            if (stream == null) {
                throw new Problem(404, "资源不存在。");
            }
            bytes(exchange, 200, type + "; charset=utf-8", stream.readAllBytes());
        }
    }
}
