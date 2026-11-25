package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the {@link AcpAgentIconCache} contracts: icons are pre-resized at
 * fetch time into the four standard JIPipe sizes (16/24/32/64) and stored
 * resized on disk, so lookups return ready {@link javax.swing.ImageIcon}s
 * without Swing scaling; every failure falls back silently to the built-in
 * icon; a changed icon URL stales the cache; a blank icon URL clears it.
 * The tests are headless and deterministic: the cache is constructed with a
 * same-thread executor (or a recording one), and stores go through the
 * package-private {@code storeScaledAndNotify} seam (no network).
 */
class AcpAgentIconCacheTest {

    @TempDir
    Path tempDir;

    /**
     * A non-square opaque source image: a 100x40 red rectangle. The aspect
     * ratio lets the scaling test prove the stored images are fit, not
     * stretched.
     */
    private BufferedImage sourceImage() {
        BufferedImage source = new BufferedImage(100, 40, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = source.createGraphics();
        graphics.setColor(Color.RED);
        graphics.fillRect(0, 0, 100, 40);
        graphics.dispose();
        return source;
    }

    private AcpAgentCatalogEntry entry(String id, String iconUrl) {
        return new AcpAgentCatalogEntry(id, "Agent " + id, "1.0.0", null, null, iconUrl, Map.of());
    }

    /**
     * The bounding box of all non-transparent pixels of the image.
     */
    private Rectangle opaqueBounds(BufferedImage image) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) != 0) {
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        return maxX < 0 ? null : new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    /**
     * An executor that only records what it receives (never runs the tasks),
     * so tests can assert exactly what {@code ensureCached} enqueues.
     */
    private static final class RecordingExecutor implements Executor {
        final List<Runnable> tasks = new CopyOnWriteArrayList<>();

        @Override
        public void execute(Runnable command) {
            tasks.add(command);
        }
    }

    @Test
    void queuedDuplicateFetchIsSkippedWhenAlreadyFresh() throws InterruptedException {
        RecordingExecutor executor = new RecordingExecutor();
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, executor);
        AcpAgentCatalogEntry entry = entry("dup-agent", "https://example.invalid/dup.png");
        CountDownLatch callbacks = new CountDownLatch(2);
        AtomicInteger offEdtCallbacks = new AtomicInteger();
        Runnable onLoaded = () -> {
            if (!SwingUtilities.isEventDispatchThread()) {
                offEdtCallbacks.incrementAndGet();
            }
            callbacks.countDown();
        };

        // Two callers over a cold cache: each enqueues a task (the duplicate
        // is not dropped at enqueue time, so no caller loses its callback).
        // The fetch succeeds through the package-private stub (no network),
        // so the first task's own run performs the store before the second
        // task runs - the real shape on the single "ACP client" worker.
        cache.fetchOverride = uri -> sourceImage();
        cache.ensureCached(entry, onLoaded);
        cache.ensureCached(entry, onLoaded);
        assertEquals(2, executor.tasks.size(), "both callers must be enqueued");
        assertEquals(0, cache.getFetchAttemptCount(), "enqueueing alone must not fetch");

        executor.tasks.get(0).run();
        assertEquals(1, cache.getFetchAttemptCount(), "the first task must attempt exactly one fetch");
        assertTrue(cache.isFresh("dup-agent", "https://example.invalid/dup.png"),
                "the first task's store must make the entry fresh");

        executor.tasks.get(1).run();
        assertEquals(1, cache.getFetchAttemptCount(),
                "a queued duplicate must re-check freshness and not fetch again");

        // Both callers are notified: the first task's own success callback
        // plus the duplicate's skipped-task callback (EDT only).
        assertTrue(callbacks.await(5, TimeUnit.SECONDS), "both onLoaded callbacks must run");
        assertEquals(0, offEdtCallbacks.get(), "the callbacks must run on the EDT");
    }

    @Test
    void storeScaledWritesAllStandardSizes() throws IOException {
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, Runnable::run);
        cache.storeScaledAndNotify("test-agent", "https://example.invalid/icon.png", sourceImage(), null);

        Path agentDir = tempDir.resolve("ai/acp-icons/test-agent");
        for (int size : AcpAgentIconCache.SIZES) {
            Path png = agentDir.resolve(size + ".png");
            assertTrue(Files.isRegularFile(png), size + ".png is missing");
            BufferedImage decoded = ImageIO.read(png.toFile());
            assertNotNull(decoded, size + ".png must decode");
            assertEquals(size, decoded.getWidth(), size + ".png has the wrong width");
            assertEquals(size, decoded.getHeight(), size + ".png has the wrong height");
        }
        assertEquals("https://example.invalid/icon.png",
                Files.readString(agentDir.resolve("source.txt")).strip(),
                "source.txt must carry the fetched icon URL");

        // Aspect preserved, no stretch: the 64 px image's opaque band fits a
        // 64x40 (or smaller) band, centered on the canvas (transparent
        // padding elsewhere).
        Rectangle band = opaqueBounds(ImageIO.read(agentDir.resolve("64.png").toFile()));
        assertNotNull(band, "the 64 px image must have opaque pixels");
        assertTrue(band.width <= 64 && band.height <= 40,
                "the 64 px band must be at most 64x40, was " + band.width + "x" + band.height);
        assertTrue(Math.abs((band.x + band.width / 2.0) - 32) <= 1.0,
                "the 64 px band must be horizontally centered");
        assertTrue(Math.abs((band.y + band.height / 2.0) - 32) <= 1.0,
                "the 64 px band must be vertically centered");
    }

    @Test
    void getIconReturnsCachedImageWithoutSwingScaling() {
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, Runnable::run);
        cache.storeScaledAndNotify("test-agent", "https://example.invalid/icon.png", sourceImage(), null);

        assertEquals(16, cache.getIcon16("test-agent").getIconWidth());
        assertEquals(24, cache.getIcon24("test-agent").getIconWidth());
        assertEquals(32, cache.getIcon32("test-agent").getIconWidth());
        assertEquals(64, cache.getIcon64("test-agent").getIconWidth());
        assertEquals(64, cache.getIcon64("test-agent").getIconHeight());
    }

    @Test
    void unknownAgentFallsBackToBuiltinIcon() {
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, Runnable::run);
        assertNotNull(cache.getIcon16("never-stored"));
        assertNotNull(cache.getIcon24("never-stored"));
        assertNotNull(cache.getIcon32("never-stored"));
        assertNotNull(cache.getIcon64("never-stored"));
        assertEquals(16, cache.getIcon16("never-stored").getIconWidth());
        assertEquals(24, cache.getIcon24("never-stored").getIconWidth());
        assertEquals(32, cache.getIcon32("never-stored").getIconWidth());
        assertEquals(64, cache.getIcon64("never-stored").getIconWidth());
    }

    @Test
    void failedFetchFallsBackSilently() {
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, Runnable::run);
        // The file scheme is unsupported by HttpClient: the fetch fails.
        AcpAgentCatalogEntry entry = entry("failing-agent", "file:///nonexistent/x.png");
        assertDoesNotThrow(() -> cache.ensureCached(entry, null));

        Path agentDir = tempDir.resolve("ai/acp-icons/failing-agent");
        assertFalse(Files.exists(agentDir.resolve("16.png")), "a failed fetch must leave no 16.png");
        assertFalse(Files.exists(agentDir.resolve("24.png")), "a failed fetch must leave no 24.png");
        assertFalse(Files.exists(agentDir.resolve("32.png")), "a failed fetch must leave no 32.png");
        assertFalse(Files.exists(agentDir.resolve("64.png")), "a failed fetch must leave no 64.png");
        assertNotNull(cache.getIcon16("failing-agent"));
        assertEquals(16, cache.getIcon16("failing-agent").getIconWidth());
    }

    @Test
    void changedIconUrlStalesTheCache() {
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, Runnable::run);
        cache.storeScaledAndNotify("test-agent", "https://example.invalid/a.png", sourceImage(), null);
        assertTrue(cache.isFresh("test-agent", "https://example.invalid/a.png"));

        // A second cache over the same user dir with a recording executor:
        // a changed icon URL must enqueue exactly one fetch and be stale
        // until that store runs (the recorded task is never run here: the
        // test stays offline).
        RecordingExecutor executor = new RecordingExecutor();
        AcpAgentIconCache stale = new AcpAgentIconCache(tempDir, executor);
        stale.ensureCached(entry("test-agent", "https://example.invalid/b.png"), null);
        assertEquals(1, executor.tasks.size(), "a stale entry must enqueue exactly one fetch");
        assertFalse(stale.isFresh("test-agent", "https://example.invalid/b.png"),
                "the changed URL must be stale until the store runs");
    }

    @Test
    void freshCacheIsNotRefetched() {
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, Runnable::run);
        cache.storeScaledAndNotify("test-agent", "https://example.invalid/a.png", sourceImage(), null);

        RecordingExecutor executor = new RecordingExecutor();
        AcpAgentIconCache cached = new AcpAgentIconCache(tempDir, executor);
        cached.ensureCached(entry("test-agent", "https://example.invalid/a.png"), null);
        assertEquals(0, executor.tasks.size(), "a fresh cache must not be refetched");
    }

    @Test
    void storeInvokesCallbackOnEdt() throws InterruptedException {
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, Runnable::run);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicInteger offEdtCalls = new AtomicInteger();
        cache.storeScaledAndNotify("test-agent", "https://example.invalid/a.png", sourceImage(), () -> {
            if (!SwingUtilities.isEventDispatchThread()) {
                offEdtCalls.incrementAndGet();
            }
            latch.countDown();
        });
        assertTrue(latch.await(5, TimeUnit.SECONDS), "the callback did not run within 5 seconds");
        assertEquals(0, offEdtCalls.get(), "the callback must run on the EDT");
    }

    @Test
    void blankIconUrlClearsTheCache() {
        AcpAgentIconCache cache = new AcpAgentIconCache(tempDir, Runnable::run);
        cache.storeScaledAndNotify("test-agent", "https://example.invalid/a.png", sourceImage(), null);
        assertTrue(Files.isDirectory(tempDir.resolve("ai/acp-icons/test-agent")));

        cache.ensureCached(entry("test-agent", null), null);
        assertFalse(Files.exists(tempDir.resolve("ai/acp-icons/test-agent")),
                "a blank icon URL must clear the agent's cache dir");
        // The lookup then falls back to the built-in icon.
        assertNotNull(cache.getIcon16("test-agent"));
        assertEquals(16, cache.getIcon16("test-agent").getIconWidth());
    }

    @Test
    void svgIconsAreRasterized() {
        // The registry serves agent icons ONLY as SVG, which ImageIO cannot
        // decode: without a rasterizing decode path every agent icon
        // silently falls back to the built-in icon (the "no icons" bug).
        // The monochrome glyphs are drawn with fill="currentColor"; jsvg's
        // own default renders them WHITE (invisible on the light cards), so
        // currentColor must resolve to the theme's label foreground.
        String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\">"
                + "<rect x=\"2\" y=\"2\" width=\"20\" height=\"20\" fill=\"currentColor\"/></svg>";
        BufferedImage image = AcpAgentIconCache.decodeIcon(svg.getBytes(StandardCharsets.UTF_8));
        assertNotNull(image, "an SVG icon must rasterize");
        Color expected = UIManager.getColor("Label.foreground");
        if (expected == null) {
            expected = Color.BLACK;
        }
        boolean found = false;
        for (int y = 0; y < image.getHeight() && !found; y++) {
            for (int x = 0; x < image.getWidth() && !found; x++) {
                int argb = image.getRGB(x, y);
                found = (argb >>> 24) != 0
                        && (argb & 0x00FFFFFF) == (expected.getRGB() & 0x00FFFFFF);
            }
        }
        assertTrue(found, "currentColor must resolve to the theme's label foreground");
    }

    @Test
    void garbageIconBytesDecodeToNull() {
        // The silent-fallback contract: undecodable bytes yield null (the
        // lookups then serve the built-in icon), never an exception.
        assertNull(AcpAgentIconCache.decodeIcon("this is not an image".getBytes(StandardCharsets.UTF_8)));
    }
}
