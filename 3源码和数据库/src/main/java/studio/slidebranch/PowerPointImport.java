package studio.slidebranch;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;

final class PowerPointImport {
    static final int MAX_BYTES = 100 * 1024 * 1024;
    private static final String SLIDE_DECK_TYPE =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml";
    private static final Semaphore POWERPOINT = new Semaphore(1);

    private PowerPointImport() {
    }

    static long importDeck(ProjectActions actions, Long owner, String title, byte[] pptx) throws Exception {
        if (!System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows")) {
            throw new Problem(501, "导入 PPTX 需要安装了 Microsoft PowerPoint 的 Windows 工作台。");
        }
        if (!POWERPOINT.tryAcquire()) {
            throw new Problem(409, "PowerPoint 正在导入另一份文稿，请稍后再试。");
        }
        try {
            Path directory = Files.createTempDirectory("slidebranch-pptx-");
            try {
                Path input = Files.write(directory.resolve("source.pptx"), pptx);
                validate(input);
                Path output = Files.createDirectory(directory.resolve("slides"));
                render(directory);
                try (var files = Files.list(output)) {
                    // PowerPoint 按 slide-0001.png 的格式编号，按文件名排序可保留原始页序。
                    var images = files.filter(Files::isRegularFile).sorted().toList();
                    if (images.isEmpty()) {
                        throw new Problem(422, "PowerPoint 没有导出任何页面。");
                    }
                    return actions.importImages(title, owner, images);
                }
            } finally {
                clean(directory);
            }
        } finally {
            POWERPOINT.release();
        }
    }

    private static void validate(Path path) {
        try (var deck = OPCPackage.open(path.toFile(), PackageAccess.READ)) {
            if (deck.getPartsByContentType(SLIDE_DECK_TYPE).size() == 1) {
                return;
            }
        } catch (Exception invalidPackage) {
            throw new Problem(400, "文件不是有效的 PPTX 文稿。");
        }
        throw new Problem(400, "请选择 PowerPoint 的 .pptx 文稿。");
    }

    private static void render(Path directory) throws IOException, InterruptedException {
        String command;
        try (var script = PowerPointImport.class.getResourceAsStream("/powerpoint-import.ps1")) {
            if (script == null) {
                throw new IOException("Missing PowerPoint import script");
            }
            String source = new String(script.readAllBytes(), StandardCharsets.UTF_8);
            command = Base64.getEncoder().encodeToString(source.getBytes(StandardCharsets.UTF_16LE));
        }
        Path powershell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        // The script is bundled with the app. User input is never part of the command.
        Path errors = directory.resolve("powershell-errors.log");
        var process = new ProcessBuilder(powershell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive",
                "-WindowStyle", "Hidden", "-Sta", "-EncodedCommand", command)
                .directory(directory.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(errors.toFile())
                .start();
        try {
            if (!process.waitFor(3, TimeUnit.MINUTES)) {
                throw new Problem(504, "PowerPoint 导入超时。请检查 PowerPoint 是否有等待处理的窗口，再重试。");
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor();
            }
        }
        switch (process.exitValue()) {
            case 0 -> {
                return;
            }
            case 2 -> throw new Problem(503, "无法启动 Microsoft PowerPoint。请确认已安装并能正常打开 PowerPoint。");
            case 3 -> throw new Problem(422, "PPTX 文稿须包含 1 至 500 页。");
            default -> {
                System.err.write(Files.readAllBytes(errors));
                throw new Problem(422, "PowerPoint 无法导出页面。请确认文件能在 PowerPoint 中正常打开且无需密码。");
            }
        }
    }

    private static void clean(Path directory) {
        try (var files = Files.walk(directory)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException failure) {
            System.err.println("Could not remove PowerPoint import files: " + failure.getMessage());
        }
    }
}
