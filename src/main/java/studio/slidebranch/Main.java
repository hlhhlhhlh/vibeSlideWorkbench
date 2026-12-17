package studio.slidebranch;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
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
import studio.slidebranch.shared.Environment;
import studio.slidebranch.shared.ImageFiles;
import static studio.slidebranch.Database.number;

public final class Main {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final Pattern TRASH_IMAGE_PATH = Pattern.compile("/api/trash/candidates/([1-9][0-9]*)/(image|thumbnail)");
    private static final Pattern TRASH_CONTENT_PATH = Pattern.compile("/api/trash/(deck|slide)/([1-9][0-9]*)/contents");
    private static final Pattern TRASH_CONTENT_IMAGE_PATH = Pattern.compile(
            "/api/trash/(deck|slide)/([1-9][0-9]*)/images/([1-9][0-9]*)/(image|thumbnail)");
    private static final Pattern CLOUD_GALLERY_ITEM = Pattern.compile("/api/cloud/gallery/([1-9][0-9]*)(/image|/thumbnail|/import)?");
    private static final Pattern CLOUD_SHARE_NODE = Pattern.compile("/api/cloud/nodes/([1-9][0-9]*)/share");
    private static final Pattern VERSION_PATH = Pattern.compile(
            "/api/decks/([1-9][0-9]*)/versions/([1-9][0-9]*)(/copy)?");
    private static final Pattern VERSION_IMAGE_PATH = Pattern.compile(
            "/api/decks/([1-9][0-9]*)/versions/([1-9][0-9]*)/images/([1-9][0-9]*)/(image|thumbnail)");
    private static final Pattern VERSION_PAGE_RESTORE_PATH = Pattern.compile(
            "/api/decks/([1-9][0-9]*)/versions/([1-9][0-9]*)/pages/([1-9][0-9]*)/restore");
    private final Studio studio;
    private final Collaboration collaboration;
    private final Invitations invitations;
    private final CloudWorkbench cloud;
    private final Trash trash;
    private final TrashCleanup trashCleanup;
    private final ProjectHistory history;
    private final ProjectTimeline timeline;
    private final ProjectPages pages;
    private final ProjectStatistics statistics;
    private final Executor requests;
    private URI shareAddress;
    private HttpServer sharingServer;

    private Main(Studio studio, Executor requests) throws IOException {
        this.studio = studio;
        this.requests = requests;
        invitations = new Invitations(studio.db);
        collaboration = new Collaboration(studio.db, invitations);
        statistics = new ProjectStatistics(studio.db, collaboration);
        cloud = new CloudWorkbench(collaboration);
        trashCleanup = new TrashCleanup(studio);
        var activity = new ProjectActivity(studio.db);
        timeline = new ProjectTimeline(studio.db, collaboration);
        pages = new ProjectPages(studio, collaboration, activity);
        trash = new Trash(studio, collaboration, trashCleanup, activity);
        history = new ProjectHistory(studio, collaboration, trashCleanup, activity);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        if (args.length == 1 && args[0].equals("--cloud")) {
            throw new IllegalArgumentException("请使用 java -jar slidebranch-cloud.jar 启动云端服务。");
        }
        Path dir = Files.createDirectories(Path.of(Environment.get("SLIDEBRANCH_DATA", "data")).toAbsolutePath());
        int port = Integer.parseInt(Environment.get("SLIDEBRANCH_PORT", "8080"));
        start(dir, port, NetworkBinding.fromEnvironment());
        if (args.length == 1 && args[0].equals("--exit-on-stdin-close")) {
            Thread.ofVirtual().start(() -> {
                try {
                    System.in.transferTo(OutputStream.nullOutputStream());
                } catch (IOException failure) {
                    System.err.println(failure.getMessage());
                } finally {
                    System.exit(0);
                }
            });
        }
    }

