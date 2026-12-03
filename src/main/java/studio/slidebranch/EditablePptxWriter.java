package studio.slidebranch;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.apache.poi.common.usermodel.fonts.FontGroup;
import org.apache.poi.sl.usermodel.LineDecoration.DecorationShape;
import org.apache.poi.sl.usermodel.PictureData.PictureType;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TextShape.TextAutofit;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.openxmlformats.schemas.presentationml.x2006.main.CTPicture;
import static studio.slidebranch.Database.number;

final class EditablePptxWriter {
    private static final double SCALE = 0.6;
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");

    private final XMLSlideShow deck;
    private final Path assets;
    private final Map<Long, Map<String, Object>> pictures;
    private final Map<Long, XSLFPictureData> embedded = new HashMap<>();

    private EditablePptxWriter(XMLSlideShow deck, Path assets, Map<Long, Map<String, Object>> pictures) {
        this.deck = deck;
        this.assets = assets;
        this.pictures = pictures;
    }

    static void write(Path file, Path directory, JsonArray pages, Map<Long, Map<String, Object>> pictures)
            throws IOException {
        try (var deck = new XMLSlideShow(); var output = Files.newOutputStream(file)) {
            deck.setPageSize(new Dimension(960, 540));
            var writer = new EditablePptxWriter(deck, directory, pictures);
            for (var page : pages) {
                var slide = deck.createSlide();
                for (var value : page.getAsJsonArray()) {
                    writer.addLayer(slide, value.getAsJsonObject());
                }
            }
            deck.write(output);
        }
    }

    private void addLayer(XSLFSlide slide, JsonObject layer) throws IOException {
        var frame = new Rectangle2D.Double(scaled(layer, "x"), scaled(layer, "y"),
                scaled(layer, "width"), scaled(layer, "height"));
        switch (layer.get("type").getAsString()) {
            case "image" -> addPicture(slide, layer, frame);
            case "text" -> addText(slide, layer, frame);
            case "rect" -> addShape(slide, layer, frame, "rect", false);
            case "shape" -> {
                String kind = layer.get("shape").getAsString();
                if (kind.equals("line") || kind.equals("arrow")) addLine(slide, layer, frame, kind.equals("arrow"));
                else addShape(slide, layer, frame, kind, true);
            }
            default -> throw new IOException("导出图层类型无效。");
        }
    }

    private static void addText(XSLFSlide slide, JsonObject layer, Rectangle2D frame) {
        var box = slide.createTextBox();
        box.setAnchor(frame);
        box.setTopInset(0);
        box.setBottomInset(0);
        box.setLeftInset(0);
        box.setRightInset(0);
        box.setWordWrap(true);
        box.setTextAutofit(TextAutofit.NONE);
        box.clearText();
        String text = layer.get("text").getAsString();
        var breaks = LINE_BREAK.matcher(text);
        int start = 0;
        while (breaks.find()) {
            addTextLine(box, layer, text, start, breaks.start());
            start = breaks.end();
        }
        addTextLine(box, layer, text, start, text.length());
    }

    private static void addTextLine(XSLFTextShape box, JsonObject layer, String text, int start, int end) {
        var paragraph = box.addNewTextParagraph();
        paragraph.setSpaceBefore(0.0);
        paragraph.setSpaceAfter(0.0);
        paragraph.setLineSpacing(115.0);
        var runs = layer.getAsJsonArray("runs");
        int offset = start;
        if (runs != null) {
            for (var item : runs) {
                var style = item.getAsJsonObject();
                int from = Math.max(start, style.get("start").getAsInt());
                int to = Math.min(end, style.get("end").getAsInt());
                if (from >= to) continue;
                if (offset < from) addTextRun(paragraph, text.substring(offset, from), layer);
                addTextRun(paragraph, text.substring(from, to), style);
                offset = to;
            }
        }
        if (offset < end || start == end) addTextRun(paragraph, text.substring(offset, end), layer);
    }

