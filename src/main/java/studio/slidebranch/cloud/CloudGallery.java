package studio.slidebranch.cloud;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.sun.net.httpserver.HttpExchange;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import studio.slidebranch.shared.ImageFiles;
import studio.slidebranch.Problem;

final class CloudGallery {
    private static final String GALLERY_ROUTE = "/api/gallery";
    private static final int PAGE_SIZE = 48;
    private static final int MAX_DIMENSION = 8000;
    private static final int MAX_PIXELS = 12_000_000;
    private static final long ACCOUNT_QUOTA = 500L * 1024 * 1024;
    private static final long GALLERY_QUOTA = 2L * 1024 * 1024 * 1024;
    private static final Gson JSON = new Gson();
    private static final Pattern ITEM_PATH = Pattern.compile("/api/gallery/([1-9][0-9]{0,18})(?:/(image|thumbnail))?");
    private static final Pattern MANAGED_FILE = Pattern.compile("[0-9a-f-]{36}(?:\\.png|\\.jpeg|-preview\\.png)");
    private static final String SELECT_IMAGES = """
            SELECT id, user_id, name, tags_json, format, storage_id, width, height, byte_size, created_at
            FROM images
            """;
    private final Path files;
    private final String databaseUrl;
    private final CloudAuth auth;
    private final Semaphore uploads = new Semaphore(2);

    private record Item(long id, String name, List<String> tags, int width, int height,
                        @SerializedName("byte_size") long byteSize,
                        @SerializedName("created_at") String createdAt,
                        @SerializedName("can_delete") boolean canDelete) {}

    private record Page(List<Item> items, @SerializedName("next_before") Long nextBefore) {}

    private record ImageData(BufferedImage pixels, String format) {}

    private record UploadFields(String name, List<String> tags) {}

    private record StoredImage(Item item, String storageId, String format) {
        String filename() {
            return storageId + "." + format;
        }

        String thumbnailName() {
            return storageId + "-preview.png";
        }
    }

