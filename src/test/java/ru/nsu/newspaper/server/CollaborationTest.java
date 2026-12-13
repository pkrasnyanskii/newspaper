package ru.nsu.newspaper.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.newspaper.client.export.PdfExporter;
import ru.nsu.newspaper.client.transport.IssueClient;
import ru.nsu.newspaper.client.transport.ServerException;
import ru.nsu.newspaper.model.*;
import ru.nsu.newspaper.protocol.Role;
import ru.nsu.newspaper.server.http.HttpIssueServer;
import ru.nsu.newspaper.server.storage.IssueStorage;
import static ru.nsu.newspaper.protocol.Protocol.*;
import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

class CollaborationTest {
    @TempDir Path directory;
    private static final Details DETAILS = new Details(7, "2026-11-18", PageFormat.A4, "Campus newspaper");
    private IssueClient client(HttpIssueServer server, Role role) throws IOException {
        IssueClient client = new IssueClient("http://127.0.0.1:" + server.port(), role);
        client.connect(); return client;
    }
    private static ImageAsset image() throws IOException {
        return image(0);
    }
    private static ImageAsset image(int color) throws IOException {
        var buffer = new ByteArrayOutputStream();
        var picture = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        picture.setRGB(0, 0, color);
        ImageIO.write(picture, "png", buffer);
        return ImageAsset.fromBytes(buffer.toByteArray());
    }
    private static ServerException refusal(int code, org.junit.jupiter.api.function.Executable action) {
        ServerException exception = assertThrows(ServerException.class, action);
        assertEquals(code, exception.status(), exception.getMessage()); return exception;
    }

