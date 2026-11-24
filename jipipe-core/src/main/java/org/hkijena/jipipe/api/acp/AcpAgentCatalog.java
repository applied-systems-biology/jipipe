/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichwein-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.api.JIPipeProgressInfo;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The ACP agent catalog: parses the agent client protocol registry document
 * (an object with an {@code agents[]} array) into {@link AcpAgentCatalogEntry
 * entries}, and fetches/caches the registry document.
 * <p>
 * <b>Registry shape:</b> each agent carries an {@code id}, {@code name},
 * {@code version}, and optional {@code description}, {@code repository},
 * {@code icon} fields, plus a {@code distribution} object keyed by kind:
 * {@code npx} ({@code package} + {@code args}), {@code uvx}
 * ({@code package} + {@code args} + optional {@code env}), and
 * {@code binary} (a map of platform key to archive {@code cmd} and
 * {@code sha256}). An agent may declare several kinds at once; the entry
 * keeps them all, and {@link AcpAgentCatalogEntry#distributionKind()} picks
 * the preferred one (binary over npx over uvx).
 * <p>
 * <b>Tolerance:</b> unknown and absent fields are ignored, and a malformed
 * agent object is skipped without failing the whole catalog. A malformed
 * top-level document (not a JSON object, or without an {@code agents} array)
 * is fatal and throws {@link IllegalArgumentException} with a clear message.
 */
public final class AcpAgentCatalog {

    /**
     * The canonical registry document URL (the latest registry version).
     */
    public static final URI REGISTRY_URI = URI.create(
            "https://cdn.agentclientprotocol.com/registry/v1/latest/registry.json");

    /**
     * The default timeout for the registry fetch.
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(15);

    /**
     * A plain Jackson 2 mapper for the registry document. It is not the
     * global {@code JsonUtils} mapper: the catalog records are parsed from
     * JSON trees field by field below, and a plain mapper keeps the parser
     * independent from the global mapper's visibility and module
     * configuration.
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AcpAgentCatalog() {
    }

    /**
     * Parses the registry document into catalog entries, in registry order.
     * A malformed agent object is skipped (the rest of the catalog still
     * parses); a malformed top-level document is fatal.
     *
     * @param json the registry document (the text of {@code registry.json})
     * @return the parsed entries, never null
     * @throws IllegalArgumentException if the top-level document is not a
     *                                  JSON object with an {@code agents}
     *                                  array
     */
    public static List<AcpAgentCatalogEntry> parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (IOException e) {
            throw new IllegalArgumentException("Malformed ACP agent registry JSON: not a JSON document: "
                    + e.getMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Malformed ACP agent registry JSON: expected a top-level object");
        }
        JsonNode agents = root.get("agents");
        if (agents == null || !agents.isArray()) {
            throw new IllegalArgumentException("Malformed ACP agent registry JSON: missing the 'agents' array");
        }
        List<AcpAgentCatalogEntry> entries = new ArrayList<>();
        for (JsonNode agent : agents) {
            AcpAgentCatalogEntry entry = parseAgent(agent);
            if (entry != null) {
                entries.add(entry);
            }
        }
        return entries;
    }

    /**
     * Parses one agent object; returns null when the object is malformed
     * (not an object, or without an id) so the caller can skip it.
     */
    private static AcpAgentCatalogEntry parseAgent(JsonNode agent) {
        if (agent == null || !agent.isObject()) {
            return null;
        }
        String id = textOf(agent, "id");
        if (id == null || id.isBlank()) {
            return null;
        }
        Map<String, AcpAgentDistribution> distributions = parseDistributions(agent.get("distribution"));
        return new AcpAgentCatalogEntry(
                id,
                textOf(agent, "name"),
                textOf(agent, "version"),
                textOf(agent, "description"),
                textOf(agent, "repository"),
                textOf(agent, "icon"),
                distributions);
    }

    /**
     * Parses the {@code distribution} object: each field is a kind whose
     * payload is mapped to an {@link AcpAgentDistribution} carrying that
     * kind. A malformed kind payload is skipped (the other kinds still
     * parse); a binary kind without any platform, or a package kind without
     * a package name, is skipped too, so the preferred-kind lookup never
     * returns an unusable distribution.
     */
    private static Map<String, AcpAgentDistribution> parseDistributions(JsonNode distribution) {
        Map<String, AcpAgentDistribution> result = new LinkedHashMap<>();
        if (distribution == null || !distribution.isObject()) {
            return result;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = distribution.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            AcpAgentDistribution parsed = parseDistribution(field.getKey(), field.getValue());
            if (parsed != null) {
                result.put(field.getKey(), parsed);
            }
        }
        return result;
    }

    /**
     * Maps one distribution kind's payload to a distribution.
     *
     * @param kind   the kind (the field name: {@code npx}, {@code uvx},
     *               {@code binary})
     * @param payload the kind's payload object
     * @return the distribution, or null when the payload is malformed or
     *         carries nothing usable
     */
    private static AcpAgentDistribution parseDistribution(String kind, JsonNode payload) {
        if (payload == null || !payload.isObject()) {
            return null;
        }
        if ("binary".equals(kind)) {
            Map<String, AcpAgentBinary> platforms = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> fields = payload.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                JsonNode platform = field.getValue();
                if (platform == null || !platform.isObject()) {
                    continue;
                }
                String archive = textOf(platform, "archive");
                if (archive == null || archive.isBlank()) {
                    continue;
                }
                platforms.put(field.getKey(), new AcpAgentBinary(archive,
                        textOf(platform, "cmd"), stringListOf(platform, "args"), textOf(platform, "sha256")));
            }
            if (platforms.isEmpty()) {
                return null;
            }
            return new AcpAgentDistribution("binary", null, List.of(), null, platforms);
        }
        // npx / uvx / any package kind: the payload is {package, args, env?}
        String packageName = textOf(payload, "package");
        if (packageName == null || packageName.isBlank()) {
            return null;
        }
        List<String> args = stringListOf(payload, "args");
        Map<String, String> env = new LinkedHashMap<>();
        JsonNode envNode = payload.get("env");
        if (envNode != null && envNode.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = envNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                if (field.getValue() != null && field.getValue().isValueNode()) {
                    env.put(field.getKey(), field.getValue().asText());
                }
            }
        }
        return new AcpAgentDistribution(kind, packageName, args,
                env.isEmpty() ? null : env, Map.of());
    }

    /**
     * @param node  a JSON object node
     * @param field the name of a string array field
     * @return the field's strings, or an empty list when it is absent or not
     *         an array
     */
    private static List<String> stringListOf(JsonNode node, String field) {
        List<String> values = new ArrayList<>();
        JsonNode array = node.get(field);
        if (array != null && array.isArray()) {
            for (JsonNode value : array) {
                if (value != null && value.isTextual()) {
                    values.add(value.asText());
                }
            }
        }
        return values;
    }

    /**
     * Fetches the registry document from the given URI, writes the raw JSON
     * to the cache file (creating parent directories), and returns the
     * parsed entries.
     *
     * @param uri          the registry document URI
     * @param cacheFile    the cache file to write the raw JSON to, or null to
     *                     skip caching
     * @param timeout      the fetch timeout
     * @param progressInfo the progress info, may be null
     * @return the parsed entries
     * @throws IOException on a network or I/O failure (including a
     *                     non-200 response)
     */
    public static List<AcpAgentCatalogEntry> fetch(URI uri, Path cacheFile, Duration timeout, JIPipeProgressInfo progressInfo)
            throws IOException {
        log(progressInfo, "Fetching ACP agent registry from " + uri);
        HttpClient client = HttpClient.newBuilder().connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("ACP agent registry fetch was interrupted", e);
        }
        if (response.statusCode() != 200) {
            throw new IOException("ACP agent registry fetch failed: HTTP " + response.statusCode() + " for " + uri);
        }
        List<AcpAgentCatalogEntry> entries = parse(response.body());
        if (cacheFile != null) {
            Path parent = cacheFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            // Atomic write: a temp file + atomic move, so a crash or two
            // concurrent misses can never leave a torn cache behind (a torn
            // cache would self-heal, but there is no reason to rely on it).
            Path temp = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp-" + System.nanoTime());
            Files.writeString(temp, response.body(), StandardCharsets.UTF_8);
            try {
                Files.move(temp, cacheFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.io.IOException e) {
                // ATOMIC_MOVE across file systems is unsupported: fall back to
                // a plain replace (same directory, so this is unlikely).
                Files.move(temp, cacheFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            log(progressInfo, "Cached ACP agent registry to " + cacheFile);
        }
        return entries;
    }

    /**
     * Returns the cached registry entries when the cache file exists and
     * parses, otherwise fetches the registry (refreshing the cache). A
     * corrupt cache file is not fatal: it is re-fetched.
     *
     * @param cacheFile    the cache file, or null to always fetch
     * @param uri          the registry document URI
     * @param timeout      the fetch timeout
     * @param progressInfo the progress info, may be null
     * @return the cached or freshly fetched entries
     * @throws IOException on a fetch or I/O failure
     */
    public static List<AcpAgentCatalogEntry> loadOrFetch(Path cacheFile, URI uri, Duration timeout,
                                                         JIPipeProgressInfo progressInfo) throws IOException {
        if (cacheFile != null && Files.isRegularFile(cacheFile)) {
            try {
                String cached = Files.readString(cacheFile, StandardCharsets.UTF_8);
                List<AcpAgentCatalogEntry> entries = parse(cached);
                if (!entries.isEmpty()) {
                    log(progressInfo, "Loaded ACP agent registry from cache " + cacheFile);
                    return entries;
                }
            } catch (IOException | IllegalArgumentException e) {
                log(progressInfo, "ACP agent registry cache " + cacheFile + " is unusable ("
                        + e.getMessage() + "); re-fetching");
            }
        }
        return fetch(uri, cacheFile, timeout, progressInfo);
    }

    /**
     * Loads the cached registry entries WITHOUT ever touching the network:
     * the cache file is read and parsed when it exists, and a missing, empty,
     * or corrupt cache degrades to an empty list (it is never re-fetched).
     * This is the only entry point a presence probe may use: probes are
     * consulted on every status query (potentially on the event dispatch
     * thread) and must stay cheap and offline.
     *
     * @param cacheFile the cache file, or null (an empty list)
     * @return the cached entries, never null; empty when the cache is
     *         missing, blank, or unusable
     */
    public static List<AcpAgentCatalogEntry> loadCached(Path cacheFile) {
        if (cacheFile == null || !Files.isRegularFile(cacheFile)) {
            return List.of();
        }
        try {
            // Memoize by (path, mtime, size): probes may be queried on every
            // status query (potentially on the EDT), so re-reading and
            // re-parsing the registry each call would be a hidden hot-path
            // cost. The file's identity is the invalidation: a refreshed
            // cache gets a new timestamp and is re-parsed once. A benign
            // race between two callers just parses twice.
            BasicFileAttributes attrs = Files.readAttributes(cacheFile, BasicFileAttributes.class);
            CacheKey key = new CacheKey(cacheFile.toAbsolutePath().normalize(),
                    attrs.lastModifiedTime().toMillis(), attrs.size());
            CachedParse cachedParse = memoizedParse;
            if (cachedParse != null && cachedParse.key().equals(key)) {
                return cachedParse.entries();
            }
            String cached = Files.readString(cacheFile, StandardCharsets.UTF_8);
            List<AcpAgentCatalogEntry> entries = parse(cached);
            List<AcpAgentCatalogEntry> safe = entries == null ? List.of() : entries;
            memoizedParse = new CachedParse(key, safe);
            return safe;
        } catch (Exception e) {
            // A corrupt or unreadable cache is not fatal: report no cached
            // agents (an empty list), never throw from a read-only probe path.
            return List.of();
        }
    }

    private record CacheKey(Path path, long lastModifiedMillis, long sizeBytes) {
    }

    private record CachedParse(CacheKey key, List<AcpAgentCatalogEntry> entries) {
    }

    private static volatile CachedParse memoizedParse;

    /**
     * @return the text of a string field, or null when absent or not textual
     */
    private static String textOf(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    /**
     * Logs a message unless the progress info is null.
     */
    private static void log(JIPipeProgressInfo progressInfo, String message) {
        if (progressInfo != null) {
            progressInfo.log(message);
        }
    }
}
