package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the cache-only parsing of {@link AcpAgentCatalog#loadCached(Path)}: the
 * presence probe (task 15) must read the cache file and never touch the
 * network, so a missing, empty, or corrupt cache file degrades to an empty
 * list rather than throwing or fetching. The catalog's own parse is exercised
 * through a synthetic cache file, so no registry, no network, no environment
 * coupling.
 */
class AcpAgentCatalogLoadCachedTest {

    @TempDir
    Path tempDir;

    @Test
    void loadCachedParsesAValidCacheFile() throws IOException {
        // The registry document shape: a top-level object with an agents array.
        // One npx agent and one binary agent (the binary needs a platform entry
        // with an archiveUrl, cmd, and sha256 to parse; the probe never fetches
        // it, so the values are placeholders).
        String registry = """
                {
                  "agents": [
                    {
                      "id": "agent-npx",
                      "name": "Npx Agent",
                      "version": "1.0.0",
                      "distribution": {
                        "npx": { "package": "@acp/agent-npx" }
                      }
                    },
                    {
                      "id": "agent-binary",
                      "name": "Binary Agent",
                      "version": "2.0.0",
                      "distribution": {
                        "binary": {
                          "platforms": {
                            "linux-x64": {
                              "archive": "https://example.invalid/agent.zip",
                              "cmd": "agent",
                              "sha256": "0000000000000000000000000000000000000000000000000000000000000000"
                            }
                          }
                        }
                      }
                    }
                  ]
                }
                """;
        Path cacheFile = tempDir.resolve("acp-registry.json");
        Files.writeString(cacheFile, registry);

        assertEquals(2, AcpAgentCatalog.loadCached(cacheFile).size());
    }

    @Test
    void loadCachedIsCacheOnly() throws IOException {
        // A corrupt cache file must NOT trigger a fetch (the method is
        // cache-only): it degrades to an empty list rather than throwing or
        // hitting the network.
        Path corrupt = tempDir.resolve("corrupt.json");
        Files.writeString(corrupt, "this is not json {");
        assertTrue(AcpAgentCatalog.loadCached(corrupt).isEmpty());
    }

    @Test
    void loadCachedMissingFileIsEmpty() {
        // A missing cache file degrades to an empty list (no fetch, no throw).
        assertTrue(AcpAgentCatalog.loadCached(tempDir.resolve("does-not-exist.json")).isEmpty());
    }
}
