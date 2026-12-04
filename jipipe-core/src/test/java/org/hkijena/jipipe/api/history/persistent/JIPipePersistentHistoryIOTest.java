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
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.datatypes.JIPipeCompartmentOutputData;
import org.hkijena.jipipe.api.data.JIPipeDefaultMutableSlotConfiguration;
import org.hkijena.jipipe.api.data.JIPipeInputDataSlot;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.jipx.JIPipeXManifest;
import org.hkijena.jipipe.api.project.jipx.JIPipeXProjectWriter;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.contexts.UnspecifiedValidationReportContext;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the JIPX container integration of the persistent document history
 * (wave D, #1419): the reserved {@code history/} slot (manifest + objects +
 * trees) is appended atomically with every .jipx save (inside the writer's
 * workspace lock), read back on load, and the round-trip contract holds
 * (append-only, verbatim, deduped, self-healing on a failed save, the queued
 * pre-restore snapshot landing before the save's own snapshot).
 * <p>
 * Headless: real projects, the real {@link JIPipeXProjectWriter} against a
 * {@code @TempDir}, and the content-first read dispatch
 * ({@link JIPipeProject#loadProject}). Public API only, no reflection, no Swing.
 */
public class JIPipePersistentHistoryIOTest {

    @TempDir
    Path tmp;

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * The fixture: a project with two connected compartments "A" and "B"
     * (A has an output slot, so the project graph holds the auto-created
     * compartment-output node with its derived visibility in B) and three
     * capability-picked nodes (two in A connected by one edge, one in B).
     * Mirrors {@code JIPipePersistentSnapshotsTest} so the snapshot tree is
     * non-trivial (multiple per-element objects + whole-document objects).
     */
    private static final class Fixture {
        JIPipeProject project;
        JIPipeGraphNode nodeA;
        JIPipeGraphNode nodeB;
        UUID nodeAUuid;
        UUID nodeBUuid;
    }

    private static Fixture fixture() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        Fixture f = new Fixture();
        f.project = new JIPipeProject();
        JIPipeProjectCompartment a = f.project.addCompartment("A");
        JIPipeProjectCompartment b = f.project.addCompartment("B");
        JIPipeDefaultMutableSlotConfiguration compartmentSlots =
                (JIPipeDefaultMutableSlotConfiguration) a.getSlotConfiguration();
        compartmentSlots.addOutputSlot("Out", "Compartment output", JIPipeCompartmentOutputData.class, true);
        f.project.connectCompartments(a, b);

        f.nodeA = infos.get(0).newInstance();
        f.nodeA.setCustomName("Renamed node");
        f.nodeAUuid = f.project.getGraph().insertNode(f.nodeA, a.getProjectCompartmentUUID());
        f.nodeB = infos.get(0).newInstance();
        f.nodeBUuid = f.project.getGraph().insertNode(f.nodeB, a.getProjectCompartmentUUID());
        JIPipeGraphNode nodeC = infos.get(0).newInstance();
        f.project.getGraph().insertNode(nodeC, b.getProjectCompartmentUUID());

        boolean connected = false;
        outer:
        for (JIPipeOutputDataSlot out : f.nodeA.getOutputSlots()) {
            for (JIPipeInputDataSlot in : f.nodeB.getInputSlots()) {
                if (f.project.getGraph().canConnectFast(out, in, true)) {
                    f.project.getGraph().connect(out, in);
                    connected = true;
                    break outer;
                }
            }
        }
        assumeTrue(connected, "no compatible slot pair for the candidate node type");
        return f;
    }

    private static List<JIPipeNodeInfo> findConnectableNodeInfos() {
        List<JIPipeNodeInfo> result = new ArrayList<>();
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                JIPipeGraphNode instance = info.newInstance();
                if (!instance.getInputSlots().isEmpty() && !instance.getOutputSlots().isEmpty()) {
                    result.add(info);
                }
            } catch (Exception ignored) {
                // Uninstantiable node types are skipped
            }
        }
        return result;
    }

    /**
     * The real writer save seam (what {@link JIPipeProject#saveProject} and the
     * GUI save both dispatch to for a .jipx target): materialize, append the
     * history, zip, self-verify, atomic move.
     */
    private static void saveAsJipx(JIPipeProject project, Path target) throws IOException {
        new JIPipeXProjectWriter().write(project, target, JIPipeProgressInfo.SILENT);
    }

    private static JIPipeProject loadProject(Path path, JIPipeValidationReportContext context) throws IOException {
        return JIPipeProject.loadProject(path, context, new JIPipeValidationReport(), new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);
    }

    /**
     * Reads a single zip entry's bytes.
     */
    private static byte[] readZipEntry(Path zipPath, String entryName) throws IOException {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            ZipEntry entry = zip.getEntry(entryName);
            assertNotNull(entry, "the zip must contain the entry '" + entryName + "'");
            try (InputStream is = zip.getInputStream(entry)) {
                return is.readAllBytes();
            }
        }
    }

    private static boolean zipContains(Path zipPath, String entryName) throws IOException {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            return zip.getEntry(entryName) != null;
        }
    }

    private static List<String> historyEntries(Path zipPath) throws IOException {
        List<String> result = new ArrayList<>();
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            Enumeration<? extends ZipEntry> it = zip.entries();
            while (it.hasMoreElements()) {
                String name = it.nextElement().getName();
                if (name.startsWith("history/")) {
                    result.add(name);
                }
            }
        }
        result.sort(String::compareTo);
        return result;
    }

    private static JsonNode jipxManifest(Path zipPath) throws IOException {
        return JsonUtils.getObjectMapper().readTree(readZipEntry(zipPath, JIPipeXManifest.MANIFEST_FILE_NAME));
    }

    private static JsonNode historyManifest(Path zipPath) throws IOException {
        return JsonUtils.getObjectMapper().readTree(readZipEntry(zipPath, JIPipePersistentHistory.MANIFEST_PATH));
    }

    private static long countObjects(Path zipPath) throws IOException {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            long count = 0;
            Enumeration<? extends ZipEntry> it = zip.entries();
            while (it.hasMoreElements()) {
                String name = it.nextElement().getName();
                if (name.startsWith("history/objects/") && name.length() > "history/objects/".length()) {
                    count++;
                }
            }
            return count;
        }
    }

    /**
     * A mutation that changes exactly one node's state (its custom name = the
     * node's {@code jipipe:node:name} parameter), so the re-saved snapshot has
     * a different tree hash but shares every other object with the first.
     */
    private static void mutateNode(Fixture f) {
        f.nodeA.setCustomName("Renamed node v2");
    }

    // ---------------------------------------------------------------------
    // 1. firstSaveAppendsOneSnapshot
    // ---------------------------------------------------------------------

    @Test
    void firstSaveAppendsOneSnapshot() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("first.jipx");
        saveAsJipx(f.project, target);

        // The slot is present and populated.
        assertTrue(zipContains(target, JIPipePersistentHistory.MANIFEST_PATH),
                "the first save must write history/manifest.json");
        long objects = countObjects(target);
        assertTrue(objects > 0, "the first save must populate history/objects/ (got " + objects + ")");
        List<String> historyEntries = historyEntries(target);
        assertTrue(historyEntries.stream().anyMatch(name -> name.startsWith("history/trees/")),
                "the first save must populate history/trees/; entries: " + historyEntries);

        // The manifest has exactly 1 entry, labeled "Saved", description = file name.
        JsonNode manifest = historyManifest(target);
        assertEquals(JIPipePersistentHistory.FORMAT_ID, manifest.path("format").asText(),
                "the history manifest carries the format id");
        assertEquals(JIPipePersistentHistory.FORMAT_VERSION, manifest.path("version").asInt(),
                "the history manifest carries the format version");
        assertEquals(1, manifest.path("entries").size(), "the first save appends exactly one history entry");
        JsonNode entry = manifest.path("entries").get(0);
        assertEquals("Saved", entry.path("label").asText(), "the automatic save entry is labeled 'Saved'");
        assertEquals("first.jipx", entry.path("description").asText(),
                "the automatic save entry's description is the file name");
        assertNotNull(entry.path("id").asText(), "the entry has an id");
        assertFalse(entry.path("tree").asText().isBlank(), "the entry references a tree hash");
        assertNotNull(entry.path("timestamp").asText(), "the entry has a timestamp");

        // The container manifest's unknown map lists the history paths.
        JsonNode jipx = jipxManifest(target);
        JsonNode unknown = jipx.path("unknown");
        assertTrue(unknown.isObject(), "the jipx.json manifest has an unknown map");
        assertTrue(unknown.has(JIPipePersistentHistory.MANIFEST_PATH),
                "the unknown map registers history/manifest.json");
        long unknownHistoryFiles = unknown.size();
        assertTrue(unknownHistoryFiles >= 1 + objects,
                "the unknown map registers the history/ files (manifest + objects + trees)");
    }

    // ---------------------------------------------------------------------
    // 2. reSaveAppendsAndPreservesVerbatim
    // ---------------------------------------------------------------------

    @Test
    void reSaveAppendsAndPreservesVerbatim() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("re.jipx");
        saveAsJipx(f.project, target);

        // The FIRST entry's manifest JSON is captured for the verbatim check.
        JsonNode firstManifest = historyManifest(target);
        JsonNode firstEntry = firstManifest.path("entries").get(0);
        String firstTreeHash = firstEntry.path("tree").asText();
        String firstId = firstEntry.path("id").asText();

        // Mutate and re-save (same target).
        mutateNode(f);
        saveAsJipx(f.project, target);

        JsonNode secondManifest = historyManifest(target);
        assertEquals(2, secondManifest.path("entries").size(), "the re-save appends a second history entry");
        // The FIRST entry is byte-identical to before (append-only, verbatim).
        JsonNode nowFirstEntry = secondManifest.path("entries").get(0);
        assertArrayEquals(
                JsonUtils.getObjectMapper().writeValueAsBytes(firstEntry),
                JsonUtils.getObjectMapper().writeValueAsBytes(nowFirstEntry),
                "the first history entry must be byte-identical after the re-save (append-only)");
        assertEquals(firstTreeHash, nowFirstEntry.path("tree").asText(), "the first entry's tree hash is preserved");
        assertEquals(firstId, nowFirstEntry.path("id").asText(), "the first entry's id is preserved");
        // The new entry is distinct (different tree hash).
        String secondTreeHash = secondManifest.path("entries").get(1).path("tree").asText();
        assertNotEquals(firstTreeHash, secondTreeHash, "the re-save appends a distinct tree");
        assertEquals("Saved", secondManifest.path("entries").get(1).path("label").asText());

        // The first tree/objects still exist in the container (content
        // addressing: deduped objects are never deleted while referenced by a
        // surviving entry). Read the tree once, then check its objects with a
        // single open ZipFile.
        assertTrue(zipContains(target, JIPipePersistentHistory.TREES_DIR + firstTreeHash),
                "the first entry's tree document must survive the re-save");
        JsonNode firstTree = JsonUtils.getObjectMapper()
                .readTree(readZipEntry(target, JIPipePersistentHistory.TREES_DIR + firstTreeHash));
        assertTrue(firstTree.size() > 0, "the first tree document is non-empty");
        try (ZipFile zip = new ZipFile(target.toFile())) {
            for (Map.Entry<String, JsonNode> object : firstTree.properties()) {
                String objectName = JIPipePersistentHistory.OBJECTS_DIR + object.getValue().asText();
                assertNotNull(zip.getEntry(objectName),
                        "the first entry's object " + object.getKey() + " (" + objectName + ") must survive the re-save");
            }
        }
    }

    // ---------------------------------------------------------------------
    // 3. identicalSavesDedup
    // ---------------------------------------------------------------------

    @Test
    void identicalSavesDedup() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("dedup.jipx");
        saveAsJipx(f.project, target);

        JsonNode firstManifest = historyManifest(target);
        String treeHash = firstManifest.path("entries").get(0).path("tree").asText();
        long objectsBefore = countObjects(target);

        // Re-save WITHOUT any change.
        saveAsJipx(f.project, target);

        JsonNode secondManifest = historyManifest(target);
        assertEquals(2, secondManifest.path("entries").size(), "a no-change re-save still appends an entry");
        assertEquals(treeHash, secondManifest.path("entries").get(1).path("tree").asText(),
                "the no-change re-save reuses the SAME tree hash (dedup)");
        assertEquals(objectsBefore, countObjects(target),
                "a no-change re-save must not add new objects/ files (dedup)");
    }

    // ---------------------------------------------------------------------
    // 4. loadRestoresTheStore
    // ---------------------------------------------------------------------

    @Test
    void loadRestoresTheStore() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("load.jipx");
        saveAsJipx(f.project, target);
        JsonNode savedManifest = historyManifest(target);

        // Load into a NEW project (the reader dispatches ZIP -> JIPX reader).
        JIPipeProject loaded = loadProject(target, new UnspecifiedValidationReportContext());

        JIPipePersistentHistory store = loaded.getPersistentHistory();
        List<JIPipePersistentHistoryEntry> entries = store.getEntries();
        assertEquals(savedManifest.path("entries").size(), entries.size(),
                "the loaded store's entry count equals the container manifest's");
        for (int i = 0; i < entries.size(); i++) {
            JsonNode expected = savedManifest.path("entries").get(i);
            assertEquals(expected.path("id").asText(), entries.get(i).getId(), "entry id matches");
            assertEquals(expected.path("tree").asText(), entries.get(i).getTreeHash(), "entry tree hash matches");
            assertEquals(expected.path("label").asText(), entries.get(i).getLabel(), "entry label matches");
        }

        // Trees load on demand (the IO root is set by the reader). This must
        // happen while the project is open: close() deletes the temp base that
        // holds the extracted workspace (the store's IO root).
        assertNotNull(store.getIoRoot(), "the loaded store has its IO root set");
        String treeHash = entries.get(0).getTreeHash();
        Map<String, String> tree = store.loadTree(treeHash);
        assertFalse(tree.isEmpty(), "the on-demand tree load is non-empty");
        // Every tree path's object loads on demand and is a JSON value
        // (per-element and whole-part objects are JSON objects, but the
        // dependencies part is a JSON array - both are valid objects). Record
        // the object container paths of the loaded entry so the GC regression
        // below can check they survive a re-save of the loaded project.
        java.util.Set<String> loadedObjectPaths = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, String> path : tree.entrySet()) {
            JsonNode object = store.loadObject(path.getValue());
            assertNotNull(object, "the object at " + path.getKey() + " loads");
            assertTrue(object.isObject() || object.isArray(),
                    "the object at " + path.getKey() + " is a JSON document (object or array)");
            loadedObjectPaths.add(JIPipePersistentHistory.OBJECTS_DIR + path.getValue());
        }

        // Load-then-save GC regression: the loaded entries' content is NOT in
        // the loaded store's in-memory bookkeeping (the reader stores only the
        // manifest). Mutate a regular node of the loaded project so the re-save
        // appends a DISTINCT tree (otherwise it reuses the loaded tree's content,
        // hiding the gap), then re-save: the GC must not delete the loaded
        // entries' object files (they are referenced by their trees, which are
        // referenced by surviving entries).
        JIPipeGraphNode loadedNode = null;
        for (JIPipeGraphNode n : loaded.getGraph().getGraphNodes()) {
            if (!"jipipe:compartment-output".equals(n.getInfo().getId())) {
                loadedNode = n;
                break;
            }
        }
        assumeTrue(loadedNode != null, "no regular node in the loaded graph");
        loadedNode.setCustomName("Loaded mutation");
        Path reSaveTarget = tmp.resolve("load-resave.jipx");
        saveAsJipx(loaded, reSaveTarget);
        JsonNode afterLoadSave = historyManifest(reSaveTarget);
        // The re-save appended its own "Saved" entry to the loaded timeline
        // (1 loaded + 1 appended = 2, subject to the retention cap).
        assertEquals(2, afterLoadSave.path("entries").size(),
                "the loaded project's re-save appends one entry to the loaded timeline");
        // Guard: the mutation must have produced a distinct tree, otherwise the
        // re-save reuses the loaded tree's content and the GC gap is hidden.
        String loadedTreeHash = afterLoadSave.path("entries").get(0).path("tree").asText();
        String reSavedTreeHash = afterLoadSave.path("entries").get(1).path("tree").asText();
        assertNotEquals(loadedTreeHash, reSavedTreeHash,
                "the mutation must change the tree, so the re-save's content differs from the loaded entry's");
        // The loaded entry's object files must survive the re-save's GC.
        try (ZipFile zip = new ZipFile(reSaveTarget.toFile())) {
            for (String objectPath : loadedObjectPaths) {
                assertNotNull(zip.getEntry(objectPath),
                        "a loaded entry's object " + objectPath
                                + " must survive a re-save of the loaded project (GC must keep objects referenced by loaded trees)");
            }
        }
        loaded.close(JIPipeProgressInfo.SILENT);
    }

    // ---------------------------------------------------------------------
    // 5. absentHistoryTolerated
    // ---------------------------------------------------------------------

    @Test
    void absentHistoryTolerated() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("absent.jipx");
        saveAsJipx(f.project, target);
        assertNotNull(historyManifest(target), "the container has history before stripping");

        // Hand-strip history/ from the saved container (rebuild the zip
        // without any history/ entry).
        Path stripped = tmp.resolve("absent-stripped.jipx");
        try (ZipFile zip = new ZipFile(target.toFile());
             java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(stripped))) {
            Enumeration<? extends ZipEntry> it = zip.entries();
            while (it.hasMoreElements()) {
                ZipEntry entry = it.nextElement();
                if (entry.getName().startsWith("history/")) {
                    continue;
                }
                zos.putNextEntry(new ZipEntry(entry.getName()));
                try (InputStream is = zip.getInputStream(entry)) {
                    is.transferTo(zos);
                }
                zos.closeEntry();
            }
        }

        // The stripped container loads with an empty store (tolerance).
        JIPipeProject loaded = loadProject(stripped, new UnspecifiedValidationReportContext());
        loaded.close(JIPipeProgressInfo.SILENT);
        JIPipePersistentHistory store = loaded.getPersistentHistory();
        assertEquals(0, store.getEntries().size(),
                "a container without a history/ slot loads with an empty store");
    }

    // ---------------------------------------------------------------------
    // 6. jipSavesNeverAppend
    // ---------------------------------------------------------------------

    @Test
    void jipSavesNeverAppend() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("legacy.jip");
        // Save as .jip (the legacy monolith writer, dispatched by extension).
        f.project.saveProject(target, true);

        // A .jip is not a zip container; the legacy writer never appends history.
        assertFalse(target.toString().endsWith(".jipx"), "the target is a legacy .jip path");
        assertTrue(Files.isRegularFile(target), "the legacy .jip file exists");
        // The monolith document has no history slot (it is not a zip at all).
        String content = Files.readString(target);
        assertFalse(content.contains("history/objects/"),
                "a .jip save must not carry the history slot");
        // The project's persistent store is also empty (nothing was appended).
        assertEquals(0, f.project.getPersistentHistory().getEntries().size(),
                "a .jip save must not append to the persistent history store");
    }

    /**
     * The jipx-save-then-jip-save hardening: a project that already holds a
     * NON-EMPTY persistent history (from a .jipx save) then saves to a legacy
     * .jip. The .jip save must neither APPEND a snapshot (the store's entry
     * count is unchanged) nor CLOBBER the existing store (the original entry's
     * id and tree hash survive). The .jip monolith has no history slot, so a
     * .jip save is not a document-history producer at all.
     */
    @Test
    void jipSaveAfterJipxNeitherAppendsNorClobbers() throws IOException {
        Fixture f = fixture();
        Path jipxTarget = tmp.resolve("mixed.jipx");
        saveAsJipx(f.project, jipxTarget);
        // Establish a non-empty store.
        assertEquals(1, f.project.getPersistentHistory().getEntries().size(),
                "precondition: one entry after the .jipx save");
        JIPipePersistentHistoryEntry original = f.project.getPersistentHistory().getEntries().get(0);
        String originalId = original.getId();
        String originalTree = original.getTreeHash();

        // Now save to a legacy .jip path (dispatched by extension).
        Path jipTarget = tmp.resolve("mixed.jip");
        f.project.saveProject(jipTarget, false);
        assertTrue(Files.isRegularFile(jipTarget), "the legacy .jip file exists");

        // The store is UNCHANGED: no append, no clobber.
        List<JIPipePersistentHistoryEntry> after = f.project.getPersistentHistory().getEntries();
        assertEquals(1, after.size(),
                "a .jip save must not append to a non-empty store (still " + after.size() + " entries)");
        assertEquals(originalId, after.get(0).getId(),
                "a .jip save must not clobber the original entry's id");
        assertEquals(originalTree, after.get(0).getTreeHash(),
                "a .jip save must not clobber the original entry's tree hash");
    }

    // ---------------------------------------------------------------------
    // 7. failedSaveSelfHealsOnNextSave
    // ---------------------------------------------------------------------

    @Test
    void failedSaveSelfHealsOnNextSave() throws IOException {
        Fixture f = fixture();
        Path goodTarget = tmp.resolve("selfheal.jipx");
        saveAsJipx(f.project, goodTarget);
        JsonNode before = historyManifest(goodTarget);
        assertEquals(1, before.path("entries").size(), "precondition: one entry after the first save");
        byte[] goodContainerBefore = Files.readAllBytes(goodTarget);

        // A target whose PARENT IS A REGULAR FILE: the write fails
        // (ENOTDIR for every user - never permission bits). The store still
        // holds the appended entry (self-healing: the container is not
        // updated, but the in-memory store is).
        Path blockFile = tmp.resolve("blocker");
        Files.createFile(blockFile);
        Path impossibleTarget = blockFile.resolve("impossible.jipx");
        assertThrows(IOException.class, () -> saveAsJipx(f.project, impossibleTarget),
                "a save to a target whose parent is a regular file must fail");

        // The OLD container is unchanged.
        assertArrayEquals(goodContainerBefore, Files.readAllBytes(goodTarget),
                "a failed save must not modify the existing container");
        // The store holds the appended entry (in memory), the container lacks it:
        // the first save appended entry #1, the failed save appended entry #2.
        assertEquals(2, f.project.getPersistentHistory().getEntries().size(),
                "the failed save still appended the entry to the in-memory store (self-healing)");

        // A following successful save persists the entry (entry #3).
        mutateNode(f);
        saveAsJipx(f.project, goodTarget);
        JsonNode after = historyManifest(goodTarget);
        assertEquals(3, after.path("entries").size(),
                "the next successful save persists the self-healed entry");
    }

    // ---------------------------------------------------------------------
    // 8. queuedPreRestoreSnapshotLandsBeforeTheSaveSnapshot
    // ---------------------------------------------------------------------

    @Test
    void queuedPreRestoreSnapshotLandsBeforeTheSaveSnapshot() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("queue.jipx");
        // First save establishes the timeline (one entry, the current state).
        saveAsJipx(f.project, target);
        String currentTreeHash = f.project.getPersistentHistory().getEntries().get(0).getTreeHash();

        // Queue a pre-restore snapshot for a DIFFERENT state (so it is not a
        // no-op against the newest entry). Use a hand-built content with a
        // distinct tree hash (the queue only checks the tree hash, not the
        // objects, for the no-op).
        JIPipeSnapshotContent queuedContent = stubContent("pre-restore-state");
        assertNotEquals(currentTreeHash, queuedContent.getTreeHash(),
                "the queued state differs from the current state");
        f.project.getPersistentHistory().queuePreRestoreSnapshot("Pre-restore", "queued for the next save", queuedContent);
        assertTrue(f.project.getPersistentHistory().hasQueuedPreRestoreSnapshot(), "the pre-restore snapshot is queued");

        // Save: the queued entry must land BEFORE the save's own "Saved"
        // entry. The first save already appended one entry (index 0), so the
        // save appends the queued entry (index 1) then its own (index 2).
        saveAsJipx(f.project, target);
        JsonNode manifest = historyManifest(target);
        assertEquals(3, manifest.path("entries").size(), "the save appends the queued entry + its own entry (after the first save's entry)");
        assertEquals("Pre-restore", manifest.path("entries").get(1).path("label").asText(),
                "the queued pre-restore entry lands BEFORE the save's own snapshot");
        assertEquals(queuedContent.getTreeHash(), manifest.path("entries").get(1).path("tree").asText(),
                "the queued entry is the pre-restore snapshot");
        assertEquals("Saved", manifest.path("entries").get(2).path("label").asText(),
                "the save's own snapshot lands AFTER the queued entry");
        assertEquals("queue.jipx", manifest.path("entries").get(2).path("description").asText(),
                "the save's own snapshot is labeled 'Saved' with the file name");
        // The queue is consumed (cleared) after the save.
        assertFalse(f.project.getPersistentHistory().hasQueuedPreRestoreSnapshot(),
                "the queued pre-restore snapshot is consumed by the save");
    }

    /**
     * A stub snapshot with a deterministic, distinct tree hash (one object).
     */
    private static JIPipeSnapshotContent stubContent(String name) {
        byte[] objectBytes = ("{" + name + "-object}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String objectHash = sha256Hex(objectBytes);
        Map<String, byte[]> objects = new java.util.LinkedHashMap<>();
        objects.put(objectHash, objectBytes);
        Map<String, String> tree = new java.util.LinkedHashMap<>();
        tree.put(name + "/document", objectHash);
        return new JIPipeSnapshotContent(tree, objects);
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
