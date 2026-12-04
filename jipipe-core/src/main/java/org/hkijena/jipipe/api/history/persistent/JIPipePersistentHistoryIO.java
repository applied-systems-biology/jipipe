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

package org.hkijena.jipipe.api.history.persistent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The IO of the persistent document history (wave D, #1419): persists the
 * project's {@link JIPipePersistentHistory} store into the JIPX container's
 * reserved {@code history/} slot (and reads it back on load). The slot layout
 * is flat and content-addressed (the plan's pinned layout, deliberately NOT
 * the backup store's hash-sharded layout):
 * <pre>
 * history/
 *   manifest.json          the store's manifest envelope (jipipe-document-history v1)
 *   objects/&lt;sha256&gt;       one canonical compact JSON file per object hash
 *   trees/&lt;sha256&gt;         one canonical compact JSON tree document per tree hash
 * </pre>
 * <p>
 * <b>Write</b> ({@link #write}) is called by the JIPX writer AFTER the queued
 * pre-restore snapshot (if any) and the save's own snapshot have been appended
 * to the store, so both entries land in one manifest write. It:
 * <ol>
 * <li>rewrites {@code history/manifest.json} from the store's current timeline
 * (the authoritative, post-trim manifest),</li>
 * <li>writes each referenced tree document to {@code trees/&lt;hash&gt;} and each
 * referenced object to {@code objects/&lt;hash&gt;}, skipping files that already
 * exist (content addressing: identical objects are stored once, dedup),</li>
 * <li>deletes the trees and objects no longer referenced by any surviving entry
 * or the queued pre-restore snapshot (the retention cap's on-disk GC), and</li>
 * <li>registers every {@code history/} container path in the manifest's
 * {@code unknown} map (the {@link org.hkijena.jipipe.api.project.jipx.JIPipeXManifest}
 * reserved-slot contract: "the reserved slots ... appear in unknown when
 * non-empty"), removing stale history registrations when the slot is empty.
 * </ol>
 * The writer runs this inside its {@code synchronized (workspace)} block
 * (after {@code materializeFromModel}, before the zip), and holds the STORE's lock
 * across the writer's append sequence (the queued pre-restore append, the save's
 * append, this write): the store is also mutated on the EDT (manual snapshots,
 * the agent snapshot operation, the time machine's pre-restore queue, the
 * timeline's clear), so this method reads the store through its synchronized
 * accessors while that lock is held, and the manifest it writes is one consistent
 * snapshot of the timeline. The manifest registered here is the one that gets
 * zipped.
 * <p>
 * <b>Read</b> ({@link #read}) is called by the JIPX reader after the parts are
 * read: it parses only {@code history/manifest.json} (the timeline entries,
 * metadata only) and hands them to the store ({@link JIPipePersistentHistory#loadEntries}),
 * setting the store's IO root to the workspace. The trees and objects are NOT
 * loaded: they are read on demand via
 * {@link JIPipePersistentHistory#loadTree} and
 * {@link JIPipePersistentHistory#loadObject}. A container without a
 * {@code history/} slot loads with an empty store (tolerance, never an error).
 * <p>
 * This class is headless (no Swing) and performs plain file IO. It is safe to
 * call from the save-queue thread while the EDT mutates the store: every store
 * read goes through the store's synchronized accessors, and the production
 * caller (the JIPX writer) additionally holds the store lock across its whole
 * append-then-write sequence.
 */
public final class JIPipePersistentHistoryIO {

    private JIPipePersistentHistoryIO() {
    }

    /**
     * Persists the store into the {@code history/} slot of the given workspace
     * directory and registers the slot's paths in the container manifest's
     * unknown map. See the class Javadoc for the exact layout and the
     * append-then-write contract.
     *
     * @param store        the store to persist (its timeline must already be final:
     *                     the queued pre-restore snapshot and the save's own snapshot
     *                     appended)
     * @param workspaceDir the JIPX workspace root (the container entry paths are
     *                     relative to it, so the files land at
     *                     {@code <workspaceDir>/history/...})
     * @throws IOException triggered by file or JSON I/O
     */
    public static void write(JIPipePersistentHistory store, Path workspaceDir) throws IOException {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(workspaceDir, "workspaceDir");

        Path historyDir = workspaceDir.resolve(JIPipePersistentHistory.HISTORY_SLOT_DIR);
        Path manifestFile = historyDir.resolve("manifest.json");
        Path objectsDir = historyDir.resolve("objects");
        Path treesDir = historyDir.resolve("trees");
        Files.createDirectories(objectsDir);
        Files.createDirectories(treesDir);

        // (1) The authoritative manifest (post-trim, post-append).
        ObjectMapper mapper = JsonUtils.getObjectMapper();
        ObjectNode manifest = store.getManifestDocument();
        mapper.writeValue(manifestFile.toFile(), manifest);

        // (2) Collect the referenced trees and objects.
        Map<String, JIPipePersistentHistoryEntry> entriesByHash = new LinkedHashMap<>();
        for (JIPipePersistentHistoryEntry entry : store.getEntries()) {
            entriesByHash.putIfAbsent(entry.getTreeHash(), entry);
        }
        // Public-API belt-and-braces: the only production call site (the JIPX
        // writer) consumes the queue BEFORE calling this, so a queued snapshot
        // is already a timeline entry here. Do not infer a second caller from
        // this branch.
        JIPipePersistentHistoryEntry queued = store.peekQueuedPreRestoreSnapshot();
        if (queued != null) {
            entriesByHash.putIfAbsent(queued.getTreeHash(), queued);
        }
        List<String> referencedTrees = new ArrayList<>(entriesByHash.keySet());

        // The objects referenced by every referenced tree, protected from GC.
        // A tree whose content is in memory contributes its objects directly;
        // a tree loaded from a previous save (content NOT in memory - the
        // reader stores only the manifest) contributes the object hashes listed
        // in its on-disk tree file. Without the on-disk fallback, re-saving a
        // loaded project would delete the loaded entries' objects (they are
        // referenced by their trees, which are themselves referenced by
        // surviving entries).
        java.util.Set<String> referencedObjectHashes = new java.util.HashSet<>();
        Map<String, byte[]> objectsToWrite = new LinkedHashMap<>();
        for (String treeHash : referencedTrees) {
            JIPipeSnapshotContent content = store.getEntryContent(entriesByHash.get(treeHash));
            Path treeFile = treesDir.resolve(treeHash);
            if (content != null) {
                // Write the tree document if absent (idempotent; content-
                // addressed, so an existing file is byte-identical).
                if (!Files.exists(treeFile)) {
                    Files.write(treeFile, content.getTreeDocument());
                }
                for (Map.Entry<String, byte[]> objectEntry : content.getObjects().entrySet()) {
                    referencedObjectHashes.add(objectEntry.getKey());
                    objectsToWrite.putIfAbsent(objectEntry.getKey(), objectEntry.getValue());
                }
            } else if (Files.isRegularFile(treeFile)) {
                // Loaded tree: enumerate its object references from disk.
                // A present but UNPARSEABLE tree document is treated as
                // referenced-but-unenumerable: the tree itself stays
                // referenced (so it is not deleted), its objects cannot be
                // enumerated and therefore are not protected from GC, and
                // the siblings of the broken tree are still written and
                // registered. Without this, one corrupt file would make
                // every subsequent save fail.
                try {
                    JsonNode treeNode = mapper.readTree(treeFile.toFile());
                    if (treeNode != null && treeNode.isObject()) {
                        for (JsonNode value : treeNode) {
                            referencedObjectHashes.add(value.asText());
                        }
                    }
                } catch (IOException e) {
                    // Corrupt on-disk tree (external corruption): keep going.
                }
            }
        }
        // Write any objects that are not yet on disk (content-addressed dedup:
        // an existing file is never rewritten).
        for (Map.Entry<String, byte[]> object : objectsToWrite.entrySet()) {
            Path objectFile = objectsDir.resolve(object.getKey());
            if (!Files.exists(objectFile)) {
                Files.write(objectFile, object.getValue());
            }
        }

        // (3) GC the unreferenced trees and objects (retention trim + clear()).
        gcUnreferencedFiles(objectsDir, treesDir, referencedObjectHashes, referencedTrees);

        // (4) Register the slot's paths in the container manifest's unknown map.
        registerInManifest(workspaceDir, mapper);
    }

    /**
     * Reads the {@code history/} slot of the given workspace directory into the
     * store (manifest only: the timeline entries, metadata; the trees and
     * objects are loaded on demand). A missing slot or a missing
     * {@code manifest.json} leaves the store empty (tolerance).
     *
     * @param workspaceDir the JIPX workspace root (the container entry paths are
     *                     relative to it)
     * @param store        the store to populate (its timeline is replaced)
     * @throws IOException triggered by file or JSON I/O
     */
    public static void read(Path workspaceDir, JIPipePersistentHistory store) throws IOException {
        Objects.requireNonNull(workspaceDir, "workspaceDir");
        Objects.requireNonNull(store, "store");

        Path manifestFile = workspaceDir.resolve(JIPipePersistentHistory.MANIFEST_PATH);
        store.setIoRoot(workspaceDir);
        if (!Files.isRegularFile(manifestFile)) {
            // No history slot: an empty store is the correct state.
            store.loadEntries(List.of());
            return;
        }

        ObjectMapper mapper = JsonUtils.getObjectMapper();
        JsonNode manifest;
        try {
            manifest = mapper.readTree(manifestFile.toFile());
        } catch (IOException e) {
            // A present but UNPARSEABLE manifest is treated as absent (the
            // same tolerance the entry-level skips use below): the project
            // loads with an empty history instead of the whole load failing.
            // The slot's files stay on disk and the next save overwrites the
            // manifest with the store's timeline.
            store.loadEntries(List.of());
            return;
        }
        if (manifest == null || !manifest.isObject()) {
            // A manifest that is not an object document (external
            // corruption) is tolerated the same way.
            store.loadEntries(List.of());
            return;
        }
        JsonNode entriesNode = manifest.get("entries");
        List<JIPipePersistentHistoryEntry> loaded = new ArrayList<>();
        if (entriesNode != null && entriesNode.isArray()) {
            for (JsonNode entryNode : entriesNode) {
                if (!entryNode.isObject()) {
                    continue;
                }
                String id = entryNode.path("id").asText(null);
                String tree = entryNode.path("tree").asText(null);
                if (id == null || tree == null) {
                    // A malformed entry is skipped (tolerance for foreign
                    // manifests); the slot still loads.
                    continue;
                }
                String timestampText = entryNode.path("timestamp").asText("");
                LocalDateTime timestamp;
                try {
                    timestamp = LocalDateTime.parse(timestampText);
                } catch (Exception e) {
                    timestamp = LocalDateTime.now();
                }
                String label = entryNode.path("label").asText(null);
                String description = entryNode.path("description").asText(null);
                loaded.add(new JIPipePersistentHistoryEntry(id, timestamp, label, description, tree));
            }
        }
        store.loadEntries(loaded);
    }

    /**
     * Deletes the {@code history/objects} and {@code history/trees} files that
     * are no longer referenced by any surviving entry or the queued pre-restore
     * snapshot. A file is deleted only when it is not in the referenced set;
     * the referenced set is the union of the in-memory bookkeeping (post-trim)
     * and the on-disk files of the referenced hashes (a referenced hash whose
     * content was not in memory is still referenced and must not be deleted).
     */
    private static void gcUnreferencedFiles(Path objectsDir, Path treesDir,
                                            java.util.Set<String> referencedObjectHashes,
                                            List<String> referencedTreeHashes) throws IOException {
        java.util.Set<String> referencedTrees = new java.util.HashSet<>(referencedTreeHashes);
        if (Files.isDirectory(objectsDir)) {
            try (Stream<Path> walk = Files.list(objectsDir)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    if (!referencedObjectHashes.contains(file.getFileName().toString())) {
                        Files.deleteIfExists(file);
                    }
                }
            }
        }
        if (Files.isDirectory(treesDir)) {
            try (Stream<Path> walk = Files.list(treesDir)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    if (!referencedTrees.contains(file.getFileName().toString())) {
                        Files.deleteIfExists(file);
                    }
                }
            }
        }
    }

    /**
     * Registers every {@code history/} container path present in the workspace
     * into the container manifest's {@code unknown} map (the reserved-slot
     * contract), and removes any stale {@code history/} registrations whose
     * file no longer exists. The value of each registration is the path itself
     * (the same self-mapping the existing unknown/payload entries use).
     */
    private static void registerInManifest(Path workspaceDir, ObjectMapper mapper) throws IOException {
        Path jipxManifestFile = workspaceDir.resolve("jipx.json");
        if (!Files.isRegularFile(jipxManifestFile)) {
            // No container manifest yet (the writer always materializes one
            // before calling this); nothing to register.
            return;
        }
        ObjectNode jipx = (ObjectNode) mapper.readTree(jipxManifestFile.toFile());
        ObjectNode unknown = jipx.has("unknown") && jipx.get("unknown").isObject()
                ? (ObjectNode) jipx.get("unknown")
                : jipx.putObject("unknown");

        // Drop stale history registrations (files removed by GC).
        List<String> stale = new ArrayList<>();
        Iterator<String> fieldNames = unknown.fieldNames();
        while (fieldNames.hasNext()) {
            String key = fieldNames.next();
            if (key.startsWith(JIPipePersistentHistory.HISTORY_SLOT_DIR)
                    && !Files.isRegularFile(workspaceDir.resolve(key))) {
                stale.add(key);
            }
        }
        for (String key : stale) {
            unknown.remove(key);
        }

        // Register every history/ file that now exists.
        Path historyDir = workspaceDir.resolve(JIPipePersistentHistory.HISTORY_SLOT_DIR);
        if (Files.isDirectory(historyDir)) {
            try (Stream<Path> walk = Files.walk(historyDir)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    String relative = workspaceDir.relativize(file).toString().replace(java.io.File.separatorChar, '/');
                    if (!relative.startsWith(JIPipePersistentHistory.HISTORY_SLOT_DIR)) {
                        continue;
                    }
                    if (!unknown.has(relative)) {
                        unknown.put(relative, relative);
                    }
                }
            }
        }

        // The same pretty-printed format the workspace's own manifest write
        // uses (JIPipeLocalProjectWorkspace#writeJson -> JsonUtils.writeJsonPretty):
        // the manifest is container-level text, not a content-addressed object,
        // so re-registering it must not flip its formatting.
        JsonUtils.writeJsonPretty(jipxManifestFile, jipx);
    }
}
