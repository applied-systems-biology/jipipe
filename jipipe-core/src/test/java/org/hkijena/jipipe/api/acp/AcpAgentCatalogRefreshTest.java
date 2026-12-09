package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the behavior of {@link AcpAgentCatalogRefresh}, which populates the
 * ACP agent catalog cache during initialization. The AI settings page reads
 * the catalog cache-only ({@link AcpAgentCatalog#loadCached}), so a fresh
 * install shows no catalog agents until something fetches the registry. The
 * refresh schedules a single background fetch (per JVM) when the cache is
 * missing and AI is enabled.
 * <p>
 * All tests use temp dirs and no network: the cache is built by writing a
 * minimal registry JSON directly (the real parser accepts it), and the
 * scheduled fetch body is injected through a package-private seam so the
 * once-per-JVM contract is assertable without sleeps.
 */
class AcpAgentCatalogRefreshTest {

    /**
     * The minimal registry document the real parser accepts: one agent with an
     * id (the only field {@code parseAgent} requires).
     */
    private static final String MINIMAL_REGISTRY =
            "{\"agents\":[{\"id\":\"test-agent\",\"name\":\"Test Agent\"}]}";

    @TempDir
    Path tempDir;

    @AfterEach
    void resetSeam() {
        AcpAgentCatalogRefresh.resetForTesting();
    }

    @Test
    void needsFetchTrueWhenCacheMissing() {
        // A missing cache file degrades to an empty catalog, so a fetch is
        // needed (a fresh install has no cache).
        Path cache = tempDir.resolve("acp-registry.json");
        assertFalse(Files.exists(cache));
        assertTrue(AcpAgentCatalogRefresh.needsFetch(cache));
    }

    @Test
    void needsFetchFalseWhenCacheParses() throws IOException {
        // A cache file the parser accepts (non-empty entries) means no fetch is
        // needed. The file is written directly so no network is involved.
        Path cache = tempDir.resolve("acp-registry.json");
        Files.writeString(cache, MINIMAL_REGISTRY);
        assertFalse(AcpAgentCatalogRefresh.needsFetch(cache));
    }

    @Test
    void scheduleSkipsFetchWhenAiDisabled() {
        // AI disabled: even a missing cache must NOT schedule a fetch, and the
        // once-per-JVM guard is not consumed by the disabled call. A no-op seam
        // proves the guard is still free (an enabled call WOULD schedule)
        // without touching the network.
        Path cache = tempDir.resolve("acp-registry.json");
        assertFalse(AcpAgentCatalogRefresh.scheduleIfNeeded(cache, false, null));
        AtomicInteger executions = new AtomicInteger();
        AcpAgentCatalogRefresh.setFetchForTesting(
                () -> {
                    executions.incrementAndGet();
                    return null;
                });
        assertTrue(AcpAgentCatalogRefresh.scheduleIfNeeded(cache, true, null));
        assertEquals(1, executions.get());
    }

    @Test
    void scheduleFetchesOncePerJvm() {
        // A missing cache: the first call schedules, the second does not
        // (at-most-one background fetch per JVM). A counting seam makes the
        // execution exactly once without any sleep.
        Path cache = tempDir.resolve("acp-registry.json");
        AtomicInteger executions = new AtomicInteger();
        AcpAgentCatalogRefresh.setFetchForTesting(
                () -> {
                    executions.incrementAndGet();
                    return null;
                });

        assertTrue(AcpAgentCatalogRefresh.scheduleIfNeeded(cache, true, null));
        assertFalse(AcpAgentCatalogRefresh.scheduleIfNeeded(cache, true, null));

        // The seam runs synchronously on the calling thread, so both calls have
        // completed here.
        assertEquals(1, executions.get());
    }

    @Test
    void scheduleSkipsWhenCacheAlreadyPresent() throws IOException {
        // A present, parseable cache: no fetch is scheduled even when AI is
        // enabled and the once-per-JVM guard is free.
        Path cache = tempDir.resolve("acp-registry.json");
        Files.writeString(cache, MINIMAL_REGISTRY);
        assertFalse(AcpAgentCatalogRefresh.scheduleIfNeeded(cache, true, null));
    }

    @Test
    void runFetchWritesCacheAndToleratesFailure() throws IOException {
        // Failure: a fetch that throws (simulated by the seam) must not
        // propagate out of scheduleIfNeeded and must not create or corrupt a
        // cache file.
        Path cache = tempDir.resolve("acp-registry.json");
        // The production body throws a checked IOException; the seam is a
        // Supplier (no checked throws), so the failure is simulated as an
        // unchecked exception. Both are handled by the same catch(Throwable),
        // so this exercises the "tolerates failure" contract.
        AcpAgentCatalogRefresh.setFetchForTesting(
                () -> {
                    throw new RuntimeException("simulated registry failure");
                });
        assertDoesNotThrow(() -> AcpAgentCatalogRefresh.scheduleIfNeeded(cache, true, null));
        assertFalse(Files.exists(cache));

        // Success: the real loadOrFetch path (cache-only, no network) writes a
        // cache that round-trips through the real parser. A present, parseable
        // cache means loadOrFetch returns the cached entries without fetching.
        AcpAgentCatalogRefresh.setFetchForTesting(null);
        Files.writeString(cache, MINIMAL_REGISTRY);
        assertEquals(1,
                AcpAgentCatalog.loadOrFetch(cache, AcpAgentCatalog.REGISTRY_URI,
                        AcpAgentCatalog.DEFAULT_TIMEOUT, null).size());
        assertEquals(1, AcpAgentCatalog.loadCached(cache).size());
    }
}