    static int start(Path dir, int port, NetworkBinding binding) throws Exception {
        var lockFile = FileChannel.open(dir.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        var lock = lockFile.tryLock();
        if (lock == null) {
            lockFile.close();
            throw new IllegalStateException("此数据目录已有运行中的应用。");
        }
        var db = new Database();
        var studio = new Studio(db, dir);
        var requests = Executors.newVirtualThreadPerTaskExecutor();
        var main = new Main(studio, requests);
        if (binding.isLan() && !main.cloud.supportsLanLogin()) {
            requests.shutdownNow();
            db.close();
            lock.release();
            lockFile.close();
            throw new IllegalStateException("局域网协作需要配置队友可以访问的云服务。");
        }
        var localBinding = NetworkBinding.loopback();
        var server = HttpServer.create(new InetSocketAddress(localBinding.address(), port), 32);
        main.attach(server, localBinding);
        if (binding.isLan()) {
            main.startSharingListener(binding, server.getAddress().getPort());
        }
        var workers = Executors.newScheduledThreadPool(2);
        var generations = new GenerationQueue(studio);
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
        String address = localBinding.url(server.getAddress().getPort()).toString();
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
            if (cloud.hotspot()) {
                var wifi = NetworkBinding.fromAddress(System.getenv("SLIDEBRANCH_HOTSPOT_ADDRESS"));
                return startSharingListener(wifi, Integer.parseInt(System.getenv("SLIDEBRANCH_PORT")));
            }
            return startSharingListener(NetworkBinding.automaticLan(), 0);
        } catch (IOException | IllegalArgumentException failure) {
            throw new Problem(409, "无法开启共享，请连接手机热点并重启工作台后重试。");
        }
    }

