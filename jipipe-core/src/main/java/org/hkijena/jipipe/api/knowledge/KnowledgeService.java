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

package org.hkijena.jipipe.api.knowledge;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.service.components.JIPipeAIServiceComponent;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.utils.PathUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The protocol-neutral retrieval service over the loaded KDB corpus (design
 * spec 5.5): the lexical lane (inverted index with BM25), the optional vector
 * lane (cosine similarity over an injectable embedder), and the relation lane
 * (one-hop ENTRY_REF expansion) fused with reciprocal rank fusion, followed by
 * the deterministic re-rank.
 * <p>
 * The service is immutable once constructed and holds no render-time state:
 * the corpus index does not change, and everything that varies at runtime
 * (node display names, deprecation state) is resolved later at render time.
 * This class is instantiable with an injected corpus; tests construct their
 * own instance, and the process-wide wiring is a separate concern.
 * <p>
 * The re-rank order is deterministic: the version drop, then the domain and
 * kind filters, then the fused score descending with the entry key ascending
 * as the stable tiebreak. The deprecated-node penalty is a later concern
 * (it needs registry access) and is not applied here.
 */
public final class KnowledgeService {

    private static final Logger LOGGER = LoggerFactory.getLogger(KnowledgeService.class);

    /**
     * The pinned corpus version that {@code untilVersion} is compared
     * against. The constant is deliberately not the running application
     * version, so search results are time-stable.
     */
    public static final String CORPUS_VERSION = "6.0.0";

    /**
     * The lane id of the lexical lane (inverted index with BM25).
     */
    public static final String LANE_LEXICAL = "lexical";

    /**
     * The lane id of the relation lane (one-hop ENTRY_REF expansion).
     */
    public static final String LANE_RELATION = "relation";

    /**
     * The lane id of the vector lane (cosine similarity over embeddings).
     */
    public static final String LANE_VECTOR = "vector";

    /**
     * The canonical lane order of a result's lane set: lexical, vector,
     * relation. Every {@link KnowledgeResult} carries its lanes in this
     * order, and the artifact snapshot writes them in this order, so the
     * persisted bytes do not depend on the iteration order of an internal
     * {@code Set} (which the JDK does not guarantee across JVMs). Any lane
     * id outside the canonical list is appended after it, in the iteration
     * order of the given set (deterministic: the fusion builds ordered
     * sets).
     */
    private static final List<String> CANONICAL_LANE_ORDER =
            List.of(LANE_LEXICAL, LANE_VECTOR, LANE_RELATION);

    /**
     * The reciprocal rank fusion constant.
     */
    static final double RRF_K = 60.0;

    /**
     * How deep the lexical lane ranks before fusion. Wider than the usual
     * result limit, so fusion and the re-rank filters keep material.
     */
    static final int LANE_TOP_K = 50;

    /**
     * The classpath location of the packaged corpus root (design spec 5.1).
     * A constant string literal: it is the packaged resource path.
     */
    static final String PACKAGED_CORPUS_LOCATION = "/org/hkijena/jipipe/ai/kdb/entries";

    /**
     * The classpath location of the curated queries resource (design spec
     * 5.8), the sibling of the packaged corpus root. A constant string
     * literal: it is the packaged resource path.
     */
    static final String CURATED_QUERIES_LOCATION = "/org/hkijena/jipipe/ai/kdb/curated-queries.json";

    /**
     * The retrieval artifact file name inside the embedding model bundle
     * directory (design spec 5.7): the file the packaging step writes and
     * the serving gate loads.
     */
    static final String BUNDLE_ARTIFACT_NAME = "kdb-index.json";

    /**
     * The file system root of the unpacked corpus entries below the
     * temporary directory (jar deployments only; the curated queries
     * resource is unpacked next to it).
     */
    private static volatile Path unpackedPackagedCorpus;

    /**
     * The process-wide singleton over the packaged corpus (design spec
     * 5.5.1). Volatile plus a synchronized slow path: the corpus index is
     * built exactly once per process, and every reader either sees null
     * (first use) or a fully constructed, immutable service.
     */
    private static volatile KnowledgeService instance;

    private final Map<String, KdbEntry> entriesByKey;
    private final KdbLexicalIndex lexicalIndex;
    private final KdbEntryGraph graph;
    private final KdbVectorLane vectorLane;
    private final KdbRenderer renderer;

    /**
     * Creates a service over the loaded corpus without a vector lane. The
     * list is not modified; the derived indexes are immutable once built.
     *
     * @param entries the loaded corpus entries
     */
    public KnowledgeService(List<KdbEntry> entries) {
        this(entries, null);
    }

    /**
     * Creates a service over the loaded corpus with an optional vector lane.
     * The list is not modified; the derived indexes are immutable once built.
     *
     * @param entries    the loaded corpus entries
     * @param vectorLane the vector lane, or null when no embedding model is
     *                   configured (the results are then lexical and relation
     *                   only, indistinguishable from the two-lane service)
     */
    public KnowledgeService(List<KdbEntry> entries, KdbVectorLane vectorLane) {
        this(entries, KdbLexicalIndex.build(entries), new KdbEntryGraph(entries), vectorLane);
    }

