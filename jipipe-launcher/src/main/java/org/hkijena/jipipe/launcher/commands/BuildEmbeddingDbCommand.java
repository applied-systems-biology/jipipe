package org.hkijena.jipipe.launcher.commands;

import net.imagej.ImageJ;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.ai.JIPipeOnnxEmbeddingAIModelRunner;
import org.hkijena.jipipe.api.knowledge.KdbCuratedQueries;
import org.hkijena.jipipe.api.knowledge.KdbEntryLoader;
import org.hkijena.jipipe.api.knowledge.KdbEntry;
import org.hkijena.jipipe.api.knowledge.KdbFinding;
import org.hkijena.jipipe.api.knowledge.KdbLoadResult;
import org.hkijena.jipipe.api.knowledge.KdbRetrievalArtifact;
import org.hkijena.jipipe.api.knowledge.KdbRetrievalArtifactGenerator;
import org.hkijena.jipipe.api.knowledge.KdbVectorLane;
import org.hkijena.jipipe.api.knowledge.KnowledgeService;
import org.hkijena.jipipe.api.microservice.MicroserviceState;
import org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabase;
import org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabaseEntry;
import org.hkijena.jipipe.api.nodes.database.embeddings.JIPipeEmbeddingDatabase;
import org.hkijena.jipipe.api.service.JIPipeService;
import org.hkijena.jipipe.api.service.JIPipeServiceInitializationSettings;
import org.hkijena.jipipe.api.service.JIPipeServiceMode;
import org.hkijena.jipipe.plugins.ai.EmbeddingApplicationSettings;
import org.hkijena.jipipe.plugins.ai.environments.EmbeddingModelEnvironment;
import org.hkijena.jipipe.plugins.settings.application.JIPipeExtensionApplicationSettings;
import org.hkijena.jipipe.utils.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * The headless {@code build-embedding-db} command: computes embeddings for
 * every node database entry with an ONNX embedding model runner constructed
 * directly from the given files (no AI service is started) and writes a JEMB
 * file, reading it back before exiting. Part of the distribution embedding
 * DB regeneration (#1410).
 *
 * <p>Model file layout: {@code --model} must point at the ONNX model file
 * (e.g. {@code onnx/model.onnx}); if the model was exported with external
 * data, the external data file ({@code model.onnx_data}) must sit next to
 * it, because the ONNX Runtime resolves external data relative to the model
 * file. {@code --tokenizer} points at the HuggingFace tokenizer file
 * ({@code tokenizer.json}); the tokenizer reader consumes only that file.</p>
 *
 * <p>The command boots the full JIPipe registry (never {@code --fast-init},
 * so the database covers the complete node set), then embeds
 * {@link JIPipeEmbeddingDatabase#entryToText(JIPipeNodeDatabaseEntry)} of each
 * entry keyed by {@link JIPipeEmbeddingDatabase#entryToId(JIPipeNodeDatabaseEntry)}
 * under the model id. The default model id is derived the same way the AI
 * service derives it for the default embedding model artifact, so a database
 * built with the default is consumed by the runtime unchanged; the
 * {@code --model-id} override skips the derivation.</p>
 *
 * <p>Registry scope caveat: "complete node set" means complete for the
 * environment the command boots in. A Maven/dev classpath boot yields a
 * PARTIAL registry - the JIPipe-authored nodes plus the maven-reachable
 * auto-imports, but not the runtime auto-imported algorithm families that
 * exist only in the packaged Fiji plugin jars (ij2, clij, trackmate, ...).
 * The distribution pipeline therefore regenerates the shipped database
 * through the packaged Fiji launcher, not through a Maven classpath (#1410).</p>
 *
 * <p>The {@code --threads} flag parallelizes the embed calls. Values above 1
 * assume the embedding model runner tolerates concurrent embed calls (the
 * ONNX session is documented thread-safe; the shared tokenizer carries no
 * documented thread-safety guarantee), so 1 is the safe choice.</p>
 *
 * <p>The {@code --kdb-output} flag additionally pre-calculates the packaged
 * KDB corpus vectors (one hash-keyed file per entry, the exact format the
 * runtime's {@link org.hkijena.jipipe.api.knowledge.KdbVectorLane} reads) so
 * release packages serve the knowledge base's vector lane without computing
 * entry vectors - the user-local per-entry cache under the JIPipe user
 * directory stays the second layer, and a corpus change re-embeds only the
 * changed entries (the cache key is the content hash of the rendered entry
 * text).</p>
 *
 * <p>The {@code --kdb-index-output} flag additionally generates the KDB
 * retrieval artifact (format {@code jipipe-kdb-index-1}): the packaged
 * corpus and the curated queries are loaded from the classpath, the two-lane
 * retrieval service is built over them, and the artifact's header, token
 * streams, relation edges, and per-query behavior snapshot are written to
 * the given file. The inputs are gated before the KDB index is built or
 * written: a corpus load with error-severity findings, an empty corpus, an
 * empty curated query list, or a curated structural problem aborts the run
 * with exit code 1; no KDB index is written, while the JEMB written earlier
 * stays in place (it verified on its own; a malformed packaged input must
 * not pass as a verified artifact). The binary findability check (every
 * curated query with a {@code find} key must resolve within the result set
 * at the lanes' own cap) is a hard gate: any violation aborts the run
 * before the file is written. The write uses staged verification: the
 * artifact is written to a unique staging file in the destination's
 * directory, the staging file is verified on disk, and only a fully
 * verified staging file is moved into place - atomically, and only
 * atomically (a file system that refuses atomic moves is a hard failure
 * that names the directory; there is no non-atomic fallback); on any
 * failure the staging file is removed and the destination is left
 * unchanged, so a file that pre-existed the run is byte-for-byte untouched.
 * Both failure kinds exit with status 1 (the JEMB written earlier in the
 * run is left as is: it verified on its own). The KDB destination must
 * differ from the JEMB output: a run whose {@code --output} and {@code
 * --kdb-index-output} resolve to the same file (in particular through a
 * symlinked parent directory) is rejected before any work (the KDB write
 * would replace the verified database while the report claims both were
 * built). Without the flag, the command is unchanged.</p>
 *
 * <p>Failure handling is fail-closed: any entry whose embedding throws or is
 * empty aborts the run with exit code 1 and the database is NOT written (no
 * partial file is ever shipped). Before reporting success, the written file
 * is validated by a built-in read-back: the file header's format version,
 * model id, and entry count and a seeded 10 percent sample of vectors and
 * hashes are compared against the in-memory data; any mismatch or exception
 * aborts with exit code 1 and removes the written output file and any
 * {@code .tmp} residue (once the file is moved into place it is this run's
 * product, so a failed verification must not leave a half-verified database
 * behind; an output file that existed before the run and pre-move failure
 * paths are never touched).</p>
 */
public class BuildEmbeddingDbCommand {

    /**
     * How long to wait for the asynchronously built node database entries
     * before failing (the full registry is large; the rebuild runs on a
     * background queue - the {@code NodeSearchGoldenSetTest} await pattern
     * with a wider bound for cold starts).
     */
    private static final long DATABASE_AWAIT_TIMEOUT_MS = 300_000;

    /**
     * The modulo of the deterministic read-back sample: every 10th entry id
     * is compared against the in-memory database (about 10 percent).
     */
    private static final int READ_BACK_SAMPLE_STRIDE = 10;

    /**
     * Side file next to {@code --output} that a run writes before the atomic
     * move; deleted on every failure path so a failed run leaves no residue.
     */
    private static final String TEMP_FILE_SUFFIX = ".tmp";

    /**
     * Maximum number of per-entry failures printed in the failure summary.
     */
    private static final int MAX_PRINTED_FAILURES = 20;

    /**
     * Runs the {@code build-embedding-db} command.
     * Fatal states exit the JVM with status 1 (the
     * {@link JIPipe#abortIfInitializationFailed} pattern); a successful run
     * returns and the launcher exits with status 0.
     *
     * @param argsList the command line arguments (the subcommand token removed)
     */
    public static void doBuildEmbeddingDb(List<String> argsList) {
        try {
            run(argsList);
        } catch (Throwable t) {
            System.err.println("build-embedding-db failed: " + t);
            System.err.println(ExceptionUtils.getStackTrace(t));
            System.err.flush();
            System.exit(1);
        }
    }

    private static void run(List<String> argsList) throws IOException {
        long startTime = System.currentTimeMillis();

        Path modelPath = null;
        Path tokenizerPath = null;
        Path outputPath = null;
        Path kdbOutputDir = null;
        Path kdbIndexPath = null;
        String modelId = null;
        int numThreads = 1;
        boolean verbose = false;

        // Parse flags
        for (int i = 0; i < argsList.size(); i++) {
            String arg = argsList.get(i);
            boolean success = false;
            if (arg.equals("--verbose")) {
                verbose = true;
                success = true;
            }

            // Delete the flag
            if (success) {
                argsList.remove(i);
                --i;
            }
        }

        // Parse key value pairs
        for (int i = 0; i < argsList.size(); i += 2) {
            String arg = argsList.get(i);
            if (i + 1 >= argsList.size()) {
                System.err.println("Missing value for argument: " + arg);
                HelpCommand.showHelp();
                System.exit(1);
            }
            String value = argsList.get(i + 1);
            if (arg.equals("--model")) {
                modelPath = Paths.get(value);
            } else if (arg.equals("--tokenizer")) {
                tokenizerPath = Paths.get(value);
            } else if (arg.equals("--output")) {
                outputPath = Paths.get(value);
            } else if (arg.equals("--kdb-output")) {
                kdbOutputDir = Paths.get(value);
            } else if (arg.equals("--kdb-index-output")) {
                kdbIndexPath = Paths.get(value);
            } else if (arg.equals("--model-id")) {
                modelId = value;
            } else if (arg.equals("--threads")) {
                try {
                    numThreads = Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    System.err.println("Invalid number of threads: " + value);
                    System.exit(1);
                }
            } else {
                System.err.println("Unknown argument: " + arg);
                HelpCommand.showHelp();
                System.exit(1);
            }
        }

        // Validate arguments before any boot
        if (modelPath == null || tokenizerPath == null || outputPath == null) {
            System.err.println("Missing required arguments: --model, --tokenizer, and --output are required");
            HelpCommand.showHelp();
            System.exit(1);
        }
        // The KDB index destination must differ from the JEMB output: the KDB
        // write would replace the verified database while the success report
        // claims both artifacts were built. Rejected before any work runs.
        if (sameDestinationFile(outputPath, kdbIndexPath)) {
            System.err.println("The --output and --kdb-index-output destinations must not be the same file: " + outputPath);
            System.err.println("The KDB index write would replace the verified embedding database.");
            System.exit(1);
        }
        if (numThreads < 1) {
            System.err.println("Invalid number of threads: " + numThreads);
            System.exit(1);
        }
        if (!Files.isRegularFile(modelPath)) {
            System.err.println("Model file does not exist: " + modelPath);
            System.exit(1);
        }
        if (!Files.isRegularFile(tokenizerPath)) {
            System.err.println("Tokenizer file does not exist: " + tokenizerPath);
            System.exit(1);
        }

        // The ONNX external data file must sit next to the model file (the
        // ONNX Runtime resolves external data relative to the model file).
        // Only a warning: a model without external data is also valid.
        Path externalDataPath = modelPath.resolveSibling(modelPath.getFileName().toString() + "_data");
        if (!Files.isRegularFile(externalDataPath)) {
            System.err.println("Warning: ONNX external data file not found: " + externalDataPath);
            System.err.println("If the model was exported with external data (model.onnx_data), it must sit next to the model file.");
        }

        // Probe that the output location is writable before any boot, so an
        // unwritable destination fails fast instead of after the embedding run
        try {
            Path outputParent = outputPath.toAbsolutePath().getParent();
            if (outputParent != null && !Files.exists(outputParent)) {
                Files.createDirectories(outputParent);
            }
            // Unique probe file: creating and removing a uniquely named
            // temporary file proves that the directory is writable without
            // touching any file at a predictable probe path (an unrelated
            // file at the old fixed probe path would have been truncated and
            // removed).
            if (outputParent != null) {
                Files.deleteIfExists(Files.createTempFile(outputParent, "jipipe-write-probe-", ".tmp"));
            }
        } catch (IOException e) {
            System.err.println("Cannot write the output file '" + outputPath + "': " + e);
            System.err.println("Check that the output directory exists and is writable.");
            System.exit(1);
        }

        // Same probe for the KDB retrieval artifact destination, when given:
        // fail fast before booting for an unwritable destination (unique
        // probe file, same rationale as the JEMB probe above).
        if (kdbIndexPath != null) {
            try {
                Path kdbIndexParent = kdbIndexPath.toAbsolutePath().getParent();
                if (kdbIndexParent != null && !Files.exists(kdbIndexParent)) {
                    Files.createDirectories(kdbIndexParent);
                }
                if (kdbIndexParent != null) {
                    Files.deleteIfExists(Files.createTempFile(kdbIndexParent, "jipipe-write-probe-", ".tmp"));
                }
            } catch (IOException e) {
                System.err.println("Cannot write the KDB index output file '" + kdbIndexPath + "': " + e);
                System.err.println("Check that the output directory exists and is writable.");
                System.exit(1);
            }
        }

        // Boot JIPipe headless with the full registry init (never fast-init:
        // the database must cover the complete node set)
        JIPipeServiceInitializationSettings initializationSettings = new JIPipeServiceInitializationSettings();
        initializationSettings.setMode(JIPipeServiceMode.Headless);
        initializationSettings.setVerbose(verbose);

        System.out.println("Initializing JIPipe (headless, full registry) ...");
        final ImageJ ij = new ImageJ();
        JIPipeService service = JIPipe.createInstance(ij.context(), initializationSettings);
        JIPipeExtensionApplicationSettings extensionSettings = JIPipeExtensionApplicationSettings.getInstanceFromRaw();
        extensionSettings.setSilent(true);
        service.ensureInitialized();
        // Fail-loud startup: a failed initialization (e.g. an aborted settings
        // migration) leaves the service in Error state; continuing would build
        // a database against a broken registry.
        JIPipe.abortIfInitializationFailed(service);

        // Default model id: derived exactly the way the AI service derives it
        // for the default embedding model artifact (the settings sheet builds
        // the artifact-loaded environment with the default artifact query), so
        // the runtime consumes the built database unchanged. Must run after
        // the boot: the derivation needs the artifact registry.
        if (StringUtils.isNullOrEmpty(modelId)) {
            EmbeddingModelEnvironment environment = EmbeddingApplicationSettings.getInstance().getEmbeddingModelEnvironment();
            modelId = environment.deriveModelId();
        }
        if (StringUtils.isNullOrEmpty(modelId)) {
            System.err.println("Could not derive the model id for the default embedding model artifact.");
            System.err.println("Pass --model-id <id> explicitly.");
            System.exit(1);
        }
        System.out.println("Model id: " + modelId);

        // Await the node database entries (bounded, the golden gate's shape)
        JIPipeNodeDatabase database = JIPipeNodeDatabase.getInstance();
        awaitDatabaseEntries(database);

        // Construct the runner directly from the given files: no AI service,
        // no queues - embed() calls go straight to the ONNX session
        System.out.println("Loading embedding model ...");
        JIPipeOnnxEmbeddingAIModelRunner runner = new JIPipeOnnxEmbeddingAIModelRunner(modelPath, tokenizerPath, modelId);
        runner.start();
        if (runner.getStatus() != MicroserviceState.Ready) {
            System.err.println("Could not load the embedding model (state: " + runner.getStatus() + ")");
            if (!StringUtils.isNullOrEmpty(runner.getLastError())) {
                System.err.println("Last error: " + runner.getLastError());
            }
            System.err.println("The model file must be a valid ONNX model; if it was exported with external data, the data file must sit next to it.");
            System.exit(1);
        }

        // Render the embedding texts on this thread (registry reads), keyed by
        // the entry id. Duplicate ids (e.g. alias entries) keep the first text.
        List<JIPipeNodeDatabaseEntry> entries = new ArrayList<>(database.getEntries());
        LinkedHashMap<String, String> texts = new LinkedHashMap<>();
        int duplicateIds = 0;
        for (JIPipeNodeDatabaseEntry entry : entries) {
            String nodeId = JIPipeEmbeddingDatabase.entryToId(entry);
            String text = JIPipeEmbeddingDatabase.entryToText(entry);
            if (texts.putIfAbsent(nodeId, text) != null) {
                ++duplicateIds;
            }
        }

        // Embed every entry. Failures are recorded per entry; the run is
        // fail-closed: any failure aborts before the database is written.
        JIPipeEmbeddingDatabase db = new JIPipeEmbeddingDatabase(false);
        List<String> nodeIds = new ArrayList<>(texts.keySet());
        int total = nodeIds.size();
        System.out.println("Embedding " + total + " entries with " + numThreads + " thread(s) ...");
        Map<String, String> failures = new ConcurrentHashMap<>();
        AtomicInteger completed = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(numThreads);
        // Effectively final capture for the worker lambda (modelId may have
        // been reassigned by the default derivation above)
        String finalModelId = modelId;
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (String nodeId : nodeIds) {
                futures.add(executor.submit(() -> {
                    try {
                        String text = texts.get(nodeId);
                        float[] embedding = runner.embed(text);
                        if (embedding == null || embedding.length == 0) {
                            failures.put(nodeId, "The model returned no embedding vector");
                            return;
                        }
                        db.setEmbeddingWithHash(finalModelId, nodeId, embedding, text);
                    } catch (Throwable t) {
                        failures.put(nodeId, t.getMessage() != null ? t.getMessage() : t.toString());
                    } finally {
                        int done = completed.incrementAndGet();
                        if (done % 100 == 0 || done == total) {
                            System.out.println("Embedded " + done + "/" + total + " entries (" + failures.size() + " failed)");
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }

            // The KDB corpus vectors: pre-calculate the packaged knowledge
            // base corpus the same way the runtime's vector lane hashes and
            // reads them, so a fresh install never computes entry vectors.
            // Fail-closed like the node database: nothing is written when any
            // entry fails.
            if (kdbOutputDir != null) {
                buildKdbVectors(runner, kdbOutputDir, numThreads);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Interrupted while embedding entries. The database was NOT saved.");
            System.exit(1);
        } catch (Exception e) {
            System.err.println("Embedding run failed: " + e.getMessage());
            System.exit(1);
        } finally {
            executor.shutdownNow();
            runner.shutdown();
        }

        if (!failures.isEmpty()) {
            System.err.println("Failed to embed " + failures.size() + " of " + total + " entries. The database was NOT saved (fail-closed: no partial database is shipped).");
            Map<String, String> sortedFailures = new TreeMap<>(failures);
            int printed = 0;
            for (Map.Entry<String, String> failure : sortedFailures.entrySet()) {
                if (printed >= MAX_PRINTED_FAILURES) {
                    System.err.println("  ... and " + (failures.size() - printed) + " more");
                    break;
                }
                System.err.println("  " + failure.getKey() + ": " + failure.getValue());
                ++printed;
            }
            System.exit(1);
        }

        int storedCount = db.getNodeIds(modelId).size();
        if (storedCount == 0) {
            System.err.println("No embeddings were computed. The database was NOT saved.");
            System.exit(1);
        }
        if (duplicateIds > 0) {
            System.out.println("Merged " + duplicateIds + " duplicate entry ids (first occurrence wins).");
        }

        // Write to a temporary file, then move into place (no partial output).
        // A failed write deletes the temporary file (best effort): the
        // fail-closed contract is that a failed run leaves neither the output
        // file nor a leftover side file.
        Path tmpPath = outputPath.resolveSibling(outputPath.getFileName().toString() + TEMP_FILE_SUFFIX);
        try (OutputStream os = Files.newOutputStream(tmpPath)) {
            db.saveToStream(os, modelId);
        } catch (IOException | RuntimeException e) {
            System.err.println("Failed to write the database to '" + tmpPath + "': " + e);
            try {
                Files.deleteIfExists(tmpPath);
            } catch (IOException ignored) {
                // Best effort: the output file is still never created
            }
            System.err.println("The database was NOT saved.");
            System.exit(1);
        }
        if (!Files.exists(tmpPath) || Files.size(tmpPath) == 0) {
            System.err.println("The written database file is empty. The output was NOT moved to " + outputPath);
            Files.deleteIfExists(tmpPath);
            System.exit(1);
        }
        try {
            Files.move(tmpPath, outputPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmpPath, outputPath, StandardCopyOption.REPLACE_EXISTING);
        }

        // Built-in read-back: verify the written file before reporting success.
        // Fail-closed: any verification failure (mismatch or exception) removes
        // this run's output and any .tmp residue before the non-zero exit, so a
        // failed run never leaves a half-verified database behind.
        JIPipeEmbeddingDatabase.JembFileHeader header;
        List<String> sampleIds = new ArrayList<>();
        try {
            header = JIPipeEmbeddingDatabase.readFileHeader(outputPath);
            if (header.version() != JIPipeEmbeddingDatabase.getFormatVersion()) {
                System.err.println("Read-back failed: the written file has JEMB version " + header.version()
                        + " but version " + JIPipeEmbeddingDatabase.getFormatVersion() + " was expected.");
                deleteWrittenOutput(outputPath);
                System.exit(1);
            }
            System.out.println("Read-back: JEMB format version " + header.version() + " re-checked (matches the version the file was written with)");
            if (!Objects.equals(modelId, header.modelId())) {
                System.err.println("Read-back failed: the written file records model id '" + header.modelId() + "' but '" + modelId + "' was expected.");
                deleteWrittenOutput(outputPath);
                System.exit(1);
            }
            if (header.entryCount() != storedCount) {
                System.err.println("Read-back failed: the written file contains " + header.entryCount() + " entries but " + storedCount + " were expected.");
                deleteWrittenOutput(outputPath);
                System.exit(1);
            }

            JIPipeEmbeddingDatabase readBack = new JIPipeEmbeddingDatabase(false);
            try (InputStream is = Files.newInputStream(outputPath)) {
                readBack.loadFromStream(is, modelId, JIPipeProgressInfo.SILENT, false);
            }
            if (readBack.getNodeIds(modelId).size() != storedCount) {
                System.err.println("Read-back failed: the loaded database contains " + readBack.getNodeIds(modelId).size()
                        + " entries but " + storedCount + " were expected.");
                deleteWrittenOutput(outputPath);
                System.exit(1);
            }

            // Seeded sample: every 10th id in the deterministic (sorted) id space,
            // vectors byte-compared and hashes compared against the in-memory data
            List<String> storedIds = new ArrayList<>(readBack.getNodeIds(modelId));
            Collections.sort(storedIds);
            for (int i = 0; i < storedIds.size(); i += READ_BACK_SAMPLE_STRIDE) {
                sampleIds.add(storedIds.get(i));
            }
            for (String nodeId : sampleIds) {
                float[] expectedEmbedding = db.getEmbedding(modelId, nodeId);
                float[] actualEmbedding = readBack.getEmbedding(modelId, nodeId);
                if (expectedEmbedding == null || actualEmbedding == null || !vectorsByteEqual(expectedEmbedding, actualEmbedding)) {
                    System.err.println("Read-back failed: the embedding vector of entry '" + nodeId + "' differs after the round trip.");
                    deleteWrittenOutput(outputPath);
                    System.exit(1);
                }
                String expectedHash = db.getHash(modelId, nodeId);
                String actualHash = readBack.getHash(modelId, nodeId);
                if (!Objects.equals(expectedHash, actualHash)) {
                    System.err.println("Read-back failed: the text hash of entry '" + nodeId + "' differs after the round trip.");
                    deleteWrittenOutput(outputPath);
                    System.exit(1);
                }
            }
        } catch (IOException | RuntimeException e) {
            // An exception during the read-back (header read, stream load, ...)
            // is also a failed verification: remove this run's output first, so
            // no partial database can be consumed, then rethrow. Note that the
            // launcher's catch-all renders the error and halts with code 0, so
            // callers must not rely on the exit code alone: the packaging script
            // treats an RC-0 run that produced no file as failed (warn + skip).
            deleteWrittenOutput(outputPath);
            throw e;
        }

        // The KDB retrieval artifact, when requested: it runs after the JEMB
        // verified, before the success report. A KDB failure still exits 1
        // (the packaging step fails), but the verified JEMB is left as written
        // (the partial-progress behavior of this command).
        if (kdbIndexPath != null) {
            try {
                generateKdbIndex(kdbIndexPath);
            } catch (Exception e) {
                // The command deletes nothing: the generator's staged write
                // removes only its own staging file on failure, so the
                // destination is byte-for-byte unchanged (a pre-existing
                // artifact file survives). The command owns reporting and
                // the exit code. System.exit(1) matches the command's
                // existing shape (every fatal path exits 1).
                System.err.println("KDB index generation failed. The destination is left unchanged: " + e);
                System.err.println(ExceptionUtils.getStackTrace(e));
                System.exit(1);
            }
        }

        long elapsed = System.currentTimeMillis() - startTime;
        System.out.println("Embedding database built: entries=" + storedCount
                + ", model id=" + modelId
                + ", format=JEMB v" + header.version()
                + ", output=" + outputPath
                + ", read-back sample=" + sampleIds.size() + " entries verified"
                + (duplicateIds > 0 ? ", duplicate entry ids merged=" + duplicateIds : "")
                + (kdbIndexPath != null ? ", kdb index=" + kdbIndexPath : "")
                + ", elapsed=" + (elapsed / 1000) + " s");
    }

    /**
     * Pre-calculates the packaged KDB corpus vectors into {@code outputDir}:
     * renders and hashes every corpus entry exactly like the runtime's
     * {@link KdbVectorLane} (the lane's cache lookup finds the files by
     * construction), embeds the texts with the same ONNX runner as the node
     * database, and writes one vector file per entry. Fail-closed: every
     * embedding is computed before anything is written, the written files are
     * read back and compared, and any failure removes the written directory
     * content and exits with status 1.
     */
    private static void buildKdbVectors(JIPipeOnnxEmbeddingAIModelRunner runner, Path outputDir, int numThreads) {
        System.out.println("Pre-calculating the KDB corpus vectors ...");
        Path corpusRoot = KnowledgeService.packagedCorpusRoot();
        KdbLoadResult corpus = new KdbEntryLoader().loadAll(corpusRoot);
        if (corpus.getEntries().isEmpty()) {
            System.err.println("The packaged KDB corpus is empty. No KDB vectors were written.");
            System.exit(1);
        }
        KdbVectorLane lane = new KdbVectorLane(corpus.getEntries(), null, null);
        LinkedHashMap<String, float[]> vectors = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        for (KdbEntry entry : corpus.getEntries()) {
            String hash = lane.entryEmbeddingHash(entry);
            String text = lane.entryEmbeddingText(entry);
            try {
                float[] embedding = runner.embed(text);
                if (embedding == null || embedding.length == 0) {
                    failures.add(entry.getEntryKey() + ": the model returned no embedding vector");
                } else {
                    vectors.put(hash, embedding);
                }
            } catch (Throwable t) {
                failures.add(entry.getEntryKey() + ": " + (t.getMessage() != null ? t.getMessage() : t.toString()));
            }
        }
        if (!failures.isEmpty()) {
            System.err.println("Failed to embed " + failures.size() + " of " + corpus.getEntries().size()
                    + " KDB entries. No KDB vectors were written (fail-closed).");
            for (String failure : failures) {
                System.err.println("  " + failure);
            }
            System.exit(1);
        }
        for (Map.Entry<String, float[]> vectorEntry : vectors.entrySet()) {
            KdbVectorLane.writeVectorFile(outputDir, vectorEntry.getKey(), vectorEntry.getValue());
        }
        // Read-back: every written file is re-read and compared. A mismatch or
        // an unreadable file removes the written directory content before the
        // non-zero exit, so no half-verified set is shipped.
        List<String> readBackFailures = new ArrayList<>();
        for (Map.Entry<String, float[]> vectorEntry : vectors.entrySet()) {
            float[] stored = KdbVectorLane.readVectorFile(outputDir, vectorEntry.getKey());
            if (stored == null || !Arrays.equals(stored, vectorEntry.getValue())) {
                readBackFailures.add(vectorEntry.getKey());
            }
        }
        if (!readBackFailures.isEmpty()) {
            System.err.println("KDB vector read-back failed for " + readBackFailures.size() + " of "
                    + vectors.size() + " files. The written files are removed (fail-closed).");
            try (Stream<Path> files = Files.list(outputDir)) {
                for (Path file : files.toList()) {
                    Files.deleteIfExists(file);
                }
            } catch (IOException ignored) {
                // Best effort: the packaging step validates the JEMB magic of
                // the node database; the KDB directory is removed on failure
                // there in the worst case.
            }
            System.exit(1);
        }
        System.out.println("Pre-calculated " + vectors.size() + " KDB entry vectors (dimension "
                + vectors.values().iterator().next().length + ") into " + outputDir);
    }

    /**
     * Generates the KDB retrieval artifact into {@code output}: the packaged
     * corpus and the curated queries are loaded from the classpath and gated
     * before the KDB index is built or written (error-severity corpus load
     * findings, an empty corpus, an empty curated list, or a curated
     * structural problem: exit 1, no KDB index written - the JEMB written
     * earlier in the run stays in place, it verified on its own), the
     * two-lane retrieval service is built over them, the binary findability
     * check at the lane cap gates the write (any violation: printed, nothing
     * written, exit 1), the observations are printed (the packaging-log
     * review surface, the full result list at the lane cap with lane
     * attribution), and the artifact is written through staged verification
     * ({@link KdbRetrievalArtifactGenerator#writeAndVerify}: the artifact
     * lands on a unique staging file, the staging file is verified, and only
     * verified bytes are moved into place, atomically and only atomically).
     * No embedding model is involved: the artifact covers the lexical and
     * relation lanes only. Fail-closed: every failure path (a missing or
     * empty corpus, error findings, empty or structurally broken curated
     * queries, a binary findability violation, an artifact build failure, a
     * write failure, or a disk verification mismatch) exits with status 1
     * and the destination is left unchanged - a failed run deletes only its
     * own staging file, so a pre-existing artifact file survives
     * byte-for-byte.
     *
     * @param output the artifact file to write
     */
    private static void generateKdbIndex(Path output) {
        System.out.println("Generating the KDB retrieval artifact ...");
        KdbLoadResult corpus;
        List<KdbCuratedQueries.KdbCuratedQuery> curated;
        try {
            Path corpusRoot = KnowledgeService.packagedCorpusRoot();
            corpus = new KdbEntryLoader().loadAll(corpusRoot);
            curated = KdbCuratedQueries.loadResource("/org/hkijena/jipipe/ai/kdb/curated-queries.json");
        } catch (Exception e) {
            System.err.println("KDB index generation failed while loading the packaged corpus or the curated queries: " + e);
            System.exit(1);
            return;
        }
        // The gate over the loaded inputs: a malformed packaged input must
        // never reach the write path dressed up as a verified artifact.
        List<String> inputProblems = kdbInputProblems(corpus, curated);
        if (!inputProblems.isEmpty()) {
            System.err.println("KDB index generation failed: the packaged KDB input is invalid."
                    + " No KDB index was written.");
            for (String problem : inputProblems) {
                System.err.println("  " + problem);
            }
            System.exit(1);
            return;
        }
        List<KdbEntry> entries = corpus.getEntries();
        KdbRetrievalArtifact.Artifact artifact;
        KnowledgeService service;
        try {
            artifact = KdbRetrievalArtifactGenerator.generate(entries, curated,
                    KdbRetrievalArtifactGenerator.generatorHeaderString());
            service = KdbRetrievalArtifactGenerator.buildTwoLaneService(entries);
        } catch (Exception e) {
            System.err.println("KDB index generation failed while building the retrieval artifact: " + e);
            System.exit(1);
            return;
        }
        List<String> violations = KdbRetrievalArtifactGenerator.binaryViolationsAtLaneCap(curated, service);
        if (!violations.isEmpty()) {
            System.err.println("KDB index generation failed: " + violations.size()
                    + " curated quer" + (violations.size() == 1 ? "y" : "ies")
                    + " violate the binary findability contract. No KDB index was written.");
            for (String violation : violations) {
                System.err.println("  " + violation);
            }
            System.exit(1);
            return;
        }
        KdbRetrievalArtifactGenerator.printObservations(curated, service, System.out);
        try {
            KdbRetrievalArtifactGenerator.writeAndVerify(artifact, output, entries, curated);
        } catch (IllegalStateException e) {
            // The staged write removed its staging file; the destination was
            // never touched by this run, so it is byte-for-byte unchanged.
            System.err.println("KDB index verification failed. The destination is left unchanged.");
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        } catch (IOException e) {
            // The staged write removed its staging file; nothing partial
            // survives here and the destination is unchanged. The claim is
            // exact under the atomic-only publication: a refused atomic
            // move fails before anything is replaced, and every other
            // IOException on this path touches only the staging file.
            System.err.println("Failed to write the KDB index to '" + output + "'. The destination is left unchanged: " + e);
            System.exit(1);
            return;
        }
        System.out.println("KDB retrieval artifact written and verified: " + output
                + " (format " + KdbRetrievalArtifact.FORMAT + ", "
                + artifact.documentTokens().size() + " documents, "
                + artifact.edges().size() + " edges, "
                + artifact.snapshot().size() + " snapshot rows)");
    }

    /**
     * The problems of the loaded KDB inputs, in a stable order: the corpus
     * load's error-severity findings (the integrity gate's failure class;
     * the strictest existing signal, {@link KdbLoadResult#hasErrors()}), an
     * empty corpus, an empty curated query list, and the structural
     * problems of the curated records against the corpus keys. An empty
     * list means the inputs are fit for generation.
     *
     * @param corpus  the loaded corpus (entries plus findings)
     * @param curated the loaded curated queries
     * @return one human-readable problem per line, empty when the inputs are valid
     */
    static List<String> kdbInputProblems(KdbLoadResult corpus,
                                         List<KdbCuratedQueries.KdbCuratedQuery> curated) {
        List<String> problems = new ArrayList<>();
        for (KdbFinding finding : corpus.getFindings()) {
            if (finding.getCode().getSeverity() == KdbFinding.Severity.ERROR) {
                problems.add("Corpus load finding: " + finding);
            }
        }
        if (corpus.getEntries().isEmpty()) {
            problems.add("The packaged KDB corpus is empty");
        }
        if (curated.isEmpty()) {
            problems.add("The curated query list is empty");
        }
        Set<String> entryKeys = new LinkedHashSet<>();
        for (KdbEntry entry : corpus.getEntries()) {
            entryKeys.add(entry.getEntryKey());
        }
        problems.addAll(KdbCuratedQueries.structuralProblems(curated, entryKeys));
        return problems;
    }

    /**
     * True when the JEMB output and the KDB index output resolve to the same
     * file: writing the KDB index there would replace the verified embedding
     * database while the success report claims both artifacts were built.
     * Comparison is by canonical file identity ({@link #canonicalize}), so
     * symbolic links alias two spellings onto one file whether or not the
     * destination's parent directories exist yet.
     *
     * @param outputPath   the JEMB output path (null when the flag is absent)
     * @param kdbIndexPath the KDB index output path (null when the flag is absent)
     * @return true if both paths are non-null and name the same file
     */
    static boolean sameDestinationFile(Path outputPath, Path kdbIndexPath) {
        if (outputPath == null || kdbIndexPath == null) {
            return false;
        }
        return canonicalize(outputPath).equals(canonicalize(kdbIndexPath));
    }

    /**
     * The canonical spelling of a path: an iterative resolver with realpath
     * semantics, independent of whether the path exists (ruling of
     * 2026-12-10, round 4). The absolute path's segments are walked left to
     * right, maintaining the resolved result: a segment that exists is
     * resolved with {@code toRealPath()}; a symbolic link is followed by
     * reading its target and splicing the target's segments at the front of
     * the remaining walk, whether or not the target exists yet (a dangling
     * link is followed symbolically, because the command creates the
     * missing parents later in the run); a segment that does not exist is
     * appended to the not-yet-existing suffix; a {@code ..} cancels
     * textually only inside that suffix and otherwise pops the resolved
     * result (POSIX {@code link/..} semantics, applied after dereferencing);
     * a {@code .} segment is skipped.
     * <p>
     * The dangling-link case is the load-bearing one: with {@code
     * root/link -> root/missing} and {@code missing} absent, an exists()
     * probe would append both spellings verbatim and call them distinct,
     * while a stat after the command's probe created {@code missing}
     * resolves both to the same inode, letting the KDB publication replace
     * the verified JEMB. A symlink loop is bounded by a hop budget; an
     * exhausted budget keeps the remaining segments verbatim.
     * <p>
     * Package-private so the destination tests can exercise the walk
     * directly.
     *
     * @param path the path to canonicalize
     * @return the canonical spelling: real path components for everything
     *         that exists (symlinks dereferenced, including dangling ones),
     *         literal components for the not-yet-existing suffix
     */
    static Path canonicalize(Path path) {
        Path absolute = path.toAbsolutePath();
        Path resolved = absolute.getRoot();
        if (resolved == null) {
            resolved = absolute;
        }
        try {
            resolved = resolved.toRealPath();
        } catch (IOException e) {
            // Even the root could not be resolved: the normalized absolute
            // spelling is the only honest answer.
            return absolute.normalize();
        }
        // The not-yet-existing suffix: segments appended verbatim because
        // nothing below the resolved result exists yet.
        List<String> pending = new ArrayList<>();
        // The remaining walk; spliced link targets are added at the front.
        ArrayDeque<String> queue = new ArrayDeque<>();
        for (int i = absolute.getNameCount() - 1; i >= 0; --i) {
            queue.addFirst(absolute.getName(i).toString());
        }
        int linkBudget = 40;
        while (!queue.isEmpty()) {
            String name = queue.pollFirst();
            if (name.isEmpty() || name.equals(".")) {
                continue;
            }
            if (name.equals("..")) {
                if (!pending.isEmpty()) {
                    // The canceled segment never existed: textual cancel
                    // within the not-yet-existing suffix.
                    pending.remove(pending.size() - 1);
                } else if (resolved.getParent() != null) {
                    // The resolved result is real (every component
                    // resolved), so its parent is the POSIX parent. A `..`
                    // at the file system root stays at the root.
                    resolved = resolved.getParent();
                }
                continue;
            }
            if (!pending.isEmpty()) {
                // Below a segment that does not exist nothing can exist:
                // append verbatim.
                pending.add(name);
                continue;
            }
            Path candidate = resolved.resolve(name);
            if (Files.isSymbolicLink(candidate)) {
                // Follow the link symbolically, whether or not its target
                // exists yet: read the target and splice its segments at
                // the front of the walk.
                if (--linkBudget < 0) {
                    // A symlink loop: keep the segment verbatim instead of
                    // walking in circles.
                    pending.add(name);
                    continue;
                }
                Path target;
                try {
                    target = Files.readSymbolicLink(candidate);
                } catch (IOException e) {
                    // The link cannot be read: keep the segment verbatim.
                    pending.add(name);
                    continue;
                }
                if (target.isAbsolute()) {
                    // The spliced walk restarts at the target's root.
                    Path newRoot = target.getRoot();
                    try {
                        resolved = newRoot.toRealPath();
                    } catch (IOException e) {
                        resolved = newRoot.normalize();
                    }
                }
                // A relative target resolves against the link's parent, the
                // current resolved result: no reset, just splice.
                for (int i = target.getNameCount() - 1; i >= 0; --i) {
                    queue.addFirst(target.getName(i).toString());
                }
                continue;
            }
            if (Files.exists(candidate)) {
                try {
                    resolved = candidate.toRealPath();
                } catch (NoSuchFileException e) {
                    // The target vanished or an intermediate link is
                    // dangling (a race): follow symbolically if it is a
                    // link, otherwise keep the segment verbatim.
                    try {
                        Path target = Files.readSymbolicLink(candidate);
                        if (target.isAbsolute()) {
                            resolved = target.getRoot().normalize();
                        }
                        for (int i = target.getNameCount() - 1; i >= 0; --i) {
                            queue.addFirst(target.getName(i).toString());
                        }
                    } catch (IOException notALink) {
                        pending.add(name);
                    }
                } catch (IOException e) {
                    // The candidate exists but cannot be resolved (a
                    // permission problem on an ancestor, say): keep the
                    // prefix + segment spelling.
                    resolved = candidate;
                }
                continue;
            }
            pending.add(name);
        }
        Path result = resolved;
        for (String segment : pending) {
            result = result.resolve(segment);
        }
        return result;
    }

    /**
     * Best-effort removal of the written output file and any {@code .tmp}
     * residue after a failed read-back verification: the fail-closed contract
     * is that a failed run ships nothing. Only called after the file was moved
     * into place, so the file at the output path is this run's product; an
     * output file that existed before the run (and every pre-move failure
     * path) is never touched by this.
     *
     * @param outputPath the output file path
     */
    private static void deleteWrittenOutput(Path outputPath) {
        try {
            if (Files.deleteIfExists(outputPath)) {
                System.err.println("Removed the unverified output file '" + outputPath + "' (fail-closed: a failed run ships nothing).");
            }
        } catch (IOException e) {
            System.err.println("Warning: could not remove the unverified output file '" + outputPath + "': " + e);
        }
        Path tmpPath = outputPath.resolveSibling(outputPath.getFileName().toString() + TEMP_FILE_SUFFIX);
        try {
            if (Files.deleteIfExists(tmpPath)) {
                System.err.println("Removed the residue file '" + tmpPath + "'.");
            }
        } catch (IOException e) {
            System.err.println("Warning: could not remove the residue file '" + tmpPath + "': " + e);
        }
    }

    /**
     * Waits until the database has built its entries and the build queue has
     * drained (the {@code NodeSearchGoldenSetTest} await shape), bounded at
     * {@link #DATABASE_AWAIT_TIMEOUT_MS}. Exits with status 1 on timeout.
     *
     * @param database the node database
     */
    private static void awaitDatabaseEntries(JIPipeNodeDatabase database) {
        long deadline = System.currentTimeMillis() + DATABASE_AWAIT_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (!database.getEntries().isEmpty() && database.getQueue().isEmpty()) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        System.err.println("The node database did not finish building its entries within " + DATABASE_AWAIT_TIMEOUT_MS + " ms"
                + " (entries built: " + !database.getEntries().isEmpty()
                + ", build queue drained: " + database.getQueue().isEmpty() + ")");
        System.exit(1);
    }

    /**
     * Bit-exact vector comparison: identical raw float bit patterns.
     *
     * @param a the first vector
     * @param b the second vector
     * @return true if both vectors have identical lengths and raw bit patterns
     */
    private static boolean vectorsByteEqual(float[] a, float[] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) {
                return false;
            }
        }
        return true;
    }
}