    @Test void sharesCoverStylesPlacementsAndAdvertisementsAndPreservesThemOnDisk() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST);
             var designer = client(server, Role.LAYOUT_DESIGNER)) {
            ImageAsset image = image();
            editor.upload(image);
            editor.create(new Details(7, "2026-11-18", PageFormat.A4, "Campus", hash(image)));
            journalist.poll();
            Article article = Article.create("News", "", "A report", List.of());
            journalist.add(article);
            designer.poll();
            UUID page = UUID.randomUUID();
            refusal(403, () -> editor.send(editor.layoutChange(Kind.ADD_PAGE, page, null)));
            designer.send(designer.layoutChange(Kind.ADD_PAGE, page, null));
            designer.lock(article.id());
            refusal(409, () -> journalist.lock(article.id()));
            var style = new StyledRange(0, 1, new TextStyle(19, TextStyle.Weight.BOLD));
            designer.send(designer.change(Kind.STYLE_ARTICLE, article.id(), designer.snapshot().version(article.id()), style));
            designer.unlock(article.id());
            journalist.poll();
            journalist.lock(article.id());
            Article revised = Article.create("Campus report", "", "A longer report", List.of());
            journalist.send(journalist.change(Kind.UPDATE_ARTICLE, article.id(), journalist.snapshot().version(article.id()),
                    new ArticleData(article.id(), revised.title(), revised.author(), revised.text(), List.of())));
            journalist.unlock(article.id());
            designer.poll();
            var layout = new Page.Layout(2, Page.DEFAULT_LAYOUT.margins(), "Campus");
            designer.send(designer.layoutChange(Kind.UPDATE_LAYOUT, page, layout));
            designer.send(designer.layoutChange(Kind.SAVE_TEMPLATE, page, "Standard"));
            var box = new Page.Box(20, 30, 70, 40);
            designer.send(designer.layoutChange(Kind.PLACE_BLOCK, article.id(),
                    new Placement(page, box, null)));
            ImageAsset standalone = image(0xAABBDD);
            designer.upload(standalone);
            designer.send(designer.layoutChange(Kind.PLACE_BLOCK, UUID.randomUUID(),
                    new Placement(page, new Page.Box(120, 30, 50, 40), hash(standalone))));
            editor.poll();
            ImageAsset advertisement = image(0x880022);
            editor.upload(advertisement);
            var ad = new AdvertisementData("Subscribe", hash(advertisement), page, new Page.Box(90, 100, 50, 30));
            refusal(403, () -> designer.send(designer.layoutChange(Kind.PUT_ADVERTISEMENT, UUID.randomUUID(), ad)));
            editor.send(editor.layoutChange(Kind.PUT_ADVERTISEMENT, UUID.randomUUID(), ad));
            designer.poll();
            journalist.poll();
            assertEquals(editor.issue(), designer.issue());
            assertEquals(editor.issue(), journalist.issue());
            assertEquals(image, editor.issue().cover().image());
            assertEquals(List.of(style), editor.issue().articles().getFirst().styledRanges());
            assertEquals(1, editor.issue().contents().getFirst().pageNumber());
            assertEquals(advertisement, designer.issue().advertisements().getFirst().image());
            assertEquals(standalone, editor.issue().pages().getFirst().placements().get(1).image());
            assertEquals(layout, journalist.issue().templates().getFirst().layout());
            editor.save("layout.issue", false);
            assertEquals(editor.issue(), new IssueStorage().open(directory.resolve("issues/layout.issue")));
            Issue saved = editor.issue();
            Path pdf = directory.resolve("local-export.pdf");
            new PdfExporter().export(saved, pdf);
            try (var input = Files.newInputStream(pdf)) {
                assertEquals("%PDF-", new String(input.readNBytes(5), StandardCharsets.US_ASCII));
            }
            editor.create(DETAILS);
            editor.open("layout.issue");
            try (var fresh = client(server, Role.JOURNALIST)) {
                assertEquals(saved, fresh.issue());
            }
        }
    }

    @Test void threeRolesShareArticlesImagesAndServerFiles() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST);
             var designer = client(server, Role.LAYOUT_DESIGNER)) {
            editor.create(DETAILS); journalist.poll(); designer.poll();
            Article article = Article.create("Новости кампуса", "Богдан", "Текст статьи", List.of(image()));
            journalist.add(article);
            editor.poll(); designer.poll();
            assertEquals(journalist.issue(), editor.issue());
            assertEquals(journalist.issue(), designer.issue());
            assertArrayEquals(article.images().getFirst().bytes(), designer.issue().articles().getFirst().images().getFirst().bytes());
            editor.save("campus.issue", false);
            assertEquals(editor.issue(), new IssueStorage().open(directory.resolve("issues/campus.issue")));
            assertEquals(List.of("campus.issue"), editor.files());
            editor.create(new Details(8, "2026-11-19", PageFormat.A3, "Next issue"));
            editor.open("campus.issue"); journalist.poll(); designer.poll();
            assertEquals(editor.issue(), designer.issue());
            assertEquals(article.id(), journalist.issue().articles().getFirst().id());
        }
    }

    @Test void pollingDeliversUpdatedContentsBeforeLoadingAnUncachedImage() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST)) {
            editor.create(DETAILS);
            journalist.poll();
            Article article = Article.create("Illustrated report", "", "Body", List.of(image()));
            journalist.add(article);

            var offered = new ArrayList<Snapshot>();
            editor.poll(snapshot -> {
                assertTrue(editor.issue().articles().isEmpty());
                assertEquals(article.title(), snapshot.issue().contents().getFirst().title());
                offered.add(snapshot);
            });

            assertEquals(1, offered.size());
            assertEquals(offered.getFirst().revision(), editor.snapshot().revision());
            assertEquals(List.of(article), editor.issue().articles());
        }
    }

    @Test void serverChecksPermissionsEvenWhenClientBypassesUi() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST);
             var designer = client(server, Role.LAYOUT_DESIGNER)) {
            refusal(403, () -> journalist.create(DETAILS));
            editor.create(DETAILS); journalist.poll(); designer.poll();
            Article article = Article.create("Title", "", "", List.of());
            refusal(403, () -> editor.add(article));
            refusal(403, () -> designer.add(article));
            refusal(403, () -> journalist.save("forbidden.issue", false));
            refusal(403, () -> journalist.open("forbidden.issue"));
            refusal(403, journalist::files);
            journalist.add(article); editor.poll();
            refusal(403, () -> editor.lock(article.id()));
            assertFalse(Files.exists(directory.resolve("issues/forbidden.issue")));
        }
    }

    @Test void lockRefusesSecondClientAndPreventsEditingWithoutOwnership() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST);
             var designer = client(server, Role.LAYOUT_DESIGNER)) {
            editor.create(DETAILS); journalist.poll();
            Article article = Article.create("Original", "", "", List.of()); journalist.add(article); designer.poll();
            var update = journalist.change(Kind.UPDATE_ARTICLE, article.id(), journalist.snapshot().version(article.id()),
                    ArticleData.from(article.withContent("Updated", "", "", List.of())));
            refusal(409, () -> journalist.send(update));
            journalist.lock(article.id()); designer.poll();
            assertEquals(Role.JOURNALIST, designer.snapshot().locks().getFirst().role());
            assertEquals(FailureCode.ARTICLE_LOCKED, refusal(409, () -> designer.lock(article.id())).code());
            refusal(403, () -> designer.unlock(article.id()));
            journalist.send(update); journalist.unlock(article.id());
            designer.lock(article.id());
            assertEquals("Updated", designer.issue().articles().getFirst().title());
            designer.disconnect(); journalist.poll();
            assertTrue(journalist.snapshot().locks().isEmpty());
        }
    }

    @Test void independentChangesDoNotOverwriteEachOtherAndStaleArticleIsRejected() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST)) {
            editor.create(DETAILS); journalist.poll();
            Article article = Article.create("Original", "", "", List.of()); journalist.add(article); editor.poll();
            journalist.lock(article.id());
            var stale = journalist.change(Kind.UPDATE_ARTICLE, article.id(), journalist.snapshot().version(article.id()), ArticleData.from(article));
            var update = journalist.change(Kind.UPDATE_ARTICLE, article.id(), journalist.snapshot().version(article.id()),
                    ArticleData.from(article.withContent("Revised article", "", "", List.of())));
            long detailsVersion = editor.snapshot().version(editor.issue().id());
            try (var tasks = Executors.newFixedThreadPool(2)) {
                var one = tasks.submit(() -> { editor.details(new Details(9, "2026-11-20", PageFormat.A3, "New title"), detailsVersion); return null; });
                var two = tasks.submit(() -> { journalist.send(update); return null; });
                one.get(); two.get();
            }
            editor.poll();
            assertEquals(9, editor.issue().issueNumber());
            assertEquals("Revised article", editor.issue().articles().getFirst().title());
            refusal(409, () -> journalist.send(stale));
            journalist.poll();
            long revision = journalist.snapshot().revision();
            journalist.send(update);
            assertEquals(revision, journalist.snapshot().revision(), "Retrying the same request must not apply it twice");
        }
    }

    @Test void autosaveRunsWithinFiveSecondsAndRestartReconnectsToRecoveredIssue() throws Exception {
        var server = new HttpIssueServer(directory, "127.0.0.1", 0);
        int port = server.port();
        try (var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST)) {
            editor.create(DETAILS); journalist.poll();
            Article article = Article.create("Recover me", "", "Saved by the server", List.of(image()));
            journalist.add(article);
            Path recovery = directory.resolve("recovery.issue");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean recovered = false;
            while (System.nanoTime() < deadline) {
                if (Files.exists(recovery)) {
                    Issue value = new IssueStorage().open(recovery);
                    if (value.articles().size() == 1) { recovered = true; break; }
                }
                Thread.sleep(25);
            }
            assertTrue(recovered, "Every accepted edit must reach recovery within five seconds");
            UUID oldEpoch = journalist.snapshot().epoch();
            var stale = journalist.change(Kind.UPDATE_DETAILS, journalist.issue().id(), 0, DETAILS);
            byte[] crashBackup = Files.readAllBytes(recovery);
            server.close(); server = null;
            assertFalse(Files.exists(recovery), "A normal shutdown clears the recovery file");
            Files.write(recovery, crashBackup);
            assertThrows(IOException.class, journalist::poll);
            assertEquals("Recover me", journalist.issue().articles().getFirst().title(), "Last known state is retained offline");
            try (var restarted = new HttpIssueServer(directory, "127.0.0.1", port)) {
                journalist.poll();
                assertNotEquals(oldEpoch, journalist.snapshot().epoch());
                assertNotNull(journalist.snapshot().recovery());
                assertNull(journalist.issue(), "The draft is offered before it becomes the shared issue");
                refusal(403, () -> journalist.resolveRecovery(true));
                try (var recoveringEditor = client(restarted, Role.EDITOR)) {
                    assertEquals(FailureCode.RECOVERY_PENDING, refusal(409, () -> recoveringEditor.create(DETAILS)).code());
                    recoveringEditor.resolveRecovery(true);
                }
                journalist.poll();
                assertEquals(article, journalist.issue().articles().getFirst());
                refusal(409, () -> journalist.send(stale));
            }
        } finally { if (server != null) server.close(); }
    }

    @Test void corruptRecoveryDoesNotPreventTheServerFromOpeningAValidIssue() throws Exception {
        Path recovery = Files.writeString(directory.resolve("recovery.issue"), "invalid archive");
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR)) {
            assertNotNull(editor.snapshot().recovery());
            assertNotNull(editor.snapshot().recoveryError());
            refusal(422, () -> editor.resolveRecovery(true));
            assertEquals("invalid archive", Files.readString(recovery));
            editor.resolveRecovery(false);
            assertNull(editor.snapshot().recovery());
            assertFalse(Files.exists(recovery));
            editor.create(DETAILS);
            editor.save("campus.issue", false);
            assertFalse(Files.exists(recovery), "An explicit save clears recovery");
        }
    }

    @Test void placementOfDifferentBlocksCanProceedConcurrentlyButStalePlacementCannot() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST);
             var first = client(server, Role.LAYOUT_DESIGNER); var second = client(server, Role.LAYOUT_DESIGNER)) {
            editor.create(DETAILS); journalist.poll();
            Article article = Article.create("Headline", "", "", List.of());
            journalist.add(article);
            first.poll();
            UUID page = UUID.randomUUID();
            first.send(first.layoutChange(Kind.ADD_PAGE, page, null));
            editor.poll();
            UUID ad = UUID.randomUUID();
            var box = new Page.Box(20, 25, 50, 40);
            editor.send(editor.layoutChange(Kind.PUT_ADVERTISEMENT, ad, new AdvertisementData("Ad", null, page, box)));
            first.poll(); second.poll();
            var staleAd = second.layoutChange(Kind.PLACE_BLOCK, ad, new Placement(page, box, null));
            var placeArticle = second.layoutChange(Kind.PLACE_BLOCK, article.id(), new Placement(page, box, null));
            first.send(first.layoutChange(Kind.UNPLACE_BLOCK, ad, null));
            second.send(placeArticle);
            assertEquals(FailureCode.STALE_VERSION, refusal(409, () -> second.send(staleAd)).code());
            second.send(second.layoutChange(Kind.PLACE_BLOCK, ad, new Placement(page, box, null)));
            assertEquals(2, second.issue().pages().getFirst().placements().size());
            assertEquals(1, second.snapshot().issue().contents().getFirst().pageNumber());
        }
    }

    @Test void refusalsForInvalidStylesAndAdvertisementsKeepTheAcceptedIssue() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR); var journalist = client(server, Role.JOURNALIST);
             var designer = client(server, Role.LAYOUT_DESIGNER)) {
            editor.create(DETAILS);
            journalist.poll();
            Article article = Article.create("Headline", "", "Body", List.of());
            journalist.add(article);
            designer.poll();
            UUID page = UUID.randomUUID();
            designer.send(designer.layoutChange(Kind.ADD_PAGE, page, null));
            designer.lock(article.id());
            var badStyle = Map.of("start", 0, "end", 2, "style", Map.of("fontSize", 200, "fontWeight", "BOLD"));
            refusal(422, () -> designer.send(designer.change(Kind.STYLE_ARTICLE, article.id(),
                    designer.snapshot().version(article.id()), badStyle)));
            designer.unlock(article.id());
            editor.poll();
            UUID advertisement = UUID.randomUUID();
            Issue accepted = editor.issue();
            long revision = editor.snapshot().revision();
            refusal(422, () -> editor.send(editor.layoutChange(Kind.PUT_ADVERTISEMENT, advertisement,
                    new AdvertisementData("  ", null, page, new Page.Box(20, 25, 50, 30)))));
            var outside = refusal(422, () -> editor.send(editor.layoutChange(Kind.PUT_ADVERTISEMENT, advertisement,
                    new AdvertisementData("Offer", null, page, new Page.Box(0, 0, 50, 30)))));
            assertTrue(outside.getMessage().contains("printable area"));
            editor.refresh();
            assertEquals(accepted, editor.issue());
            assertEquals(revision, editor.snapshot().revision());
            assertTrue(editor.issue().articles().getFirst().styledRanges().isEmpty());
        }
    }

    @Test void failedOpenAndSavePreserveTheSharedIssueAndItsDraft() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = client(server, Role.EDITOR)) {
            editor.create(DETAILS);
            Issue accepted = editor.issue();
            long revision = editor.snapshot().revision();
            Path folder = directory.resolve("issues");
            Files.writeString(folder.resolve("broken.issue"), "invalid archive");
            assertEquals(FailureCode.FILE_EXISTS, refusal(409, () -> editor.save("broken.issue", false)).code());
            refusal(422, () -> editor.open("broken.issue"));
            Path occupied = Files.createDirectory(folder.resolve("directory.issue"));
            Files.writeString(occupied.resolve("marker"), "keep");
            refusal(422, () -> editor.save("directory.issue", true));
            editor.refresh();
            assertEquals(accepted, editor.issue());
            assertTrue(editor.snapshot().unsaved());
            assertEquals(revision, editor.snapshot().revision());
            assertEquals("keep", Files.readString(occupied.resolve("marker")));
        }
    }

    @Test void malformedImagesAndUnsafeFileNamesAreRejectedWithoutChangingIssue() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0); var editor = client(server, Role.EDITOR)) {
            editor.create(DETAILS);
            refusal(422, () -> editor.save("../outside.issue", true));
            long revision = editor.snapshot().revision();
            var invalid = editor.change(Kind.UPDATE_DETAILS, editor.issue().id(), editor.snapshot().version(editor.issue().id()),
                    new Details(-5, "2026-11-18", PageFormat.A4, "Invalid"));
            refusal(422, () -> editor.send(invalid));
            editor.refresh(); assertEquals(revision, editor.snapshot().revision());
            var http = java.net.http.HttpClient.newHttpClient();
            try {
                var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + server.port() + "/images/" + "a".repeat(64)))
                        .header(SESSION_HEADER, editor.sessionId().toString())
                        .PUT(java.net.http.HttpRequest.BodyPublishers.ofByteArray(new byte[]{1, 2, 3})).build();
                assertEquals(422, http.send(request, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
            } finally { http.close(); }
        }
    }

    @Test void secondServerCannotUseSameDataDirectory() throws Exception {
        try (var server = new IssueServer(directory)) {
            assertThrows(IOException.class, () -> new IssueServer(directory));
        }
    }

    @Test void expiredLockCanBeTakenByAnotherSession() throws Exception {
        class TestClock extends Clock {
            Instant now = Instant.parse("2026-11-18T10:00:00Z");
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return now; }
        }
        TestClock clock = new TestClock();
        try (var server = new IssueServer(directory, clock)) {
            var editor = server.connect(Role.EDITOR);
            var journalist = server.connect(Role.JOURNALIST);
            var designer = server.connect(Role.LAYOUT_DESIGNER);
            var snapshot = server.applyChange(editor.id(), new Change(UUID.randomUUID(), editor.snapshot().epoch(), null, null, 0,
                    Kind.CREATE_ISSUE, JSON.valueToTree(DETAILS)));
            Article article = Article.create("Lock expiry", "", "", List.of());
            server.applyChange(journalist.id(), new Change(UUID.randomUUID(), snapshot.epoch(), snapshot.issue().id(), article.id(), 0,
                    Kind.ADD_ARTICLE, JSON.valueToTree(ArticleData.from(article))));
            server.lock(journalist.id(), article.id(), snapshot.epoch());
            clock.now = clock.now.plusSeconds(121);
            var result = server.lock(designer.id(), article.id(), snapshot.epoch());
            assertEquals(designer.id(), result.locks().getFirst().sessionId());
        }
    }
}