    /**
     * Creates a service over the given, pre-computed state: the lexical
     * index and the entry graph are taken as-is instead of being built from
     * the entries. This is the artifact-serving seam (design spec 5.7): the
     * packaged service passes the index rebuilt from the bundle artifact's
     * token streams, which replaces the startup indexing cost.
     * <p>
     * Package-private on purpose: nothing outside the artifact-serving path
     * constructs a service over foreign state. The caller guarantees that
     * the index and the graph describe the given entries (the serving gate
     * verifies the artifact's corpus hash and edge list before calling); a
     * mismatching index silently changes what the service finds, which is
     * exactly the artifact-governs behavior.
     *
     * @param entries      the loaded corpus entries (the search-time source
     *                     of the entry payloads and the key map)
     * @param lexicalIndex the lexical index over the entries, typically
     *                     rebuilt from the artifact's token streams
     * @param graph        the entry graph over the entries
     * @param vectorLane   the vector lane, or null when no embedding model
     *                     is configured
     */
    KnowledgeService(List<KdbEntry> entries, KdbLexicalIndex lexicalIndex, KdbEntryGraph graph,
                     KdbVectorLane vectorLane) {
        this.entriesByKey = new LinkedHashMap<>();
        for (KdbEntry entry : entries) {
            entriesByKey.put(entry.getEntryKey(), entry);
        }
        this.lexicalIndex = lexicalIndex;
        this.graph = graph;
        this.vectorLane = vectorLane;
        // The render time joins are live (design spec 5.5.1): the payload
        // renderer resolves node facts from the registry per lookup and takes
        // the next steps from this service's graph.
        this.renderer = new KdbRenderer(KdbRenderer.liveRegistryResolver(), graph::neighbors);
    }

    /**
     * The process-wide service over the packaged corpus (design spec 5.5.1):
     * constructed lazily on the first call and immutable afterwards. The
     * corpus (entries plus inverted index plus entry graph) is build-time
     * constant and ships inside the jipipe-core resources, so it is loaded
     * from the classpath, never from a file system location; the render-time
     * joins stay live by construction. The optional vector lane is wired when
     * JIPipe is instantiated and an embedding model is configured and ready;
     * without one, the service serves the lexical and relation lanes only.
     * Neither the corpus load nor the lane wiring forces AI initialization.
     *
     * @return the process-wide service
     */
    public static KnowledgeService getInstance() {
        KnowledgeService local = instance;
        if (local == null) {
            synchronized (KnowledgeService.class) {
                local = instance;
                if (local == null) {
                    local = createPackagedService();
                    instance = local;
                }
            }
        }
        return local;
    }

    /**
     * Replaces the process-wide singleton, or restores the lazy packaged
     * singleton by passing {@code null}. Test support only: the automation
     * operations tests install a fixture corpus so they do not depend on the
     * packaged corpus content. Never call this in production code paths:
     * the production lifecycle is construct once, and the corpus index is
     * immutable once loaded (design spec 5.5.1).
     *
     * @param replacement the replacement service, or null to reset
     */
    public static void setInstanceForTests(KnowledgeService replacement) {
        instance = replacement;
    }

    /**
     * Builds the packaged service: the corpus entries from the classpath
     * root plus the optional vector lane.
     * <p>
     * When the embedding model bundle carries a retrieval artifact ({@code
     * kdb-index.json}, design spec 5.7), the artifact is served instead of
     * rebuilding the lexical index: the artifact loads, its corpus hash
     * matches the in-memory content hash of the loaded entries plus the
     * curated queries (ruling 3, 2026-12-10), and its declared edges match
     * the graph rebuilt from the entries. On a match the index comes from
     * the artifact's token streams and the graph from the entries (equal by
     * the edge check).
     * <p>
      * The knowledge base never hard-fails at runtime: every artifact problem
     * (no bundle, absent or unloadable file, missing curated queries, hash,
     * document key, or edge mismatch) degrades to the live in-memory build.
     * The live build is silent on the normal dev path (no bundle artifact);
     * an artifact that was found but rejected (it does not load, or it does
     * not match the corpus) logs one warning naming why ({@link
     * #servingWarning}). The match itself is decided by the pure {@link
     * #selectServing}; this composition owns the classpath and bundle reads
     * only.
     */
    private static KnowledgeService createPackagedService() {
        List<KdbEntry> entries = new KdbEntryLoader().loadAll(packagedCorpusRoot()).getEntries();
        KdbVectorLane vectorLane = packagedVectorLane(entries);
        Optional<Path> artifactPath = bundleArtifactPath();
        if (artifactPath.isEmpty()) {
            // No candidate at all: the silent development path (no bundle,
            // or the bundle resolution failed).
            return new KnowledgeService(entries, vectorLane);
        }
        // A candidate exists: the ENTIRE artifact path is fail-soft with a
        // named cause. Every problem (the curated resource, the load, the
        // decision, or the construction of the artifact-backed service)
        // becomes a rejected decision, one warning naming the cause, and a
        // live-build fallback; nothing is silently dropped (ruling of
        // 2026-12-10, round 4).
        ServingDecision decision;
        try {
            decision = decideServing(entries, artifactPath.get());
        } catch (Exception decisionFailure) {
            // decideServing must not throw; this is defense in depth.
            decision = ServingDecision.liveBuild(ServingReason.IO_ERROR, describe(decisionFailure));
        }
        if (decision.servesArtifact()) {
            try {
                return new KnowledgeService(entries,
                        KdbLexicalIndex.fromTokenStreams(decision.documentTokens()),
                        new KdbEntryGraph(entries), vectorLane);
            } catch (Exception constructionFailure) {
                decision = ServingDecision.liveBuild(ServingReason.IO_ERROR,
                        describe(constructionFailure));
            }
        }
        String warning = servingWarning(decision.reason(), decision.detail());
        if (warning != null) {
            LOGGER.warn(warning);
        }
        return new KnowledgeService(entries, vectorLane);
    }

