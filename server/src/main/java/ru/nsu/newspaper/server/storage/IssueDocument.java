package ru.nsu.newspaper.server.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.nsu.newspaper.model.*;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Maps issue.json to the domain model. The archive supplies image data. */
final class IssueDocument {
    private static final String FORMAT = "periodical-issue";
    private static final int FORMAT_VERSION = 2;

    @FunctionalInterface
    interface ImageReader {
        ImageAsset read(JsonNode reference) throws IOException;
    }

    private final ObjectMapper mapper;

    IssueDocument(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    byte[] encode(Issue issue) throws IOException {
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(toDocument(issue));
    }

    Issue decode(byte[] data, ImageReader images) throws IOException {
        try {
            return fromDocument(mapper.readTree(data), images);
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new IOException("Invalid issue file", e);
        }
    }

    private static ImageAsset readOptional(ImageReader assets, JsonNode reference) throws IOException {
        return reference.isNull() ? null : assets.read(reference);
    }

    private ObjectNode toDocument(Issue issue) {
        ObjectNode root = mapper.createObjectNode();
        root.put("format", FORMAT);
        root.put("formatVersion", FORMAT_VERSION);
        root.put("id", issue.id().toString());
        root.put("issueNumber", issue.issueNumber());
        root.put("publicationDate", issue.publicationDate().toString());
        ObjectNode pageFormat = root.putObject("pageFormat");
        pageFormat.put("name", issue.pageFormat().name());
        pageFormat.put("width", issue.pageFormat().widthMm());
        pageFormat.put("height", issue.pageFormat().heightMm());
        ObjectNode cover = root.putObject("cover");
        cover.put("title", issue.cover().title());
        writeImage(cover, "coverImage", issue.cover().image());
        var templates = root.putArray("templates");
        for (PageTemplate template : issue.templates()) {
            ObjectNode node = templates.addObject();
            node.put("id", template.id().toString());
            node.put("name", template.name());
            writeLayout(node, template.layout());
        }
        var boxes = new LinkedHashMap<UUID, Page.Box>();
        var pages = root.putArray("pages");
        for (Page page : issue.pages()) {
            ObjectNode node = pages.addObject();
            node.put("id", page.id().toString());
            writeLayout(node, page.layout());
            node.put("templateId", page.templateId() == null ? null : page.templateId().toString());
            var elements = node.putArray("elements");
            var standalone = node.putArray("imageElements");
            for (Page.Placement item : page.placements()) {
                elements.add(item.elementId().toString());
                if (item.image() == null) {
                    boxes.put(item.elementId(), item.box());
                } else {
                    ObjectNode image = standalone.addObject();
                    image.put("id", item.elementId().toString());
                    writeImage(image, "image", item.image());
                    writeBox(image, item.box());
                }
            }
        }
        var articles = root.putArray("articles");
        for (Article article : issue.articles()) {
            ObjectNode node = articles.addObject();
            node.put("id", article.id().toString());
            node.put("title", article.title());
            node.put("author", article.author());
            node.put("text", article.text());
            var images = node.putArray("images");
            article.images().forEach(image -> images.add(image.archivePath()));
            var styles = node.putArray("styledRanges");
            article.styledRanges().forEach(range -> styles.add(mapper.valueToTree(range)));
            writeBox(node, boxes.get(article.id()));
        }
        var advertisements = root.putArray("advertisements");
        for (Advertisement ad : issue.advertisements()) {
            ObjectNode node = advertisements.addObject();
            node.put("id", ad.id().toString());
            node.put("text", ad.text());
            writeImage(node, "image", ad.image());
            writeBox(node, boxes.get(ad.id()));
        }
        return root;
    }

    private static void writeImage(ObjectNode node, String field, ImageAsset image) {
        node.put(field, image == null ? null : image.archivePath());
    }

    private void writeLayout(ObjectNode node, Page.Layout layout) {
        node.put("columns", layout.columns());
        node.set("margins", mapper.valueToTree(layout.margins()));
        node.put("headerFooterText", layout.headerFooterText());
    }

    private static void writeBox(ObjectNode node, Page.Box box) {
        if (box == null) {
            node.putNull("position");
            node.putNull("size");
        } else {
            node.putObject("position").put("x", box.x()).put("y", box.y());
            node.putObject("size").put("width", box.width()).put("height", box.height());
        }
    }

    private Issue fromDocument(JsonNode root, ImageReader assets) throws IOException {
        if (root == null || !root.isObject() || !FORMAT.equals(text(root, "format"))) {
            throw new IOException("Unsupported issue file format");
        }
        int version = integer(root, "formatVersion");
        if (version < 1 || version > FORMAT_VERSION) {
            throw new IOException("Unsupported issue file version " + version
                    + (version > FORMAT_VERSION ? ". Update Newspaper to open this issue." : ""));
        }
        JsonNode formatNode = root.path("pageFormat");
        PageFormat pageFormat = PageFormat.valueOf(text(formatNode, "name"));
        if (integer(formatNode, "width") != pageFormat.widthMm()
                || integer(formatNode, "height") != pageFormat.heightMm()) {
            throw new IOException("Invalid page format dimensions");
        }
        JsonNode coverNode = root.path("cover");
        var cover = new Cover(text(coverNode, "title"), readOptional(assets, coverNode.path("coverImage")));
        var placed = new LinkedHashMap<UUID, Page.Placement>();
        List<Article> articles = new ArrayList<>();
        for (JsonNode node : array(root, "articles")) {
            UUID id = id(node);
            List<ImageAsset> images = new ArrayList<>();
            for (JsonNode reference : array(node, "images")) images.add(assets.read(reference));
            List<StyledRange> ranges = new ArrayList<>();
            for (JsonNode value : array(node, "styledRanges")) {
                JsonNode style = value.path("style");
                ranges.add(new StyledRange(integer(value, "start"), integer(value, "end"),
                        new TextStyle(integer(style, "fontSize"), TextStyle.Weight.valueOf(text(style, "fontWeight")))));
            }
            articles.add(new Article(id, text(node, "title"), text(node, "author"), text(node, "text"), images, ranges));
            readPlacement(placed, node, id);
        }
        List<Advertisement> advertisements = new ArrayList<>();
        for (JsonNode node : array(root, "advertisements")) {
            UUID id = id(node);
            advertisements.add(new Advertisement(id, text(node, "text"), readOptional(assets, node.path("image"))));
            readPlacement(placed, node, id);
        }
        List<PageTemplate> templates = new ArrayList<>();
        for (JsonNode node : array(root, "templates")) {
            templates.add(new PageTemplate(id(node), text(node, "name"), readLayout(node)));
        }
        List<Page> pages = new ArrayList<>();
        for (JsonNode node : array(root, "pages")) {
            Map<UUID, Page.Placement> standalone = new LinkedHashMap<>();
            for (JsonNode image : array(node, "imageElements")) {
                UUID id = id(image);
                var item = Page.Placement.withImage(id, readBox(image), assets.read(image.path("image")));
                if (standalone.putIfAbsent(id, item) != null) throw new IOException("Duplicate image block");
            }
            List<Page.Placement> items = new ArrayList<>();
            for (JsonNode element : array(node, "elements")) {
                if (!element.isTextual()) throw new IOException("Invalid page element id");
                UUID id = UUID.fromString(element.textValue());
                Page.Placement item = standalone.remove(id);
                if (item == null) item = placed.remove(id);
                if (item == null) throw new IOException("Missing or repeated page element " + id);
                items.add(item);
            }
            if (!standalone.isEmpty()) throw new IOException("Unreferenced image block");
            UUID templateId = node.path("templateId").isNull() ? null : UUID.fromString(text(node, "templateId"));
            pages.add(new Page(id(node), readLayout(node), templateId, items));
        }
        if (!placed.isEmpty()) throw new IOException("Positioned blocks must belong to a page");
        return new Issue(id(root), integer(root, "issueNumber"), LocalDate.parse(text(root, "publicationDate")),
                pageFormat, cover, articles, advertisements, pages, templates);
    }

    private static void readPlacement(Map<UUID, Page.Placement> placed, JsonNode node, UUID id) throws IOException {
        if (node.path("position").isNull() && node.path("size").isNull()) return;
        if (placed.putIfAbsent(id, new Page.Placement(id, readBox(node), null)) != null) {
            throw new IOException("Repeated positioned element " + id);
        }
    }

    private static Page.Box readBox(JsonNode node) throws IOException {
        JsonNode position = node.path("position");
        JsonNode size = node.path("size");
        return new Page.Box(number(position, "x"), number(position, "y"),
                number(size, "width"), number(size, "height"));
    }

    private static Page.Layout readLayout(JsonNode node) throws IOException {
        JsonNode margins = node.path("margins");
        return new Page.Layout(integer(node, "columns"),
                new Page.Margins(number(margins, "top"), number(margins, "right"),
                        number(margins, "bottom"), number(margins, "left")), text(node, "headerFooterText"));
    }

    private static double number(JsonNode node, String field) throws IOException {
        JsonNode value = node.path(field);
        if (!value.isNumber()) throw new IOException("Missing or invalid " + field);
        return value.doubleValue();
    }

    private static UUID id(JsonNode node) throws IOException {
        return UUID.fromString(text(node, "id"));
    }

    private static JsonNode array(JsonNode node, String field) throws IOException {
        JsonNode value = node.path(field);
        if (!value.isArray()) throw new IOException("Missing or invalid " + field);
        return value;
    }

    private static String text(JsonNode node, String field) throws IOException {
        JsonNode value = node.path(field);
        if (!value.isTextual()) {
            throw new IOException("Missing or invalid " + field);
        }
        return value.textValue();
    }

    private static int integer(JsonNode node, String field) throws IOException {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IOException("Missing or invalid " + field);
        }
        return value.intValue();
    }
}
