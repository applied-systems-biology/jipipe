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

package org.hkijena.jipipe.api.nodes.database;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.DefaultJIPipeRunnable;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeDataSlotInfo;
import org.hkijena.jipipe.api.data.JIPipeSlotType;
import org.hkijena.jipipe.api.nodes.JIPipeNodeClassification;
import org.hkijena.jipipe.api.nodes.database.entries.CreateNewNodesByTemplateDatabaseEntry;
import org.hkijena.jipipe.api.nodes.database.entries.TemplateScope;
import org.hkijena.jipipe.api.nodes.database.embeddings.JIPipeEmbeddingDatabase;
import org.hkijena.jipipe.api.nodes.database.embeddings.JIPipeGlobalEmbeddingSearch;
import org.hkijena.jipipe.api.service.components.JIPipeAIServiceComponent;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.ai.EmbeddingApplicationSettings;
import org.hkijena.jipipe.plugins.ai.environments.EmbeddingModelEnvironment;
import org.hkijena.jipipe.utils.ReflectionUtils;
import org.hkijena.jipipe.utils.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * AI-powered node database search using embedding vector similarity.
 * <p>
 * This is a separate implementation from legacy/enhanced search.
 * It uses a tiered architecture:
 * <ul>
 *   <li>{@link JIPipeGlobalEmbeddingSearch} singleton for globally-cacheable entries
 *       (stable IDs like {@code create-node-by-info:*})</li>
 *   <li>A local {@link JIPipeEmbeddingDatabase} for project-specific entries
 *       (UUID-based IDs like {@code existing-pipeline-node:*})</li>
 * </ul>
 * <p>
 * Embeddings are computed JIT (just-in-time) similar to how
 * {@link JIPipeEnhancedNodeDatabaseSearch} computes {@code CandidateView} attachments.
 * <p>
 * Returns an empty list when AI is unavailable or the search fails;
 * the caller ({@link JIPipeNodeDatabase}) should NOT fall back to the standard
 * search implementation when AI mode is explicitly requested.
 * <p>
 * The per-entry similarity scores are exposed through
 * {@link #queryScoredAsync(String, JIPipeNodeDatabasePipelineVisibility, boolean, boolean, Set)}
 * for score-consuming callers (the merged ranking of #1409).
 */
public class JIPipeAINodeDatabaseSearch implements JIPipeNodeDatabaseSearch {

    private static final Logger LOGGER = LoggerFactory.getLogger(JIPipeAINodeDatabaseSearch.class);

    /**
     * Timeout for blocking on the search future (seconds).
     * The ephemeral executor handles cancellation of superseded tasks;
     * this is just a safety net for unexpected hangs.
     * <p>
     * Package-visible: the merged ranking's blocking AI wait
     * ({@code JIPipeNodeDatabase.awaitAiScored}, #1409) reuses the same
     * timeout so the inherited semantics stay defined in one place.
     */
    static final long SEARCH_TIMEOUT_SECONDS = 300;

    /**
     * Maximum type distance to include entries when a target slot type is specified.
     * Mirrors the constant in {@link JIPipeEnhancedNodeDatabaseSearch}.
     */
    private static final int MAX_TYPE_DISTANCE_TO_INCLUDE = 64;

    /**
     * Local embedding database for project-specific entries. Not persisted to disk.
     */
    private final JIPipeEmbeddingDatabase localEmbeddingDatabase;

    /**
     * Global embedding search singleton for stable, cacheable entries.
     */
    private final JIPipeGlobalEmbeddingSearch globalEmbeddingSearch;

    private List<JIPipeNodeDatabaseEntry> entries = new ArrayList<>();
    private String currentModelId;

    /**
     * Creates a new AI-powered node database search.
     */
    public JIPipeAINodeDatabaseSearch() {
        this.localEmbeddingDatabase = new JIPipeEmbeddingDatabase(false);
        this.globalEmbeddingSearch = JIPipeGlobalEmbeddingSearch.getInstance();
    }

    /**
     * Compute cosine similarity between two vectors.
     * Handles edge cases (null vectors, zero vectors, different lengths) by returning 0.
     *
     * @param a the first vector
     * @param b the second vector
     * @return the cosine similarity in range [-1, 1], or 0 if inputs are invalid
     */
    public static double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) {
            return 0.0;
        }

        double dotProduct = 0.0;
        double normA = 0.0;
        double normB = 0.0;

        for (int i = 0; i < a.length; i++) {
            dotProduct += a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }

        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }

        return dotProduct / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    /**
     * Determine if an entry is globally cacheable (stable ID, not project-specific).
     * Global entries are stored in the application-wide singleton database.
     * Local entries are stored in the per-project transient database.
     *
     * @param entry the node database entry
     * @return true if the entry should be stored in the global database
     */
    public static boolean isGlobalEntry(JIPipeNodeDatabaseEntry entry) {
        String id = entry.getId();
        if (id == null) return false;
        if (id.startsWith("create-node-by-info:") ||
                id.startsWith("create-node-by-example:") ||
                id.startsWith("create-node-custom:")) {
            return true;
        }
        // #1469: System-scope templates are plugin-provided, content-stable
        // (deterministic UUIDs assigned at registration), and pre-embedded in
        // the shipped embedding bundle under those ids - the global tier
        // serves them. The transient local tier would re-embed every system
        // template on the first AI search of every session.
        return entry instanceof CreateNewNodesByTemplateDatabaseEntry
                && ((CreateNewNodesByTemplateDatabaseEntry) entry).getScope() == TemplateScope.System;
    }

    /**
     * Split a list of entries into global and local groups.
     *
     * @param entries the entries to split
     * @return an {@link EntrySplit} containing the two groups
     */
    private static EntrySplit splitEntries(List<JIPipeNodeDatabaseEntry> entries) {
        List<JIPipeNodeDatabaseEntry> global = new ArrayList<>();
        List<JIPipeNodeDatabaseEntry> local = new ArrayList<>();
        for (JIPipeNodeDatabaseEntry entry : entries) {
            if (isGlobalEntry(entry)) {
                global.add(entry);
            } else {
                local.add(entry);
            }
        }
        return new EntrySplit(global, local);
    }

    /**
     * Compute the best (minimum) type distance between an entry's slots and a target data type.
     * <p>
     * When looking for an input slot match, we check the entry's output slots
     * (because the entry's output connects to the target input).
     * When looking for an output slot match, we check the entry's input slots
     * (because the target output connects to the entry's input).
     *
     * @param entry          the node database entry
     * @param targetSlotType the target slot type
     * @param targetDataType the target data type
     * @return the best (minimum) type distance, or {@link Integer#MAX_VALUE} if no compatible slots
     */
    private static int bestTypeDistance(JIPipeNodeDatabaseEntry entry, JIPipeSlotType targetSlotType, Class<? extends JIPipeData> targetDataType) {
        int best = Integer.MAX_VALUE;
        Map<String, JIPipeDataSlotInfo> map = (targetSlotType == JIPipeSlotType.Input) ? entry.getOutputSlots() : entry.getInputSlots();
        if (map == null) {
            return Integer.MAX_VALUE;
        }
        for (Map.Entry<String, JIPipeDataSlotInfo> si : map.entrySet()) {
            int d = dataTypeDistance(si.getValue().getDataClass(), targetDataType);
            if (d >= 0 && d < best) best = d;
        }
        return best;
    }

    /**
     * Compute the type distance between two data types.
     * Mirrors the logic in {@link JIPipeEnhancedNodeDatabaseSearch}.
     *
     * @param from the source data type
     * @param to   the target data type
     * @return the type distance (0 = same type, higher = further away)
     */
    private static int dataTypeDistance(Class<? extends JIPipeData> from, Class<? extends JIPipeData> to) {
        if (from == to) {
            return 0;
        } else if (to.isAssignableFrom(from)) {
            return ReflectionUtils.getClassDistance(to, from);
        } else {
            return JIPipe.getDataTypes().getConversionDistance(from, to) * 5;
        }
    }

    /**
     * Gets the progress info for AI embedding operations.
     * Returns the embedding progress info from the AI service if available,
     * otherwise falls back to {@link JIPipeProgressInfo#SILENT}.
     *
     * @return the progress info
     */
    private JIPipeProgressInfo getProgressInfo() {
        try {
            if (JIPipe.isInstantiated()) {
                return JIPipe.getInstance().getAiService().getEmbeddingProgressInfo();
            }
        } catch (Exception ignored) {
        }
        return JIPipeProgressInfo.SILENT;
    }

    /**
     * Gets the current list of entries.
     *
     * @return an unmodifiable view of the entries
     */
    public List<JIPipeNodeDatabaseEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }

    /**
     * Sets the list of node database entries to search through.
     * The fallback search receives entries from its own {@code JIPipeNodeDatabase} reference.
     *
     * @param entries the entries
     */
    public void setEntries(List<JIPipeNodeDatabaseEntry> entries) {
        this.entries = entries != null ? new ArrayList<>(entries) : new ArrayList<>();
    }

    /**
     * Get the local embedding database for project-specific entries.
     * This database is transient (not persisted to disk).
     *
     * @return the local embedding database
     */
    public JIPipeEmbeddingDatabase getLocalEmbeddingDatabase() {
        return localEmbeddingDatabase;
    }

    /**
     * Get the global embedding search singleton.
     *
     * @return the global embedding search
     */
    public JIPipeGlobalEmbeddingSearch getGlobalEmbeddingSearch() {
        return globalEmbeddingSearch;
    }

    /**
     * Gets the current model ID used by this search instance.
     * This may be non-null even if the AI service model is not currently loaded,
     * if embeddings were previously computed.
     *
     * @return the current model ID, or null if not set
     */
    public String getCurrentModelId() {
        return currentModelId;
    }

    @Override
    public void confirmQuery(String text, JIPipeNodeDatabasePipelineVisibility role, boolean allowExisting, boolean allowNew, Set<String> pinnedIds, JIPipeNodeDatabaseEntry userSelected) {
        updateUsageCount(userSelected);
    }

    // ===== Entry Classification =====

    @Override
    public List<JIPipeNodeDatabaseEntry> query(String text, JIPipeNodeDatabasePipelineVisibility role, boolean allowExisting, boolean allowNew, Set<String> pinnedIds, Object... flags) {
        List<ScoredNodeDatabaseEntry> result = awaitScored(text, role, allowExisting, allowNew, pinnedIds, null, null);
        return result != null ? entriesOf(result) : Collections.emptyList();
    }

    /**
     * The asynchronous scored variant of the pinned-ids query: the same
     * candidate set as
     * {@link #query(String, JIPipeNodeDatabasePipelineVisibility, boolean, boolean, Set, Object...)}
     * in the same order, with the per-entry similarity retained. The future
     * completes with the ranked scored list once the search run finishes;
     * the score is the cosine similarity after the classification penalties
     * (AutoImport 0.85, EdgeCase 0.7), exactly the value the ranking sorts
     * by. The empty-query arm (which computes no similarity) exposes the
     * neutral score 0.0 for every entry.
     * <p>
     * Completion semantics (inherited from the blocking path): the future
     * completes with {@code null} when AI is unavailable, the model could
     * not be resolved, the search failed, or the run was cancelled or
     * superseded; callers treat a {@code null} result as "no AI
     * contribution". Failures of the synchronous preparation (candidate
     * filtering, empty-query arm) propagate instead of completing the
     * future, exactly as they did in the previous inline form.
     */
    public CompletableFuture<List<ScoredNodeDatabaseEntry>> queryScoredAsync(String text,
                                                                             JIPipeNodeDatabasePipelineVisibility role,
                                                                             boolean allowExisting,
                                                                             boolean allowNew,
                                                                             Set<String> pinnedIds) {
        return internalQueryScoredAsync(text, role, allowExisting, allowNew, pinnedIds, null, null);
    }

    @Override
    public void confirmQuery(String text, JIPipeNodeDatabasePipelineVisibility role, boolean allowExisting, boolean allowNew, JIPipeSlotType targetSlotType, Class<? extends JIPipeData> targetDataType, JIPipeNodeDatabaseEntry userSelected) {
        updateUsageCount(userSelected);
    }

    // ===== Internal Methods =====

    @Override
    public List<JIPipeNodeDatabaseEntry> query(String text, JIPipeNodeDatabasePipelineVisibility role, boolean allowExisting, boolean allowNew, JIPipeSlotType targetSlotType, Class<? extends JIPipeData> targetDataType, Object... flags) {
        List<ScoredNodeDatabaseEntry> result = awaitScored(text, role, allowExisting, allowNew, Collections.emptySet(), targetSlotType, targetDataType);
        return result != null ? entriesOf(result) : Collections.emptyList();
    }

    @Override
    public void buildIndex() {
        // Check if AI is available
        if (!isAIAvailable()) {
            LOGGER.debug("AI not available, skipping embedding index build");
            return;
        }

        JIPipeProgressInfo progressInfo = getProgressInfo();
        try {
            String modelId = resolveCurrentModelId();
            if (modelId == null) {
                progressInfo.warn("Could not resolve model ID, skipping embedding index build");
                return;
            }

            // Handle model change for local database
            if (!Objects.equals(currentModelId, modelId)) {
                if (currentModelId != null) {
                    localEmbeddingDatabase.clearModel(currentModelId);
                }
                currentModelId = modelId;
            }

            // Initialize the global database (loads resource + user cache)
            globalEmbeddingSearch.initialize(modelId, progressInfo);

            // No cache loading needed for local database (transient)
            EntrySplit split = splitEntries(entries);
            progressInfo.log("AI search index built. Model: " + modelId
                    + ", Global entries: " + split.global.size()
                    + ", Local entries: " + split.local.size());
        } catch (Exception e) {
            progressInfo.warn("Failed to build AI search index");
            LOGGER.debug("Failed to build AI search index", e);
        }
    }

    /**
     * Internal query implementation that handles both query overloads,
     * exposed as a future so the scored variant
     * ({@link #queryScoredAsync(String, JIPipeNodeDatabasePipelineVisibility, boolean, boolean, Set)})
     * can be consumed asynchronously.
     * <p>
     * The future completes with {@code null} if AI is unavailable or the
     * search fails, and with the ranked scored list otherwise; the blocking
     * callers ({@link #awaitScored}) convert {@code null} into the empty
     * fallback their callers expect.
     * <p>
     * The candidate filtering and the empty-query arm run synchronously on
     * the calling thread (as before); failures there propagate, exactly as
     * they did in the previous inline form.
     * <p>
     * The entire AI search operation (ensure embeddings + query embedding + scoring)
     * is enqueued as a single {@link SearchRun} task on the AI service's
     * {@link org.hkijena.jipipe.api.microservice.ServiceAwareEphemeralExecutor}.
     * The ephemeral executor is latest-wins: if a new search arrives while an old
     * one is running, the old one is cancelled. The executor gates on
     * {@code Microservice.isReady()}, so the task is held until the embedding
     * model becomes Ready.
     */
    private CompletableFuture<List<ScoredNodeDatabaseEntry>> internalQueryScoredAsync(String text,
                                                                                      JIPipeNodeDatabasePipelineVisibility role,
                                                                                      boolean allowExisting,
                                                                                      boolean allowNew,
                                                                                      Set<String> pinnedIds,
                                                                                      JIPipeSlotType targetSlotType,
                                                                                      Class<? extends JIPipeData> targetDataType) {
        // Check if AI is available
        if (!isAIAvailable()) {
            return CompletableFuture.completedFuture(null);
        }

        // Pre-filter by visibility and existence (same logic as enhanced search)
        List<JIPipeNodeDatabaseEntry> candidates = entries.stream()
                .filter(e -> e.getVisibility().matches(role))
                .filter(e -> allowExisting || !e.exists())
                .filter(e -> allowNew || e.exists())
                .collect(Collectors.toList());

        // Type distance filter if a target slot type is specified. A JIPipeData
        // target is a wildcard (the base type of all data): it matches every
        // candidate in both directions, so the filter is skipped entirely for
        // it (#1468), mirroring the enhanced search's gate.
        if (targetSlotType != null && targetDataType != null && targetDataType != JIPipeData.class) {
            candidates = candidates.stream()
                    .filter(e -> bestTypeDistance(e, targetSlotType, targetDataType) <= MAX_TYPE_DISTANCE_TO_INCLUDE)
                    .collect(Collectors.toList());
        }

        // Empty query: return all filtered candidates sorted by pinned status, usage, and name
        if (StringUtils.isNullOrEmpty(text) || text.isBlank()) {
            candidates.sort(Comparator
                    .comparing((JIPipeNodeDatabaseEntry e) -> !(pinnedIds != null && pinnedIds.contains(e.getId())))
                    .thenComparing((JIPipeNodeDatabaseEntry e) -> -NodeUsage.usage(usageNodeId(e)))
                    .thenComparing(JIPipeNodeDatabaseEntry::getName, String.CASE_INSENSITIVE_ORDER));
            // The empty-query arm computes no similarity: every entry is
            // exposed with the neutral score 0.0 (the order above is
            // determined by pinned status, usage, and name).
            List<ScoredNodeDatabaseEntry> scored = new ArrayList<>(candidates.size());
            for (JIPipeNodeDatabaseEntry entry : candidates) {
                scored.add(new ScoredNodeDatabaseEntry(entry, 0.0, pinnedIds != null && pinnedIds.contains(entry.getId())));
            }
            return CompletableFuture.completedFuture(scored);
        }

        // AI search path
        JIPipeProgressInfo progressInfo = getProgressInfo();
        try {
            String modelId = resolveCurrentModelId();
            if (modelId == null) {
                progressInfo.warn("Could not resolve model ID, returning null");
                return CompletableFuture.completedFuture(null);
            }

            // Handle model change for local database
            if (!Objects.equals(currentModelId, modelId)) {
                if (currentModelId != null) {
                    localEmbeddingDatabase.clearModel(currentModelId);
                }
                currentModelId = modelId;
            }

            JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();

            // Enqueue the search as a single task on the ephemeral (latest-wins) executor.
            // The executor gates on isReady(), so the task is held until the model is Ready.
            SearchRun searchRun = new SearchRun(
                    aiService, candidates, text, modelId, progressInfo, pinnedIds,
                    globalEmbeddingSearch, localEmbeddingDatabase);
            aiService.getSearchQueue().enqueue(searchRun);

            // The future completes with the ranked scored list (null when the
            // run was cancelled/superseded); the caller decides how long to wait.
            return searchRun.getFuture();

        } catch (Exception e) {
            progressInfo.warn("AI search failed, returning null");
            LOGGER.debug("AI search failed", e);
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * The blocking view of the scored async query: waits for the search
     * future with the inherited timeout and converts every failure
     * (unavailable, timeout, cancellation, error) into {@code null}. The
     * waiting and the exception mapping are exactly the previous inline
     * blocking semantics of {@code internalQuery}.
     */
    private List<ScoredNodeDatabaseEntry> awaitScored(String text,
                                                      JIPipeNodeDatabasePipelineVisibility role,
                                                      boolean allowExisting,
                                                      boolean allowNew,
                                                      Set<String> pinnedIds,
                                                      JIPipeSlotType targetSlotType,
                                                      Class<? extends JIPipeData> targetDataType) {
        CompletableFuture<List<ScoredNodeDatabaseEntry>> future = internalQueryScoredAsync(text, role, allowExisting, allowNew, pinnedIds, targetSlotType, targetDataType);
        JIPipeProgressInfo progressInfo = getProgressInfo();
        try {
            return future.get(SEARCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.debug("AI search was interrupted/cancelled");
            return null;
        } catch (TimeoutException e) {
            progressInfo.warn("Timeout during AI search, returning null");
            return null;
        } catch (Exception e) {
            progressInfo.warn("AI search failed, returning null");
            LOGGER.debug("AI search failed", e);
            return null;
        }
    }

    /**
     * Maps a scored result list back to its entries (the plain query view).
     */
    private static List<JIPipeNodeDatabaseEntry> entriesOf(List<ScoredNodeDatabaseEntry> scored) {
        return scored.stream().map(ScoredNodeDatabaseEntry::entry).collect(Collectors.toList());
    }

    /**
     * Check if AI search is available (enabled in settings and model is configured).
     *
     * @return true if AI search can be used
     */
    private boolean isAIAvailable() {
        try {
            if (!JIPipe.isInstantiated()) {
                return false;
            }
            AIApplicationSettings settings = AIApplicationSettings.getInstance();
            if (!settings.isEnableAI()) {
                return false;
            }
            JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
            return aiService.hasConfiguredAndReadyEmbeddingModel();
        } catch (Exception e) {
            LOGGER.debug("Error checking AI availability", e);
            return false;
        }
    }

    /**
     * Resolve the current model ID without starting the model.
     * <p>
     * If the model is already loaded/running, returns its ID directly.
     * Otherwise, derives the model ID from the current settings configuration
     * via {@link EmbeddingModelEnvironment#deriveModelId()}.
     * <p>
     * This method does NOT start the embedding model. The model is only started
     * JIT when an actual embedding is needed (via {@link JIPipeAIServiceComponent#tryEmbed(String)}).
     *
     * @return the model ID, or null if it cannot be determined
     */
    private String resolveCurrentModelId() {
        try {
            // If the model is already loaded, use its ID directly
            JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
            String modelId = aiService.getModelId();
            if (modelId != null) {
                return modelId;
            }

            // Model not loaded - derive the ID from settings without starting the model
            EmbeddingApplicationSettings settings = EmbeddingApplicationSettings.getInstance();
            EmbeddingModelEnvironment environment = settings.getEmbeddingModelEnvironment();
            return environment.deriveModelId();
        } catch (Exception e) {
            LOGGER.debug("Error resolving model ID", e);
            return null;
        }
    }

    /**
     * The usage-signal id of an entry: the origin node type id when the
     * entry wraps a node type, else the entry id. The shared usage store
     * ({@link NodeUsage}, shipped prior + recorded counts) is keyed by
     * node ids, so reads for namespaced entry ids (for example
     * {@code create-node-by-info:X} aliases) resolve to their origin node
     * and stay inert only where no origin exists.
     *
     * @param entry the entry (must not be null)
     * @return the id the usage of this entry is keyed by
     */
    private static String usageNodeId(JIPipeNodeDatabaseEntry entry) {
        return entry.getOriginNodeId() != null ? entry.getOriginNodeId() : entry.getId();
    }

    /**
     * Update the usage count for a selected entry.
     * <p>
     * Records into the shared {@link NodeUsage} store (which persists the
     * counts write-through), keyed by the origin node id.
     *
     * @param userSelected the entry selected by the user
     */
    private void updateUsageCount(JIPipeNodeDatabaseEntry userSelected) {
        if (userSelected != null) {
            NodeUsage.record(usageNodeId(userSelected));
        }
    }

    // ===== Inner Classes =====

    /**
     * Runnable task that performs the full AI search: ensure embeddings, embed query,
     * score, and sort. Runs on the search ephemeral executor's worker thread.
     * <p>
     * Uses {@link JIPipeAIServiceComponent#embedNow(String)} for embedding, which is
     * safe because this runs on the search queue worker thread (separate from the
     * embed queue). The embed queue is a separate {@link ServiceAwareQueuedExecutor}
     * that serializes embed operations.
     */
    private static class SearchRun extends DefaultJIPipeRunnable {
        private final CompletableFuture<List<ScoredNodeDatabaseEntry>> future = new CompletableFuture<>();
        private final JIPipeAIServiceComponent aiService;
        private final List<JIPipeNodeDatabaseEntry> candidates;
        private final String searchText;
        private final String modelId;
        private final JIPipeProgressInfo progressInfo;
        private final Set<String> pinnedIds;
        private final JIPipeGlobalEmbeddingSearch globalEmbeddingSearch;
        private final JIPipeEmbeddingDatabase localEmbeddingDatabase;

        SearchRun(JIPipeAIServiceComponent aiService,
                  List<JIPipeNodeDatabaseEntry> candidates,
                  String searchText,
                  String modelId,
                  JIPipeProgressInfo progressInfo,
                  Set<String> pinnedIds,
                  JIPipeGlobalEmbeddingSearch globalEmbeddingSearch,
                  JIPipeEmbeddingDatabase localEmbeddingDatabase) {
            this.aiService = aiService;
            this.candidates = candidates;
            this.searchText = searchText;
            this.modelId = modelId;
            this.progressInfo = progressInfo;
            this.pinnedIds = pinnedIds;
            this.globalEmbeddingSearch = globalEmbeddingSearch;
            this.localEmbeddingDatabase = localEmbeddingDatabase;
        }

        public CompletableFuture<List<ScoredNodeDatabaseEntry>> getFuture() {
            return future;
        }

        @Override
        public String getTaskLabel() {
            return "AI node database search";
        }

        @Override
        public void run() {
            try {
                if (Thread.currentThread().isInterrupted()) {
                    LOGGER.debug("AI search was interrupted/cancelled before starting");
                    future.complete(null);
                    return;
                }

                // Split entries into global and local tiers
                EntrySplit split = splitEntries(candidates);

                // Ensure embeddings for global entries via the singleton
                globalEmbeddingSearch.ensureEmbeddingsForEntriesWithEmbedder(
                        split.global, modelId, aiService::embedNow, progressInfo);

                if (Thread.currentThread().isInterrupted()) {
                    LOGGER.debug("AI search was interrupted/cancelled after global embeddings");
                    future.complete(null);
                    return;
                }

                // Ensure embeddings for local entries via the local database
                localEmbeddingDatabase.ensureEmbeddingsForEntriesWithEmbedder(
                        split.local, modelId, aiService::embedNow, progressInfo);

                if (Thread.currentThread().isInterrupted()) {
                    LOGGER.debug("AI search was interrupted/cancelled after local embeddings");
                    future.complete(null);
                    return;
                }

                // Embed the search query text synchronously
                float[] queryEmbedding = aiService.embedNow(searchText);
                if (queryEmbedding == null) {
                    progressInfo.warn("Query embedding is null, returning null");
                    future.complete(null);
                    return;
                }

                // Score each candidate by cosine similarity using the appropriate tier
                List<ScoredNodeDatabaseEntry> scored = new ArrayList<>(candidates.size());
                for (JIPipeNodeDatabaseEntry entry : candidates) {
                    String nodeId = JIPipeEmbeddingDatabase.entryToId(entry);
                    float[] entryEmbedding;

                    if (isGlobalEntry(entry)) {
                        entryEmbedding = globalEmbeddingSearch.getVerifiedEmbedding(
                                modelId, nodeId, entry);
                    } else {
                        String entryText = JIPipeEmbeddingDatabase.entryToText(entry);
                        entryEmbedding = localEmbeddingDatabase.getVerifiedEmbedding(
                                modelId, nodeId, entryText);
                    }

                    double similarity;
                    if (entryEmbedding != null) {
                        similarity = cosineSimilarity(queryEmbedding, entryEmbedding);
                    } else {
                        similarity = -1.0;
                    }

                    // Apply classification penalty
                    JIPipeNodeClassification classification = entry.getNodeClassification();
                    if (classification == JIPipeNodeClassification.AutoImport) {
                        similarity *= 0.85;
                    } else if (classification == JIPipeNodeClassification.EdgeCase) {
                        similarity *= 0.7;
                    }

                    boolean isPinned = pinnedIds != null && pinnedIds.contains(entry.getId());
                    scored.add(new ScoredNodeDatabaseEntry(entry, similarity, isPinned));
                }

                // Sort: pinned first, then by similarity (descending), then by usage, then by name
                scored.sort(Comparator
                        .comparing((ScoredNodeDatabaseEntry se) -> !se.pinned())
                        .thenComparing((ScoredNodeDatabaseEntry se) -> -se.score())
                        .thenComparing((ScoredNodeDatabaseEntry se) -> -NodeUsage.usage(usageNodeId(se.entry())))
                        .thenComparing(se -> se.entry().getName(), String.CASE_INSENSITIVE_ORDER));

                future.complete(scored);
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        }
    }

    /**
     * Helper to hold split entry lists.
     */
    private static class EntrySplit {
        final List<JIPipeNodeDatabaseEntry> global;
        final List<JIPipeNodeDatabaseEntry> local;

        EntrySplit(List<JIPipeNodeDatabaseEntry> global, List<JIPipeNodeDatabaseEntry> local) {
            this.global = global;
            this.local = local;
        }
    }
}