    /**
     * The human-readable cause of a failure for a decision detail.
     */
    private static String describe(Throwable failure) {
        return failure.getMessage() != null ? failure.getMessage() : failure.toString();
    }

    /**
     * The serving decision for one bundle artifact candidate: the curated
     * queries are loaded here, the load outcome (absent, loaded, or
     * rejected with a cause) becomes the decision, and nothing is silently
     * dropped: a load that throws is a rejection with the exception message
     * in the detail, and any failure on the way (the curated resource
     * included) becomes a rejected decision with its cause (ruling of
     * 2026-12-10, rounds 3 and 4). This method must not throw.
     * Package-private so the tests can pin the composition-level mapping.
     *
     * @param entries      the loaded corpus entries
     * @param artifactPath the bundle artifact path (the file may be absent
     *                     or unusable; the outcome classifies it)
     * @return the serving decision, never a throw
     */
    static ServingDecision decideServing(List<KdbEntry> entries, Path artifactPath) {
        try {
            List<KdbCuratedQueries.KdbCuratedQuery> curated = curatedLoader.get();
            KdbRetrievalArtifact.LoadOutcome outcome;
            try {
                outcome = KdbRetrievalArtifact.load(artifactPath);
            } catch (Exception loadFailure) {
                // Defense in depth: load never throws by contract, so a
                // throw is an unexpected environment problem; it is a
                // rejection with the message, never a silent degradation.
                outcome = new KdbRetrievalArtifact.LoadOutcome.Rejected(
                        KdbRetrievalArtifact.RejectReason.IO_ERROR, describe(loadFailure));
            }
            return switch (outcome) {
                case KdbRetrievalArtifact.LoadOutcome.Loaded(KdbRetrievalArtifact.Artifact artifact) ->
                        selectServing(entries, curated, artifact);
                case KdbRetrievalArtifact.LoadOutcome.Rejected(
                        KdbRetrievalArtifact.RejectReason reason, String detail) ->
                        ServingDecision.liveBuild(servingReasonOf(reason), detail);
                case KdbRetrievalArtifact.LoadOutcome.Absent absent ->
                        ServingDecision.liveBuild(ServingReason.ABSENT, null);
            };
        } catch (Exception failure) {
            // The curated resource load, or anything else on the way: a
            // rejected decision with the cause, never a silent degradation.
            return ServingDecision.liveBuild(ServingReason.IO_ERROR, describe(failure));
        }
    }

    /**
     * The curated query loader, an injectable seam for tests: the
     * production value loads the packaged resource. Tests substitute it to
     * simulate an unreadable curated resource and observe the rejected
     * decision. Package-private: only the serving tests touch this.
     */
    static Supplier<List<KdbCuratedQueries.KdbCuratedQuery>> curatedLoader =
            () -> KdbCuratedQueries.loadResource(CURATED_QUERIES_LOCATION);

    /**
     * The serving reason of a load-level rejection reason: the constants
     * are deliberately parallel so a broken package's cause survives into
     * the decision and its warning.
     */
    private static ServingReason servingReasonOf(KdbRetrievalArtifact.RejectReason reason) {
        return switch (reason) {
            case UNSUPPORTED_FORMAT -> ServingReason.UNSUPPORTED_FORMAT;
            case MALFORMED_JSON -> ServingReason.MALFORMED_JSON;
            case IO_ERROR -> ServingReason.IO_ERROR;
            case DUPLICATE_DOCUMENT_KEY -> ServingReason.DUPLICATE_DOCUMENT_KEY;
            case NOT_A_REGULAR_FILE -> ServingReason.NOT_A_REGULAR_FILE;
            case STRUCTURAL -> ServingReason.STRUCTURAL;
        };
    }

    /**
     * The retrieval artifact file of the embedding model bundle: the bundle
     * directory's {@link #BUNDLE_ARTIFACT_NAME}, when a bundle is
     * configured. The optional carries the candidate path whenever a bundle
     * directory is configured, whether or not the file exists or is usable:
     * classifying the file state (absent, regular, present but not a
     * regular file) is the load's and the decision's job, so a path that
     * exists but is not a regular file is a found-but-rejected artifact
     * instead of a silently absent one (ruling of 2026-12-10, round 3).
     * Empty when no bundle is configured or the bundle resolution fails; it
     * never throws. Mirrors the bundle resolution of {@link
     * #packagedVectorLane(List)}.
     */
    static Optional<Path> bundleArtifactPath() {
        try {
            var bundleDir = org.hkijena.jipipe.api.ai.EmbeddingModelBundle.resolveBundleDir();
            if (bundleDir.isPresent()) {
                return Optional.of(bundleDir.get().resolve(BUNDLE_ARTIFACT_NAME));
            }
        } catch (Throwable ignored) {
            // The bundle is optional: the service degrades to the live build.
        }
        return Optional.empty();
    }

