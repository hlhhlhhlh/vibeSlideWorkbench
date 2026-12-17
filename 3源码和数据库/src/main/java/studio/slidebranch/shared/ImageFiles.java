package studio.slidebranch.shared;

import studio.slidebranch.Problem;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

public final class ImageFiles {
    public static final int MAX_BYTES = 20 * 1024 * 1024;
    private static final int THUMBNAIL_EDGE = 320;

    private ImageFiles() {
    }

    public static byte[] thumbnail(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new Problem(404, "图片文件不存在。");
        }
        try (var input = ImageIO.createImageInputStream(path.toFile())) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new Problem(422, "图片无法预览。");
            }
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int edge = Math.max(reader.getWidth(0), reader.getHeight(0));
                int step = Math.max(1, Math.ceilDiv(edge, THUMBNAIL_EDGE));
                var params = reader.getDefaultReadParam();
                params.setSourceSubsampling(step, step, 0, 0);
                var sampled = reader.read(0, params);
                var preview = new BufferedImage(sampled.getWidth(), sampled.getHeight(), BufferedImage.TYPE_INT_ARGB);
                var graphics = preview.createGraphics();
                try {
                    graphics.drawImage(sampled, 0, 0, null);
                } finally {
                    graphics.dispose();
                }
                var output = new ByteArrayOutputStream();
                ImageIO.write(preview, "png", output);
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        }
    }
}