    private static void addTextRun(XSLFTextParagraph paragraph, String text, JsonObject style) {
        var run = paragraph.addNewTextRun();
        run.setText(text);
        String font = style.has("fontFamily") ? style.get("fontFamily").getAsString() : PageLayouts.DEFAULT_FONT;
        run.setFontFamily(font);
        run.setFontFamily(font, FontGroup.EAST_ASIAN);
        run.setFontSize(scaled(style, "fontSize"));
        run.setFontColor(color(style, "color"));
        run.setBold(true);
    }

    private static void addShape(XSLFSlide slide, JsonObject layer, Rectangle2D frame, String kind, boolean outlined) {
        var shape = slide.createAutoShape();
        shape.setShapeType(switch (kind) {
            case "rounded" -> ShapeType.ROUND_RECT;
            case "ellipse" -> ShapeType.ELLIPSE;
            case "triangle" -> ShapeType.TRIANGLE;
            case "diamond" -> ShapeType.DIAMOND;
            default -> ShapeType.RECT;
        });
        shape.setAnchor(frame);
        shape.setFillColor(color(layer, "color"));
        double stroke = outlined ? scaled(layer, "strokeWidth") : 0;
        shape.setLineColor(stroke > 0 ? color(layer, "stroke") : null);
        if (stroke > 0) shape.setLineWidth(stroke);
    }

    private static void addLine(XSLFSlide slide, JsonObject layer, Rectangle2D frame, boolean arrow) {
        String direction = layer.has("direction") ? layer.get("direction").getAsString() : "right";
        var line = slide.createConnector();
        if (direction.equals("up") || direction.equals("down")) {
            line.setAnchor(new Rectangle2D.Double(frame.getCenterX(), frame.getY(), 0, frame.getHeight()));
            line.setFlipVertical(direction.equals("up"));
        } else {
            line.setAnchor(new Rectangle2D.Double(frame.getX(), frame.getCenterY(), frame.getWidth(), 0));
            line.setFlipHorizontal(direction.equals("left"));
        }
        line.setLineColor(color(layer, "stroke"));
        line.setLineWidth(scaled(layer, "strokeWidth"));
        if (arrow) line.setLineTailDecoration(DecorationShape.TRIANGLE);
    }

    private void addPicture(XSLFSlide slide, JsonObject layer, Rectangle2D frame) throws IOException {
        long id = layer.get("assetId").getAsLong();
        var asset = pictures.get(id);
        if (asset == null) throw new IOException("有一张布局图片已不可用。");
        var data = embedded.get(id);
        if (data == null) {
            var type = "image/jpeg".equals(asset.get("mime_type")) ? PictureType.JPEG : PictureType.PNG;
            try (var input = Files.newInputStream(assets.resolve((String) asset.get("storage_key")))) {
                data = deck.addPicture(input, type);
            }
            embedded.put(id, data);
        }
        long width = number(asset, "width");
        long height = number(asset, "height");
        var picture = slide.createPicture(data);
        if (layer.has("background") && layer.get("background").getAsBoolean()) {
            picture.setAnchor(frame);
            cropToCover(picture, (double) width / height, frame.getWidth() / frame.getHeight());
        } else {
            double scale = Math.min(frame.getWidth() / width, frame.getHeight() / height);
            double w = width * scale;
            double h = height * scale;
            picture.setAnchor(new Rectangle2D.Double(frame.getCenterX() - w / 2, frame.getCenterY() - h / 2, w, h));
        }
    }

    private static void cropToCover(XSLFPictureShape picture, double source, double target) {
        if (Math.abs(source - target) < 0.00001) return;
        var fill = ((CTPicture) picture.getXmlObject()).getBlipFill();
        var crop = fill.isSetSrcRect() ? fill.getSrcRect() : fill.addNewSrcRect();
        if (source > target) {
            int inset = Math.toIntExact(Math.round((1 - target / source) * 50000));
            crop.setL(inset);
            crop.setR(inset);
        } else {
            int inset = Math.toIntExact(Math.round((1 - source / target) * 50000));
            crop.setT(inset);
            crop.setB(inset);
        }
    }

    private static double scaled(JsonObject layer, String key) {
        return layer.get(key).getAsInt() * SCALE;
    }

    private static Color color(JsonObject layer, String key) {
        return Color.decode(layer.get(key).getAsString());
    }
}