    /**
     * The possible outcomes of the artifact serving gate. The set
     * distinguishes a genuinely absent artifact (the normal development
     * path, silent) from an artifact that was found but rejected (a broken
     * package, one warning naming why). The load-level rejection reasons
     * mirror {@link KdbRetrievalArtifact.RejectReason} so a broken
     * package's cause survives into the decision and its warning.
     */
    enum ServingReason {
        /**
         * The artifact matches the corpus: its token streams are served.
         */
        MATCH,
        /**
         * No artifact was loaded: no bundle carries one, or the file is
         * absent. The normal development path, silent.
         */
        ABSENT,
        /**
         * The artifact file is present but its format marker differs from
         * the expected one.
         */
        UNSUPPORTED_FORMAT,
        /**
         * The artifact file is present but does not parse as JSON.
         */
        MALFORMED_JSON,
        /**
         * The artifact file is present but could not be read.
         */
        IO_ERROR,
        /**
         * The artifact file is present but two document entries carry the
         * same entry key.
         */
        DUPLICATE_DOCUMENT_KEY,
        /**
         * The artifact path exists but is not a regular file (a directory
         * or special file placed at the artifact name).
         */
        NOT_A_REGULAR_FILE,
        /**
         * The artifact file is present but is structurally unusable (a
         * missing or wrong-typed header field or body section).
         */
        STRUCTURAL,
        /**
         * The artifact was found but its corpus hash differs from the
         * loaded corpus.
         */
        HASH_MISMATCH,
        /**
         * The artifact was found but its document key set does not equal
         * the loaded corpus's entry key set exactly (a missing, extra, or
         * duplicated document).
         */
        DOCUMENT_KEY_MISMATCH,
        /**
         * The artifact was found but its declared relation edges differ
         * from the graph rebuilt over the entries.
         */
        EDGE_MISMATCH
    }

    /**
     * The warning text for a serving decision that rejects a found
     * artifact, or null when the outcome stays silent: a genuinely absent
     * artifact is the normal development path and a served artifact needs
     * no warning. Every rejected artifact warns what is wrong with it, and
     * the message includes the specific cause detail, so a duplicate
     * document payload reads differently from a malformed or
     * wrong-format file.
     *
     * @param reason the serving decision's reason
     * @param detail the cause detail (may be null)
     * @return the warning text, or null when the outcome is silent
     */
    static String servingWarning(ServingReason reason, String detail) {
        String cause = detail == null || detail.isEmpty() ? String.valueOf(reason)
                : reason + ": " + detail;
        return switch (reason) {
            case HASH_MISMATCH, DOCUMENT_KEY_MISMATCH, EDGE_MISMATCH ->
                    "KDB bundle artifact does not match the packaged corpus (" + cause
                            + "); serving a live rebuild";
            case UNSUPPORTED_FORMAT, MALFORMED_JSON, IO_ERROR, DUPLICATE_DOCUMENT_KEY,
                    NOT_A_REGULAR_FILE, STRUCTURAL ->
                    "KDB bundle artifact cannot be served (" + cause + "); serving a live rebuild";
            default -> null;
        };
    }

    /**
     * The serving decision of the retrieval artifact gate: either the
     * artifact state is served (with the token streams the lexical index is
     * rebuilt from) or the service falls back to the live in-memory build.
     * A live-build decision carries no token streams; a rejected decision
     * carries the human-readable cause detail that the warning includes.
     *
     * @param reason         why the artifact is served or rejected
     * @param detail         the cause detail for a rejected decision, null
     *                       otherwise
     * @param documentTokens the artifact's per-document token streams for a
     *                       {@link ServingReason#MATCH}, null otherwise
     */
    record ServingDecision(ServingReason reason, String detail,
                           Map<String, List<String>> documentTokens) {

        static ServingDecision artifactServed(Map<String, List<String>> documentTokens) {
            return new ServingDecision(ServingReason.MATCH, null, documentTokens);
        }

        static ServingDecision liveBuild(ServingReason reason, String detail) {
            return new ServingDecision(reason, detail, null);
        }

        boolean servesArtifact() {
            return reason == ServingReason.MATCH;
        }
    }