    CloudGallery(Path data, CloudAuth auth) throws IOException, SQLException {
        this.auth = auth;
        Path directory = Files.createDirectories(data.resolve("gallery"));
        files = Files.createDirectories(directory.resolve("images"));
        databaseUrl = "jdbc:sqlite:" + directory.resolve("gallery.db");
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS images (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        user_id INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        tags_json TEXT NOT NULL,
                        format TEXT NOT NULL CHECK (format IN ('png', 'jpeg')),
                        storage_id TEXT NOT NULL UNIQUE,
                        width INTEGER NOT NULL,
                        height INTEGER NOT NULL,
                        byte_size INTEGER NOT NULL,
                        thumbnail_bytes INTEGER NOT NULL,
                        created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
                    )
                    """);
        }
        cleanUnreferencedFiles();
    }

    void handle(HttpExchange exchange, String method, String path) throws Exception {
        if (method.equals("GET")) {
            switch (path) {
                case "/" -> {
                    pageAsset(exchange, "index.html", "text/html; charset=utf-8");
                    return;
                }
                case "/cloud-gallery.js" -> {
                    pageAsset(exchange, "gallery.js", "text/javascript; charset=utf-8");
                    return;
                }
                case "/cloud-gallery.css" -> {
                    pageAsset(exchange, "gallery.css", "text/css; charset=utf-8");
                    return;
                }
                case GALLERY_ROUTE -> {
                    CloudMain.json(exchange, 200, list(exchange));
                    return;
                }
                default -> {
                }
            }
        }
        if (method.equals("POST") && path.equals(GALLERY_ROUTE + "/upload")) {
            CloudMain.json(exchange, 201, Map.of("id", upload(exchange)));
            return;
        }
        var match = ITEM_PATH.matcher(path);
        if (!match.matches()) {
            throw new Problem(404, "地址不存在。");
        }
        long id = parseId(match.group(1));
        String variant = match.group(2);
        if (method.equals("GET") && variant != null) {
            image(exchange, id, variant.equals("thumbnail"));
            return;
        }
        if (method.equals("GET")) {
            CloudMain.json(exchange, 200, item(id, auth.current(exchange)).item());
            return;
        }
        if (method.equals("DELETE") && variant == null) {
            remove(id, auth.requireUser(exchange));
            CloudMain.json(exchange, 200, Map.of("ok", true));
            return;
        }
        throw new Problem(405, "不支持此操作。");
    }

    private static void pageAsset(HttpExchange exchange, String filename, String mime) throws IOException {
        try (InputStream file = Objects.requireNonNull(CloudGallery.class.getResourceAsStream("/cloud-gallery/" + filename))) {
            CloudMain.send(exchange, 200, mime, file.readAllBytes());
        }
    }

    private Page list(HttpExchange exchange) throws SQLException {
        var parameters = query(exchange);
        String search = first(parameters, "q", "").strip();
        if (search.length() > 100) {
            throw new Problem(400, "搜索文字不能超过 100 个字符。");
        }
        var user = auth.current(exchange);
        long before = Long.MAX_VALUE;
        String cursor = first(parameters, "before", "");
        if (!cursor.isEmpty()) {
            before = parseId(cursor);
        }
        List<Item> items = new ArrayList<>();
        Long nextBefore = null;
        try (var connection = connect(); var statement = connection.prepareStatement(SELECT_IMAGES + """
                WHERE id < ? AND (? = '' OR instr(lower(name), lower(?)) > 0 OR EXISTS (
                    SELECT 1 FROM json_each(tags_json) WHERE instr(lower(value), lower(?)) > 0
                )) ORDER BY id DESC LIMIT ?
                """)) {
            statement.setLong(1, before);
            statement.setString(2, search);
            statement.setString(3, search);
            statement.setString(4, search);
            statement.setInt(5, PAGE_SIZE + 1);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    if (items.size() == PAGE_SIZE) {
                        nextBefore = items.getLast().id();
                        break;
                    }
                    items.add(storedImage(rows, user).item());
                }
            }
        }
        return new Page(items, nextBefore);
    }

    private StoredImage item(long id, CloudAuth.User user) throws SQLException {
        try (var connection = connect(); var statement = connection.prepareStatement(SELECT_IMAGES + "WHERE id = ?")) {
            statement.setLong(1, id);
            try (var row = statement.executeQuery()) {
                if (!row.next()) {
                    throw new Problem(404, "共享图片不存在。");
                }
                return storedImage(row, user);
            }
        }
    }

    private static StoredImage storedImage(ResultSet row, CloudAuth.User user) throws SQLException {
        long owner = row.getLong("user_id");
        var item = new Item(row.getLong("id"), row.getString("name"),
                List.of(JSON.fromJson(row.getString("tags_json"), String[].class)),
                row.getInt("width"), row.getInt("height"), row.getLong("byte_size"),
                row.getString("created_at"), user != null && (user.id() == owner || user.admin()));
        return new StoredImage(item, row.getString("storage_id"), row.getString("format"));
    }

    private void image(HttpExchange exchange, long id, boolean thumbnail) throws IOException, SQLException {
        StoredImage asset = item(id, null);
        String filename = asset.filename();
        String mime = "image/" + asset.format();
        if (thumbnail) {
            filename = asset.thumbnailName();
            mime = "image/png";
        }
        try (var input = openImage(filename)) {
            exchange.getResponseHeaders().set("Content-Type", mime);
            exchange.sendResponseHeaders(200, input.size());
            Channels.newInputStream(input).transferTo(exchange.getResponseBody());
        }
    }

    private synchronized FileChannel openImage(String filename) throws IOException {
        Path file = files.resolve(filename);
        if (!Files.isRegularFile(file)) {
            throw new Problem(404, "共享图片不存在。");
        }
        return FileChannel.open(file, StandardOpenOption.READ);
    }

    private long upload(HttpExchange exchange) throws Exception {
        var user = auth.requireUser(exchange);
        UploadFields fields = uploadFields(exchange);
        if (!uploads.tryAcquire()) {
            throw new Problem(429, "正在处理其他图片，请稍后重试。");
        }
        try {
            byte[] source = CloudMain.read(exchange, ImageFiles.MAX_BYTES);
            ImageData data = decode(source);
            Path image = Files.createTempFile(files, "upload-", ".tmp");
            try {
                encode(data, image);
                Path thumbnail = Files.createTempFile(files, "upload-", ".tmp");
                try {
                    Files.write(thumbnail, ImageFiles.thumbnail(image));
                    return save(user.id(), fields, data, image, thumbnail);
                } finally {
                    deleteFile(thumbnail);
                }
            } finally {
                deleteFile(image);
            }
        } finally {
            uploads.release();
        }
    }

    private static ImageData decode(byte[] source) {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(source))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                throw new Problem(400, "请使用 PNG 或 JPEG 图片。");
            }
            var reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!format.equals("png") && !format.equals("jpeg")) {
                    throw new Problem(400, "请使用 PNG 或 JPEG 图片。");
                }
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > MAX_DIMENSION || height > MAX_DIMENSION
                        || (long) width * height > MAX_PIXELS) {
                    throw new Problem(400, "图片不能超过 1200 万像素，边长不能超过 8000 像素。");
                }
                BufferedImage pixels = reader.read(0);
                int type = BufferedImage.TYPE_INT_RGB;
                if (format.equals("png") && pixels.getColorModel().hasAlpha()) {
                    type = BufferedImage.TYPE_INT_ARGB;
                }
                if (pixels.getType() == type) {
                    return new ImageData(pixels, format);
                }
                BufferedImage converted = new BufferedImage(width, height, type);
                Graphics2D graphics = converted.createGraphics();
                try {
                    graphics.setComposite(AlphaComposite.Src);
                    graphics.drawImage(pixels, 0, 0, null);
                } finally {
                    graphics.dispose();
                    pixels.flush();
                }
                return new ImageData(converted, format);
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw new Problem(400, "图片无法解码。");
        }
    }

    private static void encode(ImageData data, Path image) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName(data.format()).next();
        try (var output = ImageIO.createImageOutputStream(image.toFile())) {
            writer.setOutput(output);
            var parameters = writer.getDefaultWriteParam();
            if (data.format().equals("jpeg")) {
                parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                parameters.setCompressionQuality(0.92f);
            }
            writer.write(null, new IIOImage(data.pixels(), null, null), parameters);
        } finally {
            writer.dispose();
        }
        if (Files.size(image) > ImageFiles.MAX_BYTES) {
            throw new Problem(413, "处理后的共享图片不能超过 20 MB。");
        }
    }

    private synchronized long save(long userId, UploadFields fields, ImageData data, Path image, Path thumbnail)
            throws IOException, SQLException {
        String storageId = UUID.randomUUID().toString();
        Path publishedImage = files.resolve(storageId + "." + data.format());
        Path publishedThumbnail = files.resolve(storageId + "-preview.png");
        long imageBytes = Files.size(image);
        long thumbnailBytes = Files.size(thumbnail);
        boolean committed = false;
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            enforceQuota(connection, userId, imageBytes + thumbnailBytes);
            Files.move(image, publishedImage, StandardCopyOption.ATOMIC_MOVE);
            Files.move(thumbnail, publishedThumbnail, StandardCopyOption.ATOMIC_MOVE);
            long id;
            try (var statement = connection.prepareStatement("""
                    INSERT INTO images(user_id, name, tags_json, format, storage_id, width, height, byte_size, thumbnail_bytes)
                    VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                    """)) {
                statement.setLong(1, userId);
                statement.setString(2, fields.name());
                statement.setString(3, JSON.toJson(fields.tags()));
                statement.setString(4, data.format());
                statement.setString(5, storageId);
                statement.setInt(6, data.pixels().getWidth());
                statement.setInt(7, data.pixels().getHeight());
                statement.setLong(8, imageBytes);
                statement.setLong(9, thumbnailBytes);
                try (var row = statement.executeQuery()) {
                    if (!row.next()) {
                        throw new SQLException("Shared image insert did not return an ID");
                    }
                    id = row.getLong(1);
                }
            }
            connection.commit();
            committed = true;
            return id;
        } finally {
            if (!committed) {
                deleteFile(publishedImage);
                deleteFile(publishedThumbnail);
            }
        }
    }

    private static void enforceQuota(Connection connection, long userId, long bytes) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT coalesce(sum(byte_size + thumbnail_bytes), 0),
                       coalesce(sum(byte_size + thumbnail_bytes) FILTER (WHERE user_id = ?), 0) FROM images
                """)) {
            statement.setLong(1, userId);
            try (var row = statement.executeQuery()) {
                if (row.next()) {
                    if (row.getLong(2) + bytes > ACCOUNT_QUOTA) {
                        throw new Problem(409, "该账号的共享图库空间已满，请先删除不再需要的分享。");
                    }
                    if (row.getLong(1) + bytes > GALLERY_QUOTA) {
                        throw new Problem(409, "共享图库空间已满。");
                    }
                }
            }
        }
    }

    private synchronized void remove(long id, CloudAuth.User user) throws SQLException {
        StoredImage asset = item(id, user);
        if (!asset.item().canDelete()) {
            throw new Problem(403, "只有上传者或管理员可以删除此分享。");
        }
        try (var connection = connect(); var statement = connection.prepareStatement("DELETE FROM images WHERE id = ?")) {
            statement.setLong(1, id);
            statement.executeUpdate();
        }
        deleteFile(files.resolve(asset.filename()));
        deleteFile(files.resolve(asset.thumbnailName()));
    }

    private void cleanUnreferencedFiles() throws IOException, SQLException {
        Set<String> liveFiles = new HashSet<>();
        try (var connection = connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT storage_id, format FROM images")) {
            while (rows.next()) {
                String storageId = rows.getString("storage_id");
                liveFiles.add(storageId + "." + rows.getString("format"));
                liveFiles.add(storageId + "-preview.png");
            }
        }
        try (var stream = Files.list(files)) {
            var paths = stream.iterator();
            while (paths.hasNext()) {
                Path path = paths.next();
                String filename = path.getFileName().toString();
                boolean temporary = filename.startsWith("upload-") && filename.endsWith(".tmp");
                boolean unreferenced = MANAGED_FILE.matcher(filename).matches() && !liveFiles.contains(filename);
                if (temporary || unreferenced) {
                    deleteFile(path);
                }
            }
        }
    }

    private static void deleteFile(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException unavailable) {
            System.err.println("Could not remove an unused cloud gallery file; cleanup will retry at startup.");
        }
    }

    private Connection connect() throws SQLException {
        var connection = DriverManager.getConnection(databaseUrl);
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
        } catch (SQLException failure) {
            connection.close();
            throw failure;
        }
        return connection;
    }

    private static UploadFields uploadFields(HttpExchange exchange) {
        var parameters = query(exchange);
        String name = first(parameters, "name", "").strip();
        if (name.isEmpty()) {
            name = "未命名参考图";
        }
        if (name.length() > 100) {
            throw new Problem(400, "参考图名称不能超过 100 个字符。");
        }
        var rawTags = parameters.getOrDefault("tag", List.of());
        if (rawTags.size() > 20) {
            throw new Problem(400, "最多可以填写 20 个标签。");
        }
        Set<String> tags = new LinkedHashSet<>();
        for (String raw : rawTags) {
            String tag = raw.strip();
            if (tag.length() > 40) {
                throw new Problem(400, "标签不能超过 40 个字符。");
            }
            if (!tag.isEmpty()) {
                tags.add(tag);
            }
        }
        return new UploadFields(name, List.copyOf(tags));
    }

    private static Map<String, List<String>> query(HttpExchange exchange) {
        Map<String, List<String>> parameters = new HashMap<>();
        String query = exchange.getRequestURI().getRawQuery();
        if (query == null || query.isEmpty()) {
            return parameters;
        }
        if (query.length() > 8192) {
            throw new Problem(414, "查询参数过长。");
        }
        for (String entry : query.split("&")) {
            String[] pair = entry.split("=", 2);
            String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
            String value = "";
            if (pair.length == 2) {
                value = URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
            }
            parameters.computeIfAbsent(key, unused -> new ArrayList<>()).add(value);
        }
        return parameters;
    }

    private static String first(Map<String, List<String>> values, String key, String fallback) {
        return values.getOrDefault(key, List.of(fallback)).getFirst();
    }

    private static long parseId(String value) {
        long id;
        try {
            id = Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new Problem(400, "图片编号无效。");
        }
        if (id <= 0) {
            throw new Problem(400, "图片编号无效。");
        }
        return id;
    }
}
