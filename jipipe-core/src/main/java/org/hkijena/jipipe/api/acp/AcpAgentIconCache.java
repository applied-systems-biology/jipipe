package org.hkijena.jipipe.api.acp;

import com.github.weisj.jsvg.SVGDocument;
import com.github.weisj.jsvg.parser.LoaderContext;
import com.github.weisj.jsvg.parser.SVGLoader;
import com.github.weisj.jsvg.view.FloatSize;
import org.hkijena.jipipe.JIPipe;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * The ACP agent icon cache: fetches an agent's icon URL once, pre-resizes it
 * AT FETCH TIME into the four standard JIPipe icon sizes (16/24/32/64), and
 * stores the resized images on disk under
 * {@code <userDir>/ai/acp-icons/<agentId>/} ({@code 16.png}, {@code 24.png},
 * {@code 32.png}, {@code 64.png}, plus a {@code source.txt} marker holding
 * the fetched URL). Lookups ({@link #getIcon16(String)} and friends) read the
 * cached PNG of that size and return a ready {@link ImageIcon}; Swing never
 * scales on demand (the interface mirrors {@code JIPipeResourceManager}'s
 * sized getters).
 * <p>
 * <b>Contracts (Tasks 2 and 3 rely on these):</b>
 * <ul>
 * <li>Lookups never return null and never throw: an agent without a cached
 * icon (not fetched yet, fetch failed, no icon URL) falls back to the
 * built-in {@code actions/ai-chat.png} icon at the requested size.</li>
 * <li>{@link #ensureCached(AcpAgentCatalogEntry, Runnable)} never throws and
 * never touches the calling thread with the network: when the cache is not
 * fresh, the fetch and store run on the background executor given to the
 * constructor. The {@code onLoaded} callback runs on the event dispatch
 * thread (via {@code invokeLater}) and ONLY after a successful store.</li>
 * <li>Every failure anywhere in the fetch/store path is swallowed silently:
 * a missing icon must never break a list.</li>
 * <li>A null or blank {@code iconUrl} deletes the agent's cache directory
 * (lookups then fall back) and never fetches.</li>
 * <li>Freshness: the marker file content equals the entry's current
 * {@code iconUrl} AND all four size PNGs exist. A changed URL in a refreshed
 * catalog therefore stales the cache and triggers exactly one re-fetch.</li>
 * <li>Successful PNG reads are memoized in memory keyed
 * {@code "<agentId>@<size>"}; fallbacks are never memoized, and a successful
 * store invalidates the agent's memo entries, so a row that fell back picks
 * the icon up on its next lookup after arrival.</li>
 * <li>Queued duplicate fetches collapse when the tasks run one at a time,
 * as they do on the wired runtime executor ({@code AcpAgentRuntime}
 * enqueues the icon tasks on its single-worker "ACP client" queue): both
 * agent lists re-render on every keystroke, so several tasks for the same
 * not-yet-cached entry can queue up. Every queued task re-checks freshness
 * at its own start: the first successful store makes all later queued
 * duplicates notify their callers (EDT, via {@code invokeLater}) without
 * fetching again. The re-check does not make concurrent racing fetches
 * safe: with a multi-threaded executor, several tasks could all pass it
 * before any store completes.</li>
 * </ul>
 * <p>
 * The HTTP fetch mirrors {@link AcpAgentCatalog}: a fresh {@link HttpClient}
 * with {@code followRedirects(NORMAL)} and the catalog's default connect and
 * request timeout.
 */
public class AcpAgentIconCache {

    /**
     * The standard JIPipe icon sizes the icons are pre-resized into.
     */
    public static final int[] SIZES = {16, 24, 32, 64};

    /**
     * The built-in fallback icon (relative to the JIPipe icon resources).
     */
    private static final String FALLBACK_ICON = "actions/ai-chat.png";

    /**
     * The square canvas an SVG icon is rasterized onto before the store
     * derives the standard sizes from it (a pure oversampling target for
     * crisp downscaling, not a rendered text size).
     */
    private static final int SVG_RENDER_SIZE = 128;

    /**
     * The marker file name that carries the fetched icon URL.
     */
    private static final String SOURCE_MARKER = "source.txt";

    private final Path iconsRoot;
    private final Executor backgroundExecutor;

    /**
     * How often a fetch was attempted (the HTTP one and the test override
     * alike). Package private: the duplicate-collapse contract's observable
     * ("exactly one attempt for N queued duplicates of the same entry").
     */
    private final AtomicInteger fetchAttempts = new AtomicInteger();

    /**
     * Package-private test seam: when non-null, replaces the HTTP fetch
     * (headless tests stub this instead of hitting the network). Production
     * leaves it null.
     */
    Function<URI, BufferedImage> fetchOverride;

    /**
     * Memoized successful file reads, keyed {@code "<agentId>@<size>"}.
     * Concurrently accessed from the EDT (lookups) and the background
     * executor (invalidation after a store).
     */
    private final ConcurrentHashMap<String, ImageIcon> memo = new ConcurrentHashMap<>();

    /**
     * @param userDir            the JIPipe user directory (icons live under
     *                           {@code ai/acp-icons} inside it)
     * @param backgroundExecutor the executor the fetch and store run on
     *                           (never the calling thread); the ACP runtime
     *                           wires its own runnable executor here
     */
    public AcpAgentIconCache(Path userDir, Executor backgroundExecutor) {
        this.iconsRoot = userDir.resolve("ai/acp-icons");
        this.backgroundExecutor = backgroundExecutor;
    }

    /**
     * Ensures the entry's icon is cached: fresh entries are skipped, entries
     * without an icon URL have their cache directory cleared, and stale
     * entries enqueue exactly one background fetch and store. Never throws.
     * When the store succeeds, {@code onLoaded} (may be null) runs on the
     * event dispatch thread.
     *
     * @param entry    the catalog entry (may be null: ignored)
     * @param onLoaded the callback after a successful store, or null
     */
    public void ensureCached(AcpAgentCatalogEntry entry, Runnable onLoaded) {
        try {
            if (entry == null || entry.id() == null || entry.id().isBlank()) {
                return;
            }
            String agentId = entry.id();
            String iconUrl = entry.iconUrl();
            if (iconUrl == null || iconUrl.isBlank()) {
                // No icon: the lookup falls back, so any cached icon of a
                // previous catalog version must go.
                clearCache(agentId);
                return;
            }
            if (isFresh(agentId, iconUrl)) {
                return;
            }
            if (!isSafeId(agentId)) {
                return;
            }
            URI uri = URI.create(iconUrl);
            backgroundExecutor.execute(() -> {
                try {
                    // Re-check at the task's own start: the single "ACP
                    // client" worker runs queued tasks in order, so an earlier
                    // task for the same entry (a list re-rendered on every
                    // keystroke stacks identical tasks) may already have
                    // stored it. This task then never fetches; its caller
                    // still gets its callback (EDT, the entry became
                    // available), so no caller is left on the fallback icon.
                    if (isFresh(agentId, iconUrl)) {
                        notifyLoaded(onLoaded);
                        return;
                    }
                    BufferedImage source = fetch(uri);
                    if (source != null) {
                        storeScaledAndNotify(agentId, iconUrl, source, onLoaded);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Throwable t) {
                    // Silent by contract: a failed icon fetch must never
                    // surface anywhere.
                }
            });
        } catch (Throwable t) {
            // Silent by contract.
        }
    }

    /**
     * @param agentId the agent id
     * @return the 16x16 icon of the agent: the cached PNG, or the built-in
     *         fallback; never null, never throws
     */
    public ImageIcon getIcon16(String agentId) {
        return getIcon(agentId, 16);
    }

    /**
     * @param agentId the agent id
     * @return the 24x24 icon of the agent: the cached PNG, or the built-in
     *         fallback; never null, never throws
     */
    public ImageIcon getIcon24(String agentId) {
        return getIcon(agentId, 24);
    }

    /**
     * @param agentId the agent id
     * @return the 32x32 icon of the agent: the cached PNG, or the built-in
     *         fallback; never null, never throws
     */
    public ImageIcon getIcon32(String agentId) {
        return getIcon(agentId, 32);
    }

    /**
     * @param agentId the agent id
     * @return the 64x64 icon of the agent: the cached PNG, or the built-in
     *         fallback; never null, never throws
     */
    public ImageIcon getIcon64(String agentId) {
        return getIcon(agentId, 64);
    }

    /**
     * Whether the agent's cache is fresh for the given icon URL: the marker
     * file content equals the URL and all four size PNGs exist. Package
     * private: also the test seam for the freshness contract.
     */
    boolean isFresh(String agentId, String iconUrl) {
        try {
            if (agentId == null || agentId.isBlank() || !isSafeId(agentId)
                    || iconUrl == null || iconUrl.isBlank()) {
                return false;
            }
            Path agentDir = agentDir(agentId);
            Path marker = agentDir.resolve(SOURCE_MARKER);
            if (!Files.isRegularFile(marker)) {
                return false;
            }
            if (!iconUrl.equals(Files.readString(marker, StandardCharsets.UTF_8).strip())) {
                return false;
            }
            for (int size : SIZES) {
                if (!Files.isRegularFile(agentDir.resolve(size + ".png"))) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Stores the source image pre-resized into all standard sizes, invalidates
     * the agent's memo entries, and invokes {@code onLoaded} on the EDT.
     * Package private: the seam where the EDT callback contract lives, and
     * the test entry point that keeps the tests network-free.
     *
     * @param agentId  the agent id
     * @param iconUrl  the icon URL the source was fetched from (written to
     *                 the marker file)
     * @param source   the downloaded source image
     * @param onLoaded the callback after a successful store, or null
     */
    void storeScaledAndNotify(String agentId, String iconUrl, BufferedImage source, Runnable onLoaded) {
        try {
            if (agentId == null || agentId.isBlank() || !isSafeId(agentId) || source == null) {
                return;
            }
            Path agentDir = agentDir(agentId);
            Files.createDirectories(agentDir);
            for (int size : SIZES) {
                writeScaled(agentDir.resolve(size + ".png"), source, size);
            }
            // The marker goes last: it only exists when the store completed,
            // which keeps the freshness check fail-closed on a partial store.
            Files.writeString(agentDir.resolve(SOURCE_MARKER),
                    iconUrl == null ? "" : iconUrl, StandardCharsets.UTF_8);
            invalidateMemo(agentId);
            if (onLoaded != null) {
                SwingUtilities.invokeLater(onLoaded);
            }
        } catch (Throwable t) {
            // Silent by contract.
        }
    }

    private Path agentDir(String agentId) {
        return iconsRoot.resolve(agentId);
    }

    /**
     * Guards the cache layout against agent ids that would escape the icons
     * root (path separators or parent references; the same guard
     * {@code AcpAgentRuntime.uninstallSync} applies to install ids). Unsafe
     * ids are never fetched, never stored, never cleared.
     */
    private boolean isSafeId(String agentId) {
        return !agentId.contains("/") && !agentId.contains("\\") && !agentId.contains("..");
    }

    private ImageIcon getIcon(String agentId, int size) {
        try {
            if (agentId == null || agentId.isBlank() || !isSafeId(agentId)) {
                return fallback(size);
            }
            String key = agentId + "@" + size;
            ImageIcon cached = memo.get(key);
            if (cached != null) {
                return cached;
            }
            Path png = agentDir(agentId).resolve(size + ".png");
            BufferedImage image = ImageIO.read(png.toFile());
            if (image == null) {
                // Not an image (or unreadable): fall back without memoizing.
                return fallback(size);
            }
            ImageIcon icon = new ImageIcon(image);
            memo.put(key, icon);
            return icon;
        } catch (Throwable t) {
            return fallback(size);
        }
    }

    private ImageIcon fallback(int size) {
        try {
            return switch (size) {
                case 16 -> JIPipe.RESOURCES.getIcon16(FALLBACK_ICON);
                case 24 -> JIPipe.RESOURCES.getIcon24(FALLBACK_ICON);
                case 32 -> JIPipe.RESOURCES.getIcon32(FALLBACK_ICON);
                case 64 -> JIPipe.RESOURCES.getIcon64(FALLBACK_ICON);
                default -> JIPipe.RESOURCES.getIcon16(FALLBACK_ICON);
            };
        } catch (Throwable t) {
            // Unreachable while the built-in resources ship; still never null.
            return new ImageIcon();
        }
    }

    private void clearCache(String agentId) {
        try {
            if (agentId == null || agentId.isBlank() || !isSafeId(agentId)) {
                return;
            }
            Path agentDir = agentDir(agentId);
            if (Files.exists(agentDir)) {
                try (var children = Files.walk(agentDir)) {
                    // Children before parents: the deepest paths first.
                    for (Path path : children.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        } catch (Throwable t) {
            // Silent by contract.
        } finally {
            // The cache dir is gone (or unusable): the memo must not keep
            // serving its icon.
            invalidateMemo(agentId);
        }
    }

    private void invalidateMemo(String agentId) {
        String prefix = agentId + "@";
        memo.keySet().removeIf(key -> key.startsWith(prefix));
    }

    /**
     * Paints the source aspect-preserving (fit, centered, transparent
     * padding, bilinear interpolation) onto a size x size ARGB canvas and
     * writes it as PNG, atomically (temp file + atomic move, with a plain
     * replace fallback) so an EDT read never sees a torn PNG.
     */
    private void writeScaled(Path target, BufferedImage source, int size) throws IOException {
        BufferedImage scaled = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            int sourceWidth = source.getWidth();
            int sourceHeight = source.getHeight();
            if (sourceWidth > 0 && sourceHeight > 0) {
                double scale = Math.min((double) size / sourceWidth, (double) size / sourceHeight);
                int drawWidth = (int) Math.round(sourceWidth * scale);
                int drawHeight = (int) Math.round(sourceHeight * scale);
                int x = (size - drawWidth) / 2;
                int y = (size - drawHeight) / 2;
                graphics.drawImage(source, x, y, drawWidth, drawHeight, null);
            }
        } finally {
            graphics.dispose();
        }
        Path temp = target.resolveSibling(target.getFileName() + ".tmp-" + System.nanoTime());
        try (var outputStream = Files.newOutputStream(temp)) {
            ImageIO.write(scaled, "png", outputStream);
        }
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // ATOMIC_MOVE across file systems is unsupported: fall back to a
            // plain replace (same directory, so this is unlikely).
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * @return how often a fetch was attempted so far (production and test
     *         stubs alike); the duplicate-collapse contract's observable
     */
    int getFetchAttemptCount() {
        return fetchAttempts.get();
    }

    /**
     * Runs one fetch attempt, counting it. Package private test seam: when
     * {@code fetchOverride} is set, the stub replaces the HTTP fetch (no
     * network in tests).
     */
    private BufferedImage fetch(URI uri) throws IOException, InterruptedException {
        fetchAttempts.incrementAndGet();
        Function<URI, BufferedImage> override = fetchOverride;
        if (override != null) {
            return override.apply(uri);
        }
        return fetchIcon(uri);
    }

    /**
     * Hands {@code onLoaded} (if any) to the EDT: the callback contract of a
     * skipped duplicate task (the entry became available, the caller must
     * not stay on the fallback icon).
     */
    private static void notifyLoaded(Runnable onLoaded) {
        if (onLoaded != null) {
            SwingUtilities.invokeLater(onLoaded);
        }
    }

    /**
     * Downloads the icon URL and decodes it, mirroring
     * {@link AcpAgentCatalog}'s HTTP setup. Throws on any failure (the
     * callers swallow), returns null for an empty body or an undecodable one.
     */
    private BufferedImage fetchIcon(URI uri) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(AcpAgentCatalog.DEFAULT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(AcpAgentCatalog.DEFAULT_TIMEOUT)
                .GET()
                .build();
        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("ACP agent icon fetch failed: HTTP " + response.statusCode() + " for " + uri);
        }
        byte[] body = response.body();
        if (body == null || body.length == 0) {
            return null;
        }
        return decodeIcon(body);
    }

    /**
     * The icon body's raster image: raster formats through ImageIO, SVG
     * documents through the jsvg rasterizer (the ACP registry serves agent
     * icons ONLY as SVG, which ImageIO cannot decode). Package private: the
     * test seam of the decode path.
     *
     * @param body the downloaded icon bytes
     * @return the raster image, or null when the body is empty or
     *         undecodable (the callers then leave the fallback icon in
     *         place; never throws)
     */
    static BufferedImage decodeIcon(byte[] body) {
        try {
            BufferedImage raster = ImageIO.read(new ByteArrayInputStream(body));
            if (raster != null) {
                return raster;
            }
            return decodeSvg(body);
        } catch (Throwable t) {
            // The silent-fallback contract: an undecodable body is a missing
            // icon, never an error.
            return null;
        }
    }

    /**
     * Rasterizes an SVG document onto a square ARGB canvas at {@link
     * #SVG_RENDER_SIZE} (the store's downscale then derives the standard
     * sizes from it, the same path a large PNG takes). The document's
     * {@code currentColor} resolves to the theme's label foreground: the
     * registry's monochrome glyphs are drawn with {@code fill=
     * "currentColor"}, and jsvg's own default renders them WHITE (invisible
     * on the light cards).
     *
     * @param body the SVG document's bytes
     * @return the raster, or null when the document cannot be parsed or
     *         carries no usable size
     */
    private static BufferedImage decodeSvg(byte[] body) {
        Color currentColor = UIManager.getColor("Label.foreground");
        if (currentColor == null) {
            currentColor = Color.BLACK;
        }
        String currentColorHex = String.format("#%02x%02x%02x",
                currentColor.getRed(), currentColor.getGreen(), currentColor.getBlue());
        LoaderContext context = LoaderContext.builder()
                .preProcessor(element -> {
                    // The root svg element only: an icon that carries its own
                    // color property keeps it.
                    if (element.parent() == null && element.attribute("color") == null) {
                        element.setAttribute("color", currentColorHex);
                    }
                })
                .build();
        SVGDocument document = new SVGLoader().load(new ByteArrayInputStream(body), null, context);
        if (document == null) {
            return null;
        }
        FloatSize size = document.size();
        if (size == null || size.width <= 0 || size.height <= 0) {
            return null;
        }
        BufferedImage canvas = new BufferedImage(SVG_RENDER_SIZE, SVG_RENDER_SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = canvas.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            double scale = Math.min((double) SVG_RENDER_SIZE / size.width,
                    (double) SVG_RENDER_SIZE / size.height);
            graphics.scale(scale, scale);
            document.render(null, graphics);
        } finally {
            graphics.dispose();
        }
        return canvas;
    }
}