    /**
     * The pure selection logic of the artifact serving gate (design spec
     * 5.7): decides whether the packaged service serves the artifact's state
     * or falls back to the live in-memory build. Pure: the graph and its
     * edges are rebuilt from the entries and the corpus hash is computed
     * from the entries plus the curated queries; nothing is read from the
     * classpath or the file system.
     * <p>
     * A null artifact (an absent artifact; a load failure is decided at the
     * composition level, which routes it to a rejected outcome with a
     * warning) selects the live build with
     * {@link ServingReason#ABSENT}, silently. The corpus hash is checked
     * first, then the document key set: the hash
     * covers the corpus state, never the stored payload, so an artifact
     * whose document set does not equal the loaded corpus's entry key set
     * exactly (a missing, extra, or duplicated document) is a mismatching
     * artifact and rebuilds live. A doubly mismatching artifact reports the
     * hash, not the key set or the edges.
     *
     * @param entries        the loaded corpus entries
     * @param curatedQueries the parsed curated queries the corpus hash covers
     * @param artifact       the loaded retrieval artifact, or null when none
     *                       is available
     * @return the serving decision
     */
    static ServingDecision selectServing(List<KdbEntry> entries,
                                         List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries,
                                         KdbRetrievalArtifact.Artifact artifact) {
        if (artifact == null) {
            return ServingDecision.liveBuild(ServingReason.ABSENT, null);
        }
        String expectedHash = KdbRetrievalArtifactGenerator.corpusContentHash(entries, curatedQueries);
        if (!artifact.header().corpusHash().equals(expectedHash)) {
            return ServingDecision.liveBuild(ServingReason.HASH_MISMATCH,
                    "the artifact hash " + artifact.header().corpusHash()
                            + " does not match the corpus hash " + expectedHash);
        }
        // The header hash cannot vouch for the payload's completeness: the
        // hash covers the corpus, never the stored document key set. An
        // artifact missing a document (or carrying an extra one) would serve
        // an index with a silently absent entry. The key set must equal the
        // loaded corpus's key set exactly; a difference is a corpus-state
        // mismatch of its own kind and rebuilds live with a warning.
        Set<String> corpusKeys = entryKeySet(entries);
        Set<String> artifactKeys = artifact.documentTokens().keySet();
        if (!artifactKeys.equals(corpusKeys)) {
            Set<String> missing = new LinkedHashSet<>(corpusKeys);
            missing.removeAll(artifactKeys);
            Set<String> extra = new LinkedHashSet<>(artifactKeys);
            extra.removeAll(corpusKeys);
            return ServingDecision.liveBuild(ServingReason.DOCUMENT_KEY_MISMATCH,
                    (missing.isEmpty() ? "" : "missing documents " + missing)
                            + (missing.isEmpty() || extra.isEmpty() ? "" : ", ")
                            + (extra.isEmpty() ? "" : "unexpected documents " + extra));
        }
        if (!artifact.edges().equals(new KdbEntryGraph(entries).edges())) {
            return ServingDecision.liveBuild(ServingReason.EDGE_MISMATCH,
                    "the declared edge list differs from the graph rebuilt over the entries");
        }
        return ServingDecision.artifactServed(artifact.documentTokens());
    }

    /**
     * The entry key set of the loaded corpus, in entry order, with
     * duplicates collapsed: the key space the artifact's document set must
     * equal exactly.
     */
    private static Set<String> entryKeySet(List<KdbEntry> entries) {
        Set<String> keys = new LinkedHashSet<>();
        for (KdbEntry entry : entries) {
            keys.add(entry.getEntryKey());
        }
        return keys;
    }

    /**
     * The packaged corpus root as a file system path, usable with
     * {@link KdbEntryLoader#loadAll(Path)}: the resource directory itself
     * when the classpath carries it as files (development, tests in the
     * reactor), or the tree unpacked once into a temporary directory when it
     * ships inside the jipipe-core jar (the loader walks file system paths).
     * Mirrors the classpath approach of the launcher gate support class
     * {@code KdbProductionCorpus}. Public for the headless {@code
     * build-embedding-db} command, which pre-calculates the corpus vectors
     * from exactly this tree.
     */
    public static Path packagedCorpusRoot() {
        URL url = KnowledgeService.class.getResource(PACKAGED_CORPUS_LOCATION);        if (url == null) {
            throw new IllegalStateException("The packaged KDB corpus root is missing from the classpath: "
                    + PACKAGED_CORPUS_LOCATION);
        }
        if ("file".equals(url.getProtocol())) {
            try {
                return Paths.get(url.toURI());
            } catch (URISyntaxException e) {
                throw new IllegalStateException("The packaged KDB corpus root is not a file system path", e);
            }
        }
        return unpackPackagedCorpus(url);
    }

    /**
     * Unpacks the packaged KDB resources from the jipipe-core jar into a
     * temporary directory, exactly once per process: the entries tree plus
     * its sibling curated-queries.json (the corpus root's parent, so a jar
     * deployment unpacks the same resource neighborhood the file layout
     * has).
     */
    private static synchronized Path unpackPackagedCorpus(URL url) {
        if (unpackedPackagedCorpus != null) {
            return unpackedPackagedCorpus;
        }
        try {
            File jarFile = new File(((JarURLConnection) url.openConnection()).getJarFileURL().toURI());
            Path tempRoot = Files.createTempDirectory("jipipe-kdb-corpus");
            tempRoot.toFile().deleteOnExit();
            // The prefix is the packaged KDB root (the corpus location's
            // parent directory), so the entries tree and the curated
            // queries resource are both unpacked.
            String prefix = PACKAGED_CORPUS_LOCATION.substring(1, PACKAGED_CORPUS_LOCATION.lastIndexOf('/') + 1);
            try (JarFile jar = new JarFile(jarFile)) {
                Enumeration<JarEntry> jarEntries = jar.entries();
                while (jarEntries.hasMoreElements()) {
                    JarEntry jarEntry = jarEntries.nextElement();
                    String name = jarEntry.getName();
                    if (jarEntry.isDirectory() || !name.startsWith(prefix)) {
                        continue;
                    }
                    Path target = tempRoot.resolve(name.substring(prefix.length()));
                    Files.createDirectories(target.getParent());
                    try (InputStream in = jar.getInputStream(jarEntry)) {
                        Files.copy(in, target);
                    }
                }
            }
            // The corpus root stays the entries tree; the curated queries
            // live next to it inside the temporary directory.
            unpackedPackagedCorpus = tempRoot.resolve("entries");
            return unpackedPackagedCorpus;
        } catch (IOException | URISyntaxException e) {
            throw new IllegalStateException("The packaged KDB corpus root could not be unpacked from " + url, e);
        }
    }

