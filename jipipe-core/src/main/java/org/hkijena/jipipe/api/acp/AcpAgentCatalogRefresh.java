package org.hkijena.jipipe.api.acp;

import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Populates the ACP agent catalog cache during initialization.
 * <p>
 * The AI settings page reads the catalog cache-only
 * ({@link AcpAgentCatalog#loadCached}); the only other fetch trigger is the
 * agent picker's manual refresh. On a fresh install the cache file is missing,
 * so the settings page shows no catalog agents until the user opens
 * "New -> Choose agent" and triggers a fetch. This class schedules the missing
 * fetch at startup, so the cache is populated without the user having to open
 * the picker first.
 * <p>
 * The fetch runs in the background (a daemon thread named
 * {@code "ACP agent catalog init fetch"}) so it never blocks initialization,
 * and at most one such fetch is scheduled per JVM (a static
 * {@link AtomicBoolean} guard): the startup call is idempotent, and a later
 * manual refresh by the picker still works because it fetches on its own.
 * <p>
 * The fetch is skipped entirely when AI is disabled, so a user who has
 * switched AI off does not pay for a network fetch of a catalog they will not
 * see.
 */
public final class AcpAgentCatalogRefresh {

    private static final Logger logger = LoggerFactory.getLogger(AcpAgentCatalogRefresh.class);

    /**
     * The once-per-JVM guard: only the first {@link #scheduleIfNeeded} that
     * actually schedules a fetch wins. A disabled-AI or already-cached call
     * does not consume the guard (it returns before scheduling), so the
     * single background fetch happens at most once across the whole JVM.
     */
    private static final AtomicBoolean scheduled = new AtomicBoolean(false);

    /**
     * The fetch body, injected for tests. When null (the production default)
     * the real {@link AcpAgentCatalog#loadOrFetch} is used. The seam runs on
     * the caller's thread when set by a test, and on the background thread in
     * production.
     */
    private static volatile Supplier<List<AcpAgentCatalogEntry>> fetchSeam;

    private AcpAgentCatalogRefresh() {
    }

    /**
     * @param cacheFile the catalog cache file
     * @return true when a fetch is needed (the cache is missing, empty, or
     *         corrupt), false when the cached catalog already has entries
     */
    public static boolean needsFetch(Path cacheFile) {
        return AcpAgentCatalog.loadCached(cacheFile).isEmpty();
    }

    /**
     * Schedules a single background fetch of the ACP agent catalog when one is
     * needed (the cache is missing, empty, or corrupt) and AI is enabled.
     * <p>
     * At most one background fetch is scheduled per JVM: the first call that
     * wins the guard starts the fetch, and every later call returns without
     * scheduling another. When AI is disabled, or the cache already parses to
     * entries, nothing is scheduled (and the once-per-JVM guard is not
     * consumed).
     *
     * @param cacheFile    the catalog cache file to write the registry to
     * @param aiEnabled    whether AI is enabled (a disabled AI skips the fetch)
     * @param progressInfo the progress info for the fetch, may be null
     * @return true when a background fetch was scheduled, false otherwise
     */
    public static boolean scheduleIfNeeded(Path cacheFile, boolean aiEnabled, JIPipeProgressInfo progressInfo) {
        if (!aiEnabled) {
            return false;
        }
        if (!needsFetch(cacheFile)) {
            return false;
        }
        if (!scheduled.compareAndSet(false, true)) {
            return false;
        }
        Supplier<List<AcpAgentCatalogEntry>> seam = fetchSeam;
        if (seam != null) {
            // Test seam: run synchronously on the calling thread so the
            // once-per-JVM contract is assertable without sleeps.
            try {
                seam.get();
            } catch (Throwable t) {
                logger.warn("ACP agent catalog init fetch (test seam) failed: {}", t.toString(), t);
            }
            return true;
        }
        Thread fetch = new Thread(() -> {
            try {
                AcpAgentCatalog.loadOrFetch(cacheFile, AcpAgentCatalog.REGISTRY_URI,
                        AcpAgentCatalog.DEFAULT_TIMEOUT, progressInfo);
            } catch (Throwable t) {
                // A failed startup fetch is not fatal: the cache stays
                // missing, the settings page degrades to the debug agent, and
                // the picker's manual refresh can retry. Never rethrow from a
                // background init thread.
                logger.warn("ACP agent catalog init fetch failed: {}", t.toString(), t);
            }
        }, "ACP agent catalog init fetch");
        fetch.setDaemon(true);
        fetch.start();
        return true;
    }

    /**
     * Overrides the fetch body for tests: the given supplier runs in place of
     * the real {@link AcpAgentCatalog#loadOrFetch} (synchronously, on the
     * calling thread) when a fetch is scheduled. Pass null to restore the
     * production body.
     *
     * @param seam the fetch body, or null for the production body
     */
    static void setFetchForTesting(Supplier<List<AcpAgentCatalogEntry>> seam) {
        fetchSeam = seam;
    }

    /**
     * Resets the once-per-JVM guard and the test seam: for tests only, so each
     * test starts from a clean JVM-wide state.
     */
    static void resetForTesting() {
        scheduled.set(false);
        fetchSeam = null;
    }
}
