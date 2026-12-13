package ru.nsu.newspaper.client.export;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.newspaper.model.Article;
import ru.nsu.newspaper.model.Issue;
import ru.nsu.newspaper.model.Page;
import ru.nsu.newspaper.model.PageFormat;
import ru.nsu.newspaper.model.TextStyle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PdfExporterTest {
    @TempDir Path directory;

    private final PdfExporter exporter = new PdfExporter();
    private final Issue issue = Issue.create(42, LocalDate.of(2026, 11, 11), PageFormat.A3, "Городские новости");

    @Test
    void rendersCoverAndNumberedPagesAtIssueSizeWithSelectableCyrillicText() throws IOException {
        Article article = Article.create("Репортаж", "Автор", "Русский текст статьи", List.of())
                .style(0, 7, new TextStyle(19, TextStyle.Weight.BOLD));
        Issue laidOut = issue.addPage().addPage().addArticle(article);
        var second = laidOut.pages().getLast().id();
        laidOut = laidOut.updateLayout(second, new Page.Layout(2, Page.DEFAULT_LAYOUT.margins(), "Газета"))
                .place(second, article.id(), new Page.Box(15, 20, 200, 150));
        Path file = directory.resolve("issue.pdf");

        exporter.export(laidOut, file);

        try (var document = Loader.loadPDF(file.toFile())) {
            assertEquals(3, document.getNumberOfPages());
            for (var page : document.getPages()) {
                assertEquals(297 * 72 / 25.4, page.getMediaBox().getWidth(), 0.01);
                assertEquals(420 * 72 / 25.4, page.getMediaBox().getHeight(), 0.01);
            }
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains("Городские новости"), text);
            assertTrue(text.contains("Русский текст статьи"), text);
            assertTrue(text.contains("Page 2"), text);
            assertTrue(text.contains("Issue 42"), text);
        }
    }

    @Test
    void rejectsAnIssueWithoutPagesAndLeavesAnExistingTargetIntact() throws IOException {
        Path file = directory.resolve("existing.pdf");
        Files.writeString(file, "Previous file");
        assertThrows(IllegalArgumentException.class, () -> exporter.export(issue, file));
        assertEquals("Previous file", Files.readString(file));
    }

    @Test
    void reportsOverflowInPreviewAndKeepsThePreviousPdfOnExport() throws IOException {
        Article article = Article.create("Report", "", "More text than this block can hold. ".repeat(20), List.of());
        Issue withPage = issue.addPage().addArticle(article);
        Issue narrow = withPage.place(withPage.pages().getFirst().id(), article.id(), new Page.Box(20, 30, 45, 20));
        Path file = Files.writeString(directory.resolve("existing.pdf"), "Previous file");
        assertTrue(exporter.previewPage(narrow, 0).warnings().stream().anyMatch(warning -> warning.contains("Report")));
        IOException error = assertThrows(IOException.class, () -> exporter.export(narrow, file));
        assertTrue(error.getMessage().contains("Report"));
        assertEquals("Previous file", Files.readString(file));
    }

    @Test
    void previewRendersTheSameEmbeddedFontsAsTheExportedPage() throws IOException {
        Article article = Article.create("Новости", "", "Заголовок и текст", List.of())
                .style(0, 9, new TextStyle(16, TextStyle.Weight.BOLD));
        Issue withPage = issue.addPage().addArticle(article);
        Issue laidOut = withPage.place(withPage.pages().getFirst().id(), article.id(), new Page.Box(20, 30, 110, 50));
        Path file = directory.resolve("fonts.pdf");
        exporter.export(laidOut, file);
        var preview = exporter.previewPage(laidOut, 0).image();
        try (var document = Loader.loadPDF(file.toFile())) {
            var actualPage = new PDFRenderer(document).renderImage(1, 650 / document.getPage(1).getMediaBox().getWidth());
            assertEquals(actualPage.getWidth(), preview.getWidth());
            assertEquals(actualPage.getHeight(), preview.getHeight());
            int width = preview.getWidth();
            int height = preview.getHeight();
            assertArrayEquals(actualPage.getRGB(0, 0, width, height, null, 0, width),
                    preview.getRGB(0, 0, width, height, null, 0, width));
        }
    }

    @Test
    void failedExportRemovesTemporaryFileAndPreservesTheTarget() throws IOException {
        Path occupied = Files.createDirectory(directory.resolve("issue.pdf"));
        Path marker = Files.writeString(occupied.resolve("marker"), "keep");
        assertThrows(IOException.class, () -> exporter.export(issue.addPage(), occupied));
        assertEquals("keep", Files.readString(marker));
        try (var children = Files.list(directory)) {
            assertEquals(List.of(occupied), children.toList());
        }
    }
}