    private URI startSharingListener(NetworkBinding binding, int port) throws IOException {
        var listener = HttpServer.create(new InetSocketAddress(binding.address(), port), 32);
        attach(listener, binding);
        listener.start();
        sharingServer = listener;
        shareAddress = binding.url(listener.getAddress().getPort());
        return shareAddress;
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
            if (binding.isLan() && cloud.relayLogin(exchange)) return;
            if (!method.equals("GET") && !"1".equals(exchange.getRequestHeaders().getFirst("X-SlideBranch"))) {
                throw new Problem(403, "请求缺少应用标识。");
            }
            route(exchange, method, exchange.getRequestURI().getPath());
        } catch (Problem failure) {
            json(exchange, failure.status(), Map.of("error", failure.getMessage()));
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
        if (method.equals("GET") && path.equals("/api/services")) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            json(exchange, 200, Map.of("workbench", "online",
                    "database", studio.db.available() ? "online" : "offline", "cloud", cloud.health()));
            return;
        }
        if (path.startsWith("/api/cloud/")) {
            cloudRoute(exchange, method, path);
            return;
        }
        var user = workspaceClient(exchange);
        if (method.equals("POST") && path.equals("/api/invitations/accept")) {
            long deck = invitations.accept(user.requireAccount(), field(body(exchange), "token", 80));
            json(exchange, 200, Map.of("deck", deck));
            return;
        }
        if (path.equals("/api/trash") || path.startsWith("/api/trash/")) {
            trashRoute(exchange, method, path, user);
            return;
        }
        if (path.equals("/api/settings")) {
            settingsRoute(exchange, method, user);
            return;
        }
        if (restoreVersionPageRoute(exchange, method, path, user)
                || versionRoute(exchange, method, path, user) || collectionRoute(exchange, method, path, user)) {
            return;
        }
        resourceRoute(exchange, method, path, user);
    }

    private Collaboration.Client workspaceClient(HttpExchange exchange) {
        var client = cloud.client(exchange);
        if (!client.local()) {
            client.requireAccount();
        }
        return client;
    }

    private void cloudRoute(HttpExchange exchange, String method, String path) throws Exception {
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        if (method.equals("GET") && path.equals("/api/cloud/status")) {
            json(exchange, 200, cloud.status(exchange));
            return;
        }
        if (!cloud.configured()) {
            throw new Problem(404, "本机尚未配置云端服务。");
        }
        switch (method + " " + path) {
            case "POST /api/cloud/admin" -> json(exchange, 200, cloud.admin(exchange, body(exchange)));
            case "POST /api/cloud/login" -> json(exchange, 200, Map.of("url", cloud.beginLogin(exchange)));
            case "POST /api/cloud/logout" -> {
                json(exchange, 200, Map.of("ok", true, "cloud_revoked", cloud.logout(exchange)));
            }
            case "GET /api/cloud/callback" -> {
                var parameters = queryParameters(exchange);
                cloud.completeLogin(exchange, queryValue(parameters, "state", ""), queryValue(parameters, "code", ""));
                exchange.getResponseHeaders().set("Location", "/api/cloud/connected");
                exchange.sendResponseHeaders(303, -1);
            }
            case "GET /api/cloud/connected" -> {
                cloud.ensureSignedIn(exchange);
                byte[] page = """
                        <!doctype html>
                        <html lang="zh-CN">
                        <meta charset="utf-8">
                        <meta name="viewport" content="width=device-width, initial-scale=1">
                        <title>SlideBranch 云端登录</title>
                        <p>云端登录成功。请关闭此页，回到 SlideBranch 工作台。</p>
                        </html>
                        """.getBytes(StandardCharsets.UTF_8);
                bytes(exchange, 200, "text/html; charset=utf-8", page);
            }
            case "GET /api/cloud/gallery" -> {
                var parameters = queryParameters(exchange);
                String query = queryValue(parameters, "q", "");
                if (query.length() > 100) {
                    throw new Problem(400, "搜索内容须在 100 个字符以内。");
                }
                json(exchange, 200, cloud.gallery(exchange, query, queryValue(parameters, "before", ""), queryValue(parameters, "page", "1")));
            }
            case "POST /api/cloud/gallery/upload" -> {
                cloud.ensureSignedIn(exchange);
                var parameters = queryParameters(exchange);
                String name = queryValue(parameters, "name", "未命名素材");
                var tags = parameters.getOrDefault("tag", List.of());
                json(exchange, 201, cloud.upload(exchange, name, tags, read(exchange, ImageFiles.MAX_BYTES)));
            }
            default -> cloudItemRoute(exchange, method, path);
        }
    }

    private void cloudItemRoute(HttpExchange exchange, String method, String path) throws Exception {
        var galleryItem = CLOUD_GALLERY_ITEM.matcher(path);
        if (galleryItem.matches()) {
            long id = Long.parseLong(galleryItem.group(1));
            String action = galleryItem.group(2);
            if (method.equals("GET") && ("/image".equals(action) || "/thumbnail".equals(action))) {
                var image = cloud.galleryImage(exchange, id, action);
                bytes(exchange, 200, image.contentType(), image.body());
                return;
            }
            if (method.equals("POST") && "/import".equals(action)) {
                workspaceClient(exchange);
                var item = cloud.galleryItem(id);
                var image = cloud.galleryImage(exchange, id, "/image");
                created(exchange, studio.uploadLibrary(image.body(), field(item, "name", 100), tags(item)));
                return;
            }
            if (method.equals("DELETE") && action == null) {
                json(exchange, 200, cloud.delete(exchange, id));
                return;
            }
        }
        var node = CLOUD_SHARE_NODE.matcher(path);
        if (method.equals("POST") && node.matches()) {
            cloud.ensureSignedIn(exchange);
            var user = workspaceClient(exchange);
            long id = Long.parseLong(node.group(1));
            authorizeProject(user, "nodes", id, method, "share").require(Collaboration.Access.OWNER);
            var data = body(exchange);
            String name = field(data, "name", 100);
            List<String> labels = List.of();
            if (data.has("tags")) {
                labels = tags(data);
            }
            var asset = studio.visibleNodeAsset(id);
            Path file = studio.assets.resolve((String) asset.get("storage_key"));
            try (var input = Files.newInputStream(file)) {
                byte[] image = input.readNBytes(ImageFiles.MAX_BYTES + 1);
                if (image.length > ImageFiles.MAX_BYTES) {
                    throw new Problem(413, "图片超过共享图库大小限制。");
                }
                json(exchange, 201, cloud.upload(exchange, name, labels, image));
            }
            return;
        }
        throw new Problem(404, "地址不存在。");
    }

    private void settingsRoute(HttpExchange exchange, String method, Collaboration.Client user) throws Exception {
        if (!user.local()) {
            throw new Problem(403, "请在运行工作台的电脑上管理本机设置。");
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
                studio.settings.save(field(data, "model", 100), field(data, "size", 20), replacement, remove, concurrency);
                studio.images = studio.settings.images();
                json(exchange, 200, Map.of("provider", studio.images.provider(), "model", studio.images.model()));
            }
            return;
        }
        throw new Problem(404, "地址不存在。");
    }

    private void trashRoute(HttpExchange exchange, String method, String path, Collaboration.Client user) throws Exception {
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

    private void changeTrashedImage(HttpExchange exchange, String path, Collaboration.Client user) throws Exception {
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

    private void readTrash(HttpExchange exchange, String path, Collaboration.Client user) throws Exception {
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
            bytes(exchange, 200, "image/png", ImageFiles.thumbnail(source));
            return;
        }
        file(exchange, source, (String) asset.get("mime_type"));
    }

    private boolean restoreVersionPageRoute(HttpExchange exchange, String method, String path, Collaboration.Client user)
            throws Exception {
        var restore = VERSION_PAGE_RESTORE_PATH.matcher(path);
        if (!restore.matches()) {
            return false;
        }
        if (!method.equals("POST")) {
            throw new Problem(404, "地址不存在。");
        }
        Long expected = optionalId(body(exchange), "edit_revision");
        if (expected == null) {
            throw new Problem(400, "请刷新对比后再恢复页面。");
        }
        boolean changed = history.restorePage(user, Long.parseLong(restore.group(1)), Long.parseLong(restore.group(2)),
                Long.parseLong(restore.group(3)), expected);
        json(exchange, 200, Map.of("changed", changed));
        return true;
    }

    private boolean versionRoute(HttpExchange exchange, String method, String path, Collaboration.Client user)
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

    private void versionAction(HttpExchange exchange, String method, Collaboration.Client user, long deck, long id,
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
                Long other = null;
                if (!value.isEmpty()) {
                    other = Long.valueOf(value);
                }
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

    private boolean collectionRoute(HttpExchange exchange, String method, String path, Collaboration.Client user)
            throws Exception {
        if (method.equals("GET") && path.equals("/api/decks/import-template-xlsx")) {
            attachment(exchange, ProjectWorkbook.MIME_TYPE, "slidebranch-template.xlsx", ProjectWorkbook.template());
            return true;
        }
        if (method.equals("POST") && path.equals("/api/decks/import-xlsx")) {
            var input = ProjectWorkbook.read(read(exchange, ProjectWorkbook.MAX_BYTES));
            created(exchange, new ProjectActions(studio).importDeck(input, user.newProjectOwner()));
            return true;
        }
        if (method.equals("POST") && path.equals("/api/decks/import-pptx")) {
            if (!user.local() || !exchange.getLocalAddress().getAddress().isLoopbackAddress()) {
                throw new Problem(403, "请在安装了 Microsoft PowerPoint 的 Windows 电脑上打开本机工作台导入 PPTX。");
            }
            String title = queryValue(queryParameters(exchange), "title", "").strip();
            if (title.isBlank()) {
                title = "未命名演示稿";
            }
            if (title.codePointCount(0, title.length()) > 100) {
                throw new Problem(400, "演示稿标题不能超过 100 字符。");
            }
            byte[] pptx = read(exchange, PowerPointImport.MAX_BYTES);
            created(exchange, PowerPointImport.importDeck(new ProjectActions(studio), user.newProjectOwner(), title, pptx));
            return true;
        }
        if (method.equals("POST") && path.equals("/api/decks/import")) {
            var input = JsonParser.parseString(new String(read(exchange, 8 * 1024 * 1024), StandardCharsets.UTF_8));
            if (!input.isJsonObject()) {
                throw new Problem(400, "文稿须为 JSON 对象。");
            }
            created(exchange, new ProjectActions(studio).importDeck(input.getAsJsonObject(), user.newProjectOwner()));
            return true;
        }
        if (path.equals("/api/decks")) {
            if (method.equals("GET")) {
                json(exchange, 200, Map.of("decks", studio.decks(user),
                        "provider", studio.images.provider(), "model", studio.images.model()));
                return true;
            }
            if (method.equals("POST")) {
                String title = field(body(exchange), "title", 100);
                created(exchange, studio.createDeck(title, "", user.newProjectOwner()));
                return true;
            }
        }
        if (method.equals("GET") && path.equals("/api/library")) {
            var parameters = queryParameters(exchange);
            String query = queryValue(parameters, "q", "");
            String tag = queryValue(parameters, "tag", "");
            if (query.length() > 100 || tag.length() > 40) {
                throw new Problem(400, "筛选条件过长。");
            }
            json(exchange, 200, Map.of("items", studio.library(query, tag)));
            return true;
        }
        if (method.equals("POST") && path.equals("/api/library/upload")) {
            var parameters = queryParameters(exchange);
            String name = queryValue(parameters, "name", "未命名素材");
            var tags = parameters.getOrDefault("tag", List.of());
            created(exchange, studio.uploadLibrary(read(exchange, ImageFiles.MAX_BYTES), name, tags));
            return true;
        }
        return false;
    }

    private void resourceRoute(HttpExchange exchange, String method, String path, Collaboration.Client user)
            throws Exception {
        String[] parts = path.split("/");
        if (parts.length < 4 || parts.length > 5 || !parts[1].equals("api") || !parts[3].matches("[1-9][0-9]*")) {
            throw new Problem(404, "地址不存在。");
        }
        long id = Long.parseLong(parts[3]);
        String resource = parts[2];
        String action = "";
        if (parts.length == 5) {
            action = parts[4];
        }
        if (resource.equals("library")) {
            libraryItemRoute(exchange, method, id, action, user);
            return;
        }
        if (resource.equals("jobs") && method.equals("GET") && action.isEmpty()) {
            // Resolve the retry chain once, then authorize its source slide in the same snapshot.
            var job = studio.db.transaction(() -> {
                var details = studio.job(id);
                authorizeProject(user, "slides", number(details, "slide_id"), "GET", "");
                return details;
            });
            json(exchange, 200, job);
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

    private void libraryItemRoute(HttpExchange exchange, String method, long id, String action,
            Collaboration.Client user) throws Exception {
        if (!user.local() && action.isEmpty() && (method.equals("PATCH") || method.equals("DELETE"))) {
            throw new Problem(403, "请在项目主机上编辑或移除工作区素材。");
        }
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
                studio.updateLibrary(id, name, tags);
                json(exchange, 200, studio.libraryItem(id));
                return;
            }
            if (method.equals("DELETE")) {
                trashCleanup.deleteLibraryItem(id);
                json(exchange, 200, Map.of("ok", true));
                return;
            }
        }
        throw new Problem(404, "地址不存在。");
    }

    private void deckRoute(HttpExchange exchange, String method, long id, String action, Collaboration.Access access,
            Collaboration.Client user) throws Exception {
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
        if (method.equals("GET") && (action.equals("statistics") || action.equals("statistics-docx")
                || action.equals("statistics-jobs"))) {
            var values = queryParameters(exchange);
            var range = ProjectStatistics.Range.parse(queryValue(values, "from", ""), queryValue(values, "until", ""));
            if (action.equals("statistics-jobs")) {
                json(exchange, 200, statistics.jobs(user, id, range, queryValue(values, "slide", ""),
                        queryValue(values, "before", "")));
                return;
            }
            var report = statistics.load(user, id, range);
            if (action.equals("statistics-docx")) {
                attachment(exchange, ProjectStatistics.WORD_MIME_TYPE, "project-" + id + "-statistics.docx",
                        ProjectStatistics.word(report));
            } else {
                json(exchange, 200, report);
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

    private void invitationRoute(HttpExchange exchange, String method, long id, Collaboration.Access access,
            Collaboration.Client user) throws Exception {
        user.requireAccount();
        access.require(Collaboration.Access.OWNER);
        switch (method) {
            case "GET" -> json(exchange, 200, invitations.status(id));
            case "POST" -> {
                if (!cloud.supportsLanLogin()) {
                    throw new Problem(409, "生成邀请链接需要配置队友可以访问的云服务。");
                }
                String permission = field(body(exchange), "permission", 10);
                if (!List.of("editor", "viewer").contains(permission)) {
                    throw new Problem(400, "请选择有效的邀请权限。");
                }
                json(exchange, 201, invitations.issue(user, id, permission, enableSharing()));
            }
            case "DELETE" -> {
                invitations.revoke(id);
                json(exchange, 200, Map.of("ok", true));
            }
            default -> throw new Problem(405, "不支持此操作。");
        }
    }

    private void memberRoute(HttpExchange exchange, String method, long id, Collaboration.Access access,
            Collaboration.Client user) throws Exception {
        user.requireAccount();
        access.require(Collaboration.Access.OWNER);
        if (method.equals("GET")) {
            json(exchange, 200, Map.of("members", collaboration.members(id)));
            return;
        }
        if (method.equals("POST")) {
            var data = body(exchange);
            collaboration.changeMember(user, id, field(data, "email", 254), field(data, "permission", 10));
            json(exchange, 200, Map.of("ok", true));
            return;
        }
        throw new Problem(404, "地址不存在。");
    }

    private void readDeck(HttpExchange exchange, long id, String action, Collaboration.Access access) throws Exception {
        switch (action) {
            case "" -> {
                var deck = new LinkedHashMap<>(studio.deck(id));
                deck.put("access", access.nameForApi());
                json(exchange, 200, deck);
            }
            case "costs" -> json(exchange, 200, studio.costs(id));
            case "workbook" -> attachment(exchange, ProjectWorkbook.MIME_TYPE, "project-" + id + ".xlsx",
                    ProjectWorkbook.export(studio.db, id));
            default -> throw new Problem(404, "地址不存在。");
        }
    }

    private void readProjectResource(HttpExchange exchange, String resource, long id) throws Exception {
        switch (resource) {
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

    private void postDeckAction(HttpExchange exchange, long id, String action, Collaboration.Client user) throws Exception {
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

    private Collaboration.Access authorizeProject(Collaboration.Client user, String resource, long id, String method, String action)
            throws SQLException {
        Long deck = switch (resource) {
            case "decks" -> id;
            case "slides" -> number(studio.db.one("SELECT deck_id FROM slides WHERE id=?", id), "deck_id");
            case "nodes" -> number(studio.db.one("""
                    SELECT s.deck_id FROM image_node_details n JOIN slides s ON s.id=n.slide_id WHERE n.id=?
                    """, id), "deck_id");
            case "exports" -> number(studio.db.one("SELECT deck_id FROM exports WHERE id=?", id), "deck_id");
            default -> null;
        };
        if (deck == null) {
            throw new Problem(404, "地址不存在。");
        }
        var access = collaboration.projectAccess(user, deck);
        studio.db.one("SELECT id FROM decks WHERE id=? AND deleted_at IS NULL", deck);
        if (!method.equals("GET")) {
            boolean ownerOnly = resource.equals("decks")
                    && (method.equals("DELETE") || action.equals("members"));
            if (ownerOnly) {
                access.require(Collaboration.Access.OWNER);
            } else {
                access.require(Collaboration.Access.EDITOR);
            }
        }
        return access;
    }

    private void slideAction(HttpExchange exchange, long id, String action, Collaboration.Client user) throws Exception {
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
                String direction = null;
                if (position == null) {
                    direction = field(data, "direction", 10);
                }
                pages.move(user, id, position, direction);
                json(exchange, 200, Map.of("ok", true));
            }
            case "select" -> {
                Long node = optionalId(data, "node");
                if (node == null && (!data.has("node") || !data.get("node").isJsonNull())) {
                    throw new Problem(400, "请选择图片。");
                }
                pages.select(user, id, node, optionalId(data, "edit_revision"));
                json(exchange, 200, Map.of("ok", true));
            }
            case "rename" -> {
                pages.rename(user, id, field(data, "title", 100), optionalId(data, "edit_revision"));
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
        created(exchange, studio.upload(id, revision, read(exchange, ImageFiles.MAX_BYTES)));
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

    private static void attachment(HttpExchange exchange, String type, String name, byte[] data) throws IOException {
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=" + name);
        bytes(exchange, 200, type, data);
    }

    private static void file(HttpExchange exchange, Path path, String type) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new Problem(404, "文件不存在。");
        }
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, Files.size(path));
        Files.copy(path, exchange.getResponseBody());
    }

    // Only these two public illustrations are loaded, once per server process.
    private static final java.util.Map<String, byte[]> artwork = new java.util.HashMap<>();

    private static synchronized byte[] illustration(String path) throws IOException {
        byte[] cached = artwork.get(path);
        if (cached != null) return cached;
        try (var encoded = Main.class.getResourceAsStream("/web" + path + ".b64")) {
            if (encoded == null) throw new Problem(404, "资源不存在。");
            byte[] png = java.util.Base64.getMimeDecoder().decode(encoded.readAllBytes());
            artwork.put(path, png);
            return png;
        }
    }

    private static void staticFile(HttpExchange exchange, String path) throws IOException {
        if (path.equals("/sunlit-studio.png") || path.equals("/journeys.png") || path.equals("/story-charms.png")) {
            exchange.getResponseHeaders().set("Cache-Control", "private, max-age=3600");
            bytes(exchange, 200, "image/png", illustration(path));
            return;
        }
        String resource = path;
        String type = switch (path) {
            case "/import-example.json" -> "application/json";
            case "/" -> "text/html";
            case "/app.css", "/cloud.css" -> "text/css";
            case "/app.js", "/starry.js", "/theme.js", "/collaboration.js", "/trash.js", "/trash-preview.js",
                    "/trash-candidate.js", "/cloud.js", "/history.js", "/history-compare.js",
                    "/history-diff.js", "/statistics.js" -> "text/javascript";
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