    /**
     * The optional vector lane of the packaged service: wired when AI is
     * enabled, JIPipe is instantiated and an embedding model is configured
     * and ready, using the
     * AI service component's synchronous embed operation and a cache
     * directory below the JIPipe user directory. Never called before JIPipe
     * exists, so the service construction never forces AI initialization; a
     * lane whose embed calls fail degrades to an empty ranking by contract,
     * so the fusion keeps the other two lanes.
     */
    private static KdbVectorLane packagedVectorLane(List<KdbEntry> entries) {
        if (!JIPipe.isInstantiated()) {
            return null;
        }
        if (!AIApplicationSettings.getInstance().isEnableAI()) {
            return null;
        }
        JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
        if (!aiService.hasConfiguredAndReadyEmbeddingModel()) {
            return null;
        }
        // The synchronized wrapper serializes KDB lane calls against each
        // other: MCP operations run on endpoint threads, so two searches
        // could reach this lane concurrently. embedNow itself is documented
        // queue-thread-only, and concurrent embed-queue users are outside
        // this wrapper's guarantee.
        Function<String, float[]> embedder = text -> {
            synchronized (aiService) {
                return aiService.embedNow(text);
            }
        };
        // The distribution's pre-computed entry vectors: release packages ship
        // the corpus vectors in the embedding model bundle's kdb-embeddings
        // directory, so a fresh install never computes entry vectors (the
        // embedding CPU spike of the blob-analysis agent session). A dev build
        // without the bundle directory falls back to JIT computation.
        Path bundleVectorDir = null;
        try {
            var bundleDir = org.hkijena.jipipe.api.ai.EmbeddingModelBundle.resolveBundleDir();
            if (bundleDir.isPresent()) {
                Path candidate = bundleDir.get().resolve("kdb-embeddings");
                if (java.nio.file.Files.isDirectory(candidate)) {
                    bundleVectorDir = candidate;
                }
            }
        } catch (Throwable ignored) {
            // The bundle is optional: the lane degrades to JIT computation.
        }
        return new KdbVectorLane(entries, embedder, embeddingCacheDir(aiService.getModelId()), bundleVectorDir);
    }

    /**
     * The vector cache directory: {@code ai-knowledge-embeddings/kdb} below
     * the JIPipe user directory, with the model id as a subdirectory when it
     * is cheaply obtainable (the loaded model reports it; a model that is
     * configured but not yet started does not, so the flat directory is used
     * and documented here). Distinct model directories keep vectors of
     * different embedding models apart.
     */
    private static Path embeddingCacheDir(String modelId) {
        Path base = PathUtils.getJIPipeUserDir().resolve("ai-knowledge-embeddings").resolve("kdb");
        if (modelId == null || modelId.isBlank()) {
            return base;
        }
        return base.resolve(sanitizeModelId(modelId));
    }

    /**
     * Reduces a model id to a single, safe path segment.
     */
    private static String sanitizeModelId(String modelId) {
        StringBuilder sanitized = new StringBuilder();
        for (char character : modelId.trim().toLowerCase(Locale.ROOT).toCharArray()) {
            sanitized.append(Character.isLetterOrDigit(character) || character == '-' || character == '.'
                    ? character : '-');
        }
        String result = sanitized.toString();
        return result.isBlank() ? "default" : result;
    }

