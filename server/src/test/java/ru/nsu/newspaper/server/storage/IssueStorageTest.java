package ru.nsu.newspaper.server.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.newspaper.model.Issue;
import ru.nsu.newspaper.model.PageFormat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssueStorageTest {
    @TempDir
    Path folder;

    private final IssueStorage storage = new IssueStorage();

    @Test
    void savesAndOpensTheSameIssue() throws IOException {
        Issue issue = Issue.create(42, LocalDate.of(2026, 11, 11), PageFormat.A4, "City Gazette");
        Path file = folder.resolve("issue-42.issue");

        storage.save(issue, file);
        assertEquals(issue, storage.open(file));
        try (ZipFile zip = new ZipFile(file.toFile())) {
            assertTrue(zip.getEntry("issue.json") != null);
        }
    }

    @Test
    void rejectsDamagedIssueWithoutChangingAnOpenIssue() throws IOException {
        Issue openIssue = Issue.create(1, LocalDate.now(), PageFormat.A4, "Existing issue");
        Path damaged = folder.resolve("damaged.issue");
        Files.writeString(damaged, "not a ZIP archive");

        assertThrows(IOException.class, () -> storage.open(damaged));
        assertEquals("Existing issue", openIssue.cover().title());
    }

    @Test
    void invalidRecoveryMetadataDoesNotInvalidateTheIssueDocument() throws IOException {
        Issue issue = Issue.create(2, LocalDate.of(2026, 11, 11), PageFormat.A4, "Existing issue");
        Path saved = folder.resolve("saved.issue");
        storage.save(issue, saved);
        byte[] document;
        try (ZipFile zip = new ZipFile(saved.toFile()); var input = zip.getInputStream(zip.getEntry("issue.json"))) {
            document = input.readAllBytes();
        }
        Path recovery = folder.resolve("recovery.issue");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(recovery))) {
            zip.putNextEntry(new ZipEntry("issue.json"));
            zip.write(document);
            zip.putNextEntry(new ZipEntry("recovery.json"));
            zip.write("true".getBytes(StandardCharsets.UTF_8));
        }

        assertEquals(issue, storage.open(recovery));
        assertThrows(IOException.class, () -> storage.openRecovery(recovery));
    }

    @Test
    void opensAVersionOneArchiveFromThePrototype() throws IOException {
        Path file = folder.resolve("prototype.issue");
        String json = """
                {"format":"periodical-issue","formatVersion":1,"id":"b4a78839-f4ab-48cb-a231-b68f21066977",
                 "issueNumber":1,"publicationDate":"2026-11-11","pageFormat":{"name":"A4","width":210,"height":297},
                 "cover":{"title":"News","coverImage":null},"templates":[],"articles":[{
                   "id":"604205e1-f771-47d9-89c9-1ce934964436","title":"Original article","author":"","text":"Text",
                   "images":[],"styledRanges":[],"position":null,"size":null}],"advertisements":[],"pages":[]}
                """;
        writeArchive(file, json);
        Issue issue = storage.open(file);
        assertEquals("Original article", issue.articles().getFirst().title());
        assertNull(issue.contents().getFirst().pageNumber());
        assertTrue(issue.pages().isEmpty());
    }

    @Test
    void refusesDataItCannotPreserveYet() throws IOException {
        Path file = folder.resolve("future.issue");
        String json = """
                {"format":"periodical-issue","formatVersion":1,"id":"b4a78839-f4ab-48cb-a231-b68f21066977",
                 "issueNumber":1,"publicationDate":"2026-11-11","pageFormat":{"name":"A4","width":210,"height":297},
                 "cover":{"title":"News","coverImage":null},"templates":[],"articles":[{}],"advertisements":[],"pages":[]}
                """;
        writeArchive(file, json);
        assertThrows(IOException.class, () -> storage.open(file));
    }

    private void writeArchive(Path file, String json) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("issue.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }
}
