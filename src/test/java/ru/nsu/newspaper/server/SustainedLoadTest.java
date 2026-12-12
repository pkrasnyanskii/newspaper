package ru.nsu.newspaper.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.newspaper.client.transport.IssueClient;
import ru.nsu.newspaper.model.*;
import ru.nsu.newspaper.protocol.Role;
import ru.nsu.newspaper.server.http.HttpIssueServer;
import ru.nsu.newspaper.server.storage.IssueStorage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;
import static ru.nsu.newspaper.protocol.Protocol.*;

class SustainedLoadTest {
    private static final int PAGES = 36;
    private static final int CHANGES_PER_ROLE = 60;
    private static final Page.Box BOX = new Page.Box(20, 70, 60, 30);

    @TempDir Path directory;

    private record Observation(long revision, long at) {}

    @FunctionalInterface
    private interface Edit {
        void apply(int index) throws Exception;
    }

    private IssueClient connect(HttpIssueServer server, Role role) throws Exception {
        var client = new IssueClient("http://127.0.0.1:" + server.port(), role);
        client.connect();
        return client;
    }

    private static List<ImageAsset> images() throws Exception {
        var random = new Random(89);
        var assets = new ArrayList<ImageAsset>();
        for (int i = 0; i < 8; i++) {
            var picture = new BufferedImage(768, 768, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < picture.getHeight(); y++) {
                for (int x = 0; x < picture.getWidth(); x++) {
                    picture.setRGB(x, y, random.nextInt());
                }
            }
            var buffer = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(picture, "png", buffer));
            assets.add(ImageAsset.fromBytes(buffer.toByteArray()));
        }
        return assets;
    }

    private static void waitUntil(long time) throws InterruptedException {
        NANOSECONDS.sleep(Math.max(0, time - System.nanoTime()));
    }

    @Test
    void threeRolesKeepEveryAcceptedChange() throws Exception {
        try (var server = new HttpIssueServer(directory, "127.0.0.1", 0);
             var editor = connect(server, Role.EDITOR);
             var journalist = connect(server, Role.JOURNALIST);
             var designer = connect(server, Role.LAYOUT_DESIGNER);
             var workers = Executors.newFixedThreadPool(3)) {
            var assets = images();
            editor.create(new Details(14, "2026-12-12", PageFormat.A4, "Campus under load"));
            journalist.poll();
            designer.poll();

            for (int i = 0; i < PAGES; i++) {
                designer.send(designer.layoutChange(Kind.ADD_PAGE, UUID.randomUUID(), null));
                for (int a = 0; a < 2; a++) {
                    var article = Article.create("Seed " + i + "/" + a, "Staff", "News ".repeat(120),
                            List.of(assets.get((2 * i + a) % assets.size())));
                    journalist.add(article);
                }
            }
            for (var client : List.of(editor, journalist, designer)) {
                client.poll();
            }

            var pages = designer.issue().pages();
            var seedArticles = designer.issue().articles();
            var clients = List.of(editor, journalist, designer);
            List<Edit> edits = List.of(
                    index -> editor.send(editor.layoutChange(Kind.PUT_ADVERTISEMENT, UUID.randomUUID(),
                            new AdvertisementData("Ad " + index, null, pages.get(index % PAGES).id(), BOX))),
                    index -> journalist.add(Article.create("Live " + index, "Staff", "Report ".repeat(120), List.of())),
                    index -> designer.send(designer.layoutChange(Kind.PLACE_BLOCK, seedArticles.get(index).id(),
                            new Placement(pages.get(index % PAGES).id(), BOX, null))));
            long start = System.nanoTime() + MILLISECONDS.toNanos(300);
            var accepted = new ConcurrentHashMap<Long, Long>();
            var observations = List.of(new ArrayList<Observation>(), new ArrayList<Observation>(), new ArrayList<Observation>());
            var longestChange = new ConcurrentLinkedQueue<Long>();
            var tasks = new ArrayList<Future<?>>();
            var writesFinished = new CyclicBarrier(3);
            for (int role = 0; role < clients.size(); role++) {
                var client = clients.get(role);
                var edit = edits.get(role);
                var seen = observations.get(role);
                long firstPoll = start + MILLISECONDS.toNanos(100 + role * 200L);
                tasks.add(workers.submit(() -> {
                    long nextPoll = firstPoll;
                    for (int i = 0; i < CHANGES_PER_ROLE; i++) {
                        long nextEdit = start + MILLISECONDS.toNanos(i * 500L);
                        while (nextPoll <= nextEdit || nextPoll <= System.nanoTime()) {
                            waitUntil(nextPoll);
                            client.poll();
                            seen.add(new Observation(client.snapshot().revision(), System.nanoTime()));
                            nextPoll = System.nanoTime() + SECONDS.toNanos(2);
                        }
                        waitUntil(nextEdit);
                        long before = System.nanoTime();
                        edit.apply(i);
                        long now = System.nanoTime();
                        long revision = client.snapshot().revision();
                        assertNull(accepted.put(revision, now));
                        longestChange.add(now - before);
                    }
                    writesFinished.await(60, SECONDS);
                    waitUntil(nextPoll);
                    client.poll();
                    seen.add(new Observation(client.snapshot().revision(), System.nanoTime()));
                    return null;
                }));
            }
            for (var task : tasks) {
                task.get(95, SECONDS);
            }

            assertEquals(3 * CHANGES_PER_ROLE, accepted.size());
            var lags = new ArrayList<Long>();
            for (var change : accepted.entrySet()) {
                for (var seen : observations) {
                    var first = seen.stream().filter(o -> o.revision() >= change.getKey()).findFirst().orElseThrow();
                    lags.add(Math.max(0, first.at() - change.getValue()));
                }
            }

            Issue expected = editor.issue();
            long lastEdit = accepted.values().stream().mapToLong(Long::longValue).max().orElseThrow();
            var storage = new IssueStorage();
            Path recoveryPath = directory.resolve("recovery.issue");
            while (System.nanoTime() - lastEdit < SECONDS.toNanos(5)) {
                if (Files.exists(recoveryPath) && expected.equals(storage.openRecovery(recoveryPath).issue())) break;
                Thread.sleep(25);
            }
            assertEquals(expected, storage.openRecovery(recoveryPath).issue(), "final accepted state in recovery archive");
            long recoveryObserved = System.nanoTime() - lastEdit;

            for (var client : clients) {
                assertEquals(expected, client.issue(), "clients converged without editing again");
                assertEquals(CHANGES_PER_ROLE, client.issue().advertisements().size());
                assertEquals(CHANGES_PER_ROLE + PAGES * 2, client.issue().articles().size());
                assertEquals(CHANGES_PER_ROLE, client.issue().contents().stream().filter(e -> e.pageNumber() != null).count());
            }
            editor.save("load.issue", false);
            assertEquals(expected, storage.open(directory.resolve("issues/load.issue")));
            lags.sort(Long::compare);
            long worst = lags.getLast();
            long p95 = lags.get((lags.size() * 95 + 99) / 100 - 1);
            long changeMax = longestChange.stream().mapToLong(Long::longValue).max().orElseThrow();
            System.out.printf(Locale.ROOT,
                    "3 roles, %d pages, %d total articles, %.1f MiB images, %d accepted edits; poll visibility p95=%d ms, max=%d ms; max write round trip=%d ms; final recovery observed at %d ms%n",
                    PAGES, expected.articles().size(), assets.stream().mapToLong(ImageAsset::byteSize).sum() / 1048576.0,
                    accepted.size(), NANOSECONDS.toMillis(p95), NANOSECONDS.toMillis(worst),
                    NANOSECONDS.toMillis(changeMax), NANOSECONDS.toMillis(recoveryObserved));
            assertTrue(worst <= SECONDS.toNanos(3), "metadata arrived within three seconds");
            assertTrue(recoveryObserved <= SECONDS.toNanos(5), "recovery contained the final state within five seconds");
        }
    }
}