    /**
     * Searches the corpus: the lexical lane ranks the query, the optional
     * vector lane ranks it by embedding similarity, the relation lane
     * expands the hits of both retrieval lanes by one hop through ENTRY_REF,
     * and reciprocal rank fusion (k = 60) merges the rankings. The re-rank
     * then drops entries whose version qualifiers exclude the pinned
     * corpus version (an untilVersion below it, or a sinceVersion above
     * it), applies the exact-match filters, and orders by fused
     * score descending with the entry key ascending as the stable tiebreak.
     *
     * @param query       the search query (null or blank yields nothing)
     * @param domainFilter exact match against the {@link KdbDomain} id, or
     *                    null or blank for no filter
     * @param kindFilter  exact match against the {@link KdbEntryKind} id, or
     *                    null or blank for no filter
     * @param limit       the maximum number of results; non-positive yields
     *                    nothing
     * @return the fused, re-ranked results
     */
    public List<KnowledgeResult> searchKnowledge(String query, String domainFilter, String kindFilter, int limit) {
        if (query == null || query.isBlank() || limit <= 0) {
            return List.of();
        }
        // Lane 1: the lexical ranking. Lane 2: the vector ranking (empty
        // when no lane is configured; the lane itself degrades to empty when
        // its embedder fails). Lane 3: the one-hop ENTRY_REF expansion of the
        // lane 1 and lane 2 hits, ranked in discovery order (lexical rank of
        // the source, then neighbor order, then vector rank of the source).
        // Both retrieval lanes run over the full corpus; the version drop is
        // a re-rank stage and happens after fusion.
        List<KdbLexicalIndex.ScoredEntry> lexical = lexicalIndex.search(query, LANE_TOP_K);
        List<KdbVectorLane.ScoredEntry> vector = vectorLane == null
                ? List.of()
                : vectorLane.search(query, LANE_TOP_K);
        List<String> relationRanked = new ArrayList<>();
        Set<String> relationSeen = new LinkedHashSet<>();
        for (KdbLexicalIndex.ScoredEntry hit : lexical) {
            for (RelatedEntry neighbor : graph.neighbors(hit.entryKey())) {
                if (relationSeen.add(neighbor.entryKey())) {
                    relationRanked.add(neighbor.entryKey());
                }
            }
        }
        for (KdbVectorLane.ScoredEntry hit : vector) {
            for (RelatedEntry neighbor : graph.neighbors(hit.entryKey())) {
                if (relationSeen.add(neighbor.entryKey())) {
                    relationRanked.add(neighbor.entryKey());
                }
            }
        }
        // Reciprocal rank fusion with 1-based ranks: an entry in several
        // lanes collects every contribution.
        Map<String, Double> fusedScores = new LinkedHashMap<>();
        Map<String, Set<String>> lanesByEntry = new LinkedHashMap<>();
        for (int rank = 0; rank < lexical.size(); rank++) {
            String entryKey = lexical.get(rank).entryKey();
            fusedScores.merge(entryKey, 1.0 / (RRF_K + rank + 1), Double::sum);
            lanesByEntry.computeIfAbsent(entryKey, key -> new LinkedHashSet<>()).add(LANE_LEXICAL);
        }
        for (int rank = 0; rank < relationRanked.size(); rank++) {
            String entryKey = relationRanked.get(rank);
            fusedScores.merge(entryKey, 1.0 / (RRF_K + rank + 1), Double::sum);
            lanesByEntry.computeIfAbsent(entryKey, key -> new LinkedHashSet<>()).add(LANE_RELATION);
        }
        for (int rank = 0; rank < vector.size(); rank++) {
            String entryKey = vector.get(rank).entryKey();
            fusedScores.merge(entryKey, 1.0 / (RRF_K + rank + 1), Double::sum);
            lanesByEntry.computeIfAbsent(entryKey, key -> new LinkedHashSet<>()).add(LANE_VECTOR);
        }
        // Deterministic re-rank: version drop, filters, score, stable
        // tiebreak.
        List<KnowledgeResult> results = new ArrayList<>();
        for (Map.Entry<String, Double> fused : fusedScores.entrySet()) {
            KdbEntry entry = entriesByKey.get(fused.getKey());
            if (entry == null || isVersionDropped(entry)) {
                continue;
            }
            if (domainFilter != null && !domainFilter.isBlank()
                    && !entry.getDomain().getId().equals(domainFilter)) {
                continue;
            }
            if (kindFilter != null && !kindFilter.isBlank()
                    && !entry.getKind().getId().equals(kindFilter)) {
                continue;
            }
            results.add(new KnowledgeResult(fused.getKey(), fused.getValue(),
                    canonicalLaneSet(lanesByEntry.get(fused.getKey()))));
        }
        results.sort(Comparator.comparingDouble(KnowledgeResult::score).reversed()
                .thenComparing(KnowledgeResult::entryKey));
        if (results.size() <= limit) {
            return results;
        }
        return new ArrayList<>(results.subList(0, limit));
    }

    /**
     * Resolves an entry by key with its rendered agent facing text: the
     * structured corpus entry plus the render (design spec 5.5). The node
     * facts in the rendered part are resolved from the live registry per
     * lookup, so the payload reflects the current deprecation and successor
     * state, never a cached one. Independent of search visibility: an entry
     * that the version drop hides from search stays resolvable here for
     * provenance.
     *
     * @param entryKey the entry key
     * @return the payload, or empty for an unknown key
     */
    public Optional<KnowledgeEntryPayload> getKnowledgeEntry(String entryKey) {
        KdbEntry entry = entriesByKey.get(entryKey);
        if (entry == null) {
            return Optional.empty();
        }
        return Optional.of(new KnowledgeEntryPayload(entry, renderer.render(entry, KdbRenderer.DEFAULT_MAX_TOKENS)));
    }

    /**
     * Resolves the structured corpus entry by key, without rendering.
     *
     * @param entryKey the entry key
     * @return the entry, or empty for an unknown key
     */
    public Optional<KdbEntry> getKnowledgeEntryRaw(String entryKey) {
        return Optional.ofNullable(entriesByKey.get(entryKey));
    }

    /**
     * Lists the domains of the corpus with their entry counts, in the
     * declaration order of the closed domain set. Domains without entries
     * are not listed.
     *
     * @return the domain infos
     */
    public List<DomainInfo> listKnowledgeDomains() {
        List<DomainInfo> domains = new ArrayList<>();
        for (KdbDomain domain : KdbDomain.values()) {
            long entryCount = entriesByKey.values().stream()
                    .filter(entry -> entry.getDomain() == domain)
                    .count();
            if (entryCount > 0) {
                domains.add(new DomainInfo(domain.getId(), displayLabel(domain.getId()), entryCount));
            }
        }
        return domains;
    }

    /**
     * The lane set of a result in the canonical lane order (lexical,
     * vector, relation): an insertion-ordered unmodifiable set, so
     * iterating it yields the lanes in that fixed order. The canonical order
     * is what makes a rendered lane list byte-stable across JVMs.
     *
     * @param lanes the contributing lanes (null treated as empty)
     * @return the lanes as an ordered, unmodifiable set in canonical order
     */
    static Set<String> canonicalLaneSet(Set<String> lanes) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(canonicalLanes(lanes)));
    }

    /**
     * The given lanes as an ordered list in the canonical lane order
     * (lexical, vector, relation); lanes outside the canonical list follow
     * in the given set's iteration order. Used by the artifact snapshot so
     * the persisted lane order never depends on a set's iteration order.
     *
     * @param lanes the contributing lanes (null treated as empty)
     * @return the lanes in canonical order
     */
    static List<String> canonicalLanes(Collection<String> lanes) {
        if (lanes == null || lanes.isEmpty()) {
            return List.of();
        }
        Set<String> present = new LinkedHashSet<>(lanes);
        List<String> ordered = new ArrayList<>(present.size());
        for (String lane : CANONICAL_LANE_ORDER) {
            if (present.remove(lane)) {
                ordered.add(lane);
            }
        }
        ordered.addAll(present);
        return List.copyOf(ordered);
    }

    /**
     * The one-hop, labeled ENTRY_REF neighbors of an entry.
     *
     * @param entryKey the entry key
     * @return the neighbors; empty for an unknown entry key
     */
    public List<RelatedEntry> relatedEntries(String entryKey) {
        return graph.neighbors(entryKey);
    }

    /**
     * Whether search must hide the entry: one of its version qualifiers
     * excludes the pinned corpus version. The entry is not yet in force
     * when its {@code sinceVersion} is above the corpus version (a future
     * fact), and expired when its {@code untilVersion} is below the corpus
     * version. Both boundaries are inclusive, so an entry qualified at the
     * corpus version itself stays searchable. An unparsable qualifier keeps
     * the entry searchable (fail open): the loader narrows versions at the
     * boundary, so this only guards against hand-built entries.
     * <p>
     * Package-private so the golden contract's exact-title leg applies the
     * same visibility predicate the service applies: a version-hidden entry
     * must not be expected from a search that never returns it.
     */
    static boolean isVersionDropped(KdbEntry entry) {
        int[] corpus = parseVersionCore(CORPUS_VERSION);
        if (entry.getSinceVersion() != null) {
            int[] since = parseVersionCore(entry.getSinceVersion());
            if (since != null && compareVersions(since, corpus) > 0) {
                return true;
            }
        }
        if (entry.getUntilVersion() != null) {
            int[] until = parseVersionCore(entry.getUntilVersion());
            if (until != null && compareVersions(until, corpus) < 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Parses the numeric core of a version string: the qualifier after the
     * first dash or plus is cut, the rest splits on dots into integer
     * segments. Returns null if the core is not numeric.
     */
    private static int[] parseVersionCore(String version) {
        if (version == null || version.isBlank()) {
            return null;
        }
        String core = version;
        int dash = core.indexOf('-');
        int plus = core.indexOf('+');
        int cut = dash >= 0 && (plus < 0 || dash < plus) ? dash : plus;
        if (cut >= 0) {
            core = core.substring(0, cut);
        }
        String[] segments = core.split("\\.");
        int[] parts = new int[segments.length];
        for (int i = 0; i < segments.length; i++) {
            try {
                parts[i] = Integer.parseInt(segments[i].trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return parts;
    }

    /**
     * Compares two parsed versions segment by segment (numerically), with
     * missing segments counting as zero.
     */
    private static int compareVersions(int[] left, int[] right) {
        int length = Math.max(left.length, right.length);
        for (int i = 0; i < length; i++) {
            int leftSegment = i < left.length ? left[i] : 0;
            int rightSegment = i < right.length ? right[i] : 0;
            if (leftSegment != rightSegment) {
                return Integer.compare(leftSegment, rightSegment);
            }
        }
        return 0;
    }

    /**
     * Derives the human readable domain label from the id: the hyphens
     * become spaces and every word starts capitalized.
     */
    private static String displayLabel(String id) {
        String[] words = id.split("-");
        StringBuilder label = new StringBuilder();
        for (String word : words) {
            if (word.isEmpty()) {
                continue;
            }
            if (label.length() > 0) {
                label.append(' ');
            }
            label.append(Character.toUpperCase(word.charAt(0)))
                    .append(word.substring(1));
        }
        return label.toString();
    }
}
