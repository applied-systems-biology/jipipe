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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.events.AbstractJIPipeEvent;
import org.hkijena.jipipe.api.events.JIPipeEventEmitter;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The project-owned store of the persistent document history (wave D, #1419). Unlike the
 * session journal ({@code JIPipeProjectHistoryJournal}, deltas and undo/redo), this store
 * holds FULL-STATE snapshots that are content-addressed and persisted inside the .jipx
 * container's reserved {@code history/} slot (Task 3 wires the writer and reader). The
 * store is the source of truth across reopen: its manifest is the container's, its ids
 * are fresh UUIDs generated at append time, and retention applies the
 * {@code persistent-history-max-snapshots} cap (read from the journal settings sheet at
 * append time; 0 = unlimited, negative = unlimited, no age-based thinning).
 * <p>
 * In-memory footprint: one materialized {@link JIPipeSnapshotContent} per distinct
 * tree hash (deduped, since identical saves reuse the same objects) plus, per entry,
 * only the references. When the retention cap trims the oldest entries (or
 * {@link #clear()} runs), the trees and objects of the dropped snapshots are
 * garbage-collected ({@link #gcUnreferenced()}); objects still referenced by a
 * surviving entry or by the queued pre-restore snapshot are never counted as
 * garbage. File deletion of the GC'd objects and trees is Task 3's IO concern.
 * <p>
 * The queued pre-restore snapshot ({@link #queuePreRestoreSnapshot(String, String, JIPipeSnapshotContent)})
 * is a fully materialized snapshot (object bytes included) that the NEXT save appends
 * BEFORE its own snapshot (the ordering contract is pinned in Task 3's writer test);
 * queuing is a no-op when the content's tree hash equals the newest entry's tree hash
 * (the state is already the newest timeline entry).
 * <p>
 * This class is headless (no IO, no Swing) and thread-safe by monitor: every public
 * method synchronizes on the store, because two threads mutate it concurrently. The
 * EDT holds the interactive mutation sites (the dock's and the timeline's manual
 * snapshot, the agent snapshot operation, the time machine's pre-restore queue, the
 * timeline's clear); the save-queue thread holds the save-time sequence (the JIPX
 * writer appends the queued pre-restore snapshot and the save's own snapshot and
 * persists the slot inside its workspace lock, holding the store lock for the whole
 * sequence). Contention is negligible (every side's work is brief); the mutation
 * sites are mutually excluded by the store lock, not by the EDT.
 * <p>
 * Change notification (the session journal precedent: {@code JIPipeHistoryJournal}'s
 * {@code HistoryChangedEvent}): every state-changing path ({@link #append(String,
 * String, JIPipeSnapshotContent)}, an accepted {@link #queuePreRestoreSnapshot(String,
 * String, JIPipeSnapshotContent)}, and {@link #clear()}) fires a {@link
 * HistoryChangedEvent} through {@link #getHistoryChangedEventEmitter()} at the END of
 * the synchronized method. Listeners run synchronously, reentrantly UNDER the store
 * lock, and on the thread of the mutation: a save-time append fires on the save-queue
 * thread. Listener contracts: keep the work cheap (the lock is held) and marshal any
 * UI work onto the EDT ({@code SwingUtilities.invokeLater}); pure reads never fire.
 */
public class JIPipePersistentHistory {

    /**
     * The manifest envelope format id (stable string literal, pinned in tests).
     */
    public static final String FORMAT_ID = "jipipe-document-history";

    /**
     * The manifest envelope format version (stable literal, pinned in tests).
     */
    public static final int FORMAT_VERSION = 1;

    /**
     * The reserved slot's container entry path: the history manifest document.
     */
    public static final String HISTORY_SLOT_DIR = "history/";
    /**
     * The container entry path of the history manifest document.
     */
    public static final String MANIFEST_PATH = HISTORY_SLOT_DIR + "manifest.json";
    /**
     * The container entry path prefix of the content-addressed object files
     * (flat layout, one file per object hash).
     */
    public static final String OBJECTS_DIR = HISTORY_SLOT_DIR + "objects/";
    /**
     * The container entry path prefix of the tree documents (one file per
     * tree hash).
     */
    public static final String TREES_DIR = HISTORY_SLOT_DIR + "trees/";

    private final JIPipeProject project;
    private final List<JIPipePersistentHistoryEntry> entries = new ArrayList<>();
    private final HistoryChangedEventEmitter historyChangedEventEmitter = new HistoryChangedEventEmitter();
    /**
     * Materialized snapshot per distinct tree hash (deduped: identical saves reuse
     * the same content and its objects).
     */
    private final Map<String, JIPipeSnapshotContent> contents = new LinkedHashMap<>();
    private JIPipePersistentHistoryEntry queuedPreRestoreEntry;
    /**
     * The queue's retention handle: the queued content is readable through the
     * contents map (keyed by tree hash, see {@link #getEntryContent}), and this
     * field marks the queue. Do not simplify it away.
     */
    private JIPipeSnapshotContent queuedPreRestoreContent;
    /**
     * The directory the persistent history's files live in (the JIPX
     * workspace root, set by the reader on load), or null for a store that
     * was never loaded from (or written to) disk.
     */
    private Path ioRoot;

    public JIPipePersistentHistory(JIPipeProject project) {
        this.project = Objects.requireNonNull(project, "project");
    }

    public synchronized JIPipeProject getProject() {
        return project;
    }

    /**
     * The emitter of the store's {@link HistoryChangedEvent}s: fired at the END of
     * every state-changing path ({@link #append(String, String, JIPipeSnapshotContent)},
     * an accepted {@link #queuePreRestoreSnapshot(String, String, JIPipeSnapshotContent)},
     * and {@link #clear()}); never by pure reads. Listeners run synchronously under
     * the store lock (reentrantly, see the class Javadoc) and on the thread of the
     * mutation, so a save-time append notifies on the save-queue thread: UI listeners
     * marshal their refresh onto the EDT.
     */
    public HistoryChangedEventEmitter getHistoryChangedEventEmitter() {
        return historyChangedEventEmitter;
    }

    /**
     * The directory this store loads its trees and objects from (the JIPX
     * workspace root, set by the reader on load), or null when the store was
     * never loaded from disk.
     */
    public synchronized Path getIoRoot() {
        return ioRoot;
    }

    /**
     * Sets the directory this store loads its trees and objects from (the
     * JIPX workspace root). Called by the reader after loading the manifest.
     */
    public synchronized void setIoRoot(Path ioRoot) {
        this.ioRoot = ioRoot;
    }

    /**
     * The timeline entries, ordered oldest first (defensive copy).
     */
    public synchronized List<JIPipePersistentHistoryEntry> getEntries() {
        return new ArrayList<>(entries);
    }

    /**
     * Appends a new timeline entry for the materialized snapshot, generating a fresh
     * UUID id and the current timestamp. The retention cap
     * ({@code persistent-history-max-snapshots}, read from
     * {@link JIPipeHistoryJournalApplicationSettings} at this moment; 0 or a negative
     * value = unlimited) is applied by trimming the OLDEST entries first, and the
     * store then garbage-collects the unreferenced trees and objects of the dropped
     * snapshots ({@link #gcUnreferenced()}).
     *
     * @param label       the human-readable label (e.g. "Saved", "Manual snapshot")
     * @param description the human-readable description (e.g. the file name for saves)
     * @param content     the fully materialized snapshot
     * @return the appended entry
     */
    public synchronized JIPipePersistentHistoryEntry append(String label, String description, JIPipeSnapshotContent content) {
        Objects.requireNonNull(content, "content");
        JIPipePersistentHistoryEntry entry = new JIPipePersistentHistoryEntry(
                UUID.randomUUID().toString(), LocalDateTime.now(), label, description, content.getTreeHash());
        entries.add(entry);
        contents.putIfAbsent(content.getTreeHash(), content);

        int cap = JIPipeHistoryJournalApplicationSettings.getInstance().getPersistentHistoryMaxSnapshots();
        if (cap > 0) {
            while (entries.size() > cap) {
                entries.remove(0);
            }
            gcUnreferenced();
        }
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return entry;
    }

    /**
     * The materialized content of a timeline entry (or of the queued pre-restore
     * snapshot), still held in the store's object bookkeeping; null when the
     * entry's snapshot was dropped by the retention cap (or {@link #clear()}).
     *
     * @param entry the entry
     * @return the content, or null
     */
    public synchronized JIPipeSnapshotContent getEntryContent(JIPipePersistentHistoryEntry entry) {
        Objects.requireNonNull(entry, "entry");
        return contents.get(entry.getTreeHash());
    }

    /**
     * The current retention cap, read from the journal settings sheet
     * ({@code persistent-history-max-snapshots}): 0 (or a negative value) = unlimited.
     */
    public synchronized int getCapacity() {
        return JIPipeHistoryJournalApplicationSettings.getInstance().getPersistentHistoryMaxSnapshots();
    }

    /**
     * Populates this store's timeline from a loaded manifest (the JIPX reader's
     * load seam). Replaces the in-memory timeline with the given entries (oldest
     * first); the entries' trees and objects are NOT loaded (they are read on
     * demand via {@link #loadTree} and {@link #loadObject}).
     *
     * @param loadedEntries the loaded timeline entries, oldest first
     */
    public synchronized void loadEntries(List<JIPipePersistentHistoryEntry> loadedEntries) {
        Objects.requireNonNull(loadedEntries, "loadedEntries");
        entries.clear();
        contents.clear();
        queuedPreRestoreEntry = null;
        queuedPreRestoreContent = null;
        entries.addAll(loadedEntries);
    }

    /**
     * Loads the snapshot tree (path to object hash) for the given tree hash from
     * disk, on demand. The store must have an IO root (see {@link #setIoRoot});
     * this reads {@code history/trees/<treeHash>} as canonical JSON.
     *
     * @param treeHash the snapshot's tree hash
     * @return the tree (path to object hash)
     * @throws IOException triggered by file or JSON I/O, or by a tree document
     *                     that is not a JSON object (a parseable but corrupt
     *                     file refuses here instead of escaping as a cast
     *                     failure downstream)
     */
    public synchronized Map<String, String> loadTree(String treeHash) throws IOException {
        Objects.requireNonNull(treeHash, "treeHash");
        if (ioRoot == null) {
            throw new IllegalStateException("This store has no IO root: the tree '" + treeHash + "' cannot be loaded from disk (set the IO root via the reader)");
        }
        Path treeFile = ioRoot.resolve(TREES_DIR).resolve(treeHash);
        if (!Files.isRegularFile(treeFile)) {
            throw new IOException("The history tree '" + treeHash + "' is missing from " + treeFile);
        }
        JsonNode treeNode = JsonUtils.getObjectMapper().readTree(treeFile.toFile());
        if (treeNode == null || !treeNode.isObject()) {
            throw new IOException("The history tree '" + treeHash + "' is not a JSON object document (" + treeFile + ")");
        }
        Map<String, String> tree = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : treeNode.properties()) {
            tree.put(entry.getKey(), entry.getValue().asText());
        }
        return tree;
    }

    /**
     * Loads the object document stored under the given object hash from disk, on
     * demand. The store must have an IO root (see {@link #setIoRoot}); this reads
     * {@code history/objects/<objectHash>} as canonical JSON.
     *
     * @param objectHash the object's SHA-256 hex
     * @return the object document
     * @throws IOException triggered by file or JSON I/O
     */
    public synchronized JsonNode loadObject(String objectHash) throws IOException {
        Objects.requireNonNull(objectHash, "objectHash");
        if (ioRoot == null) {
            throw new IllegalStateException("This store has no IO root: the object '" + objectHash + "' cannot be loaded from disk (set the IO root via the reader)");
        }
        Path objectFile = ioRoot.resolve(OBJECTS_DIR).resolve(objectHash);
        if (!Files.isRegularFile(objectFile)) {
            throw new IOException("The history object '" + objectHash + "' is missing from " + objectFile);
        }
        return JsonUtils.getObjectMapper().readTree(objectFile.toFile());
    }

    /**
     * Holds the given fully materialized snapshot as the QUEUED PRE-RESTORE
     * snapshot: the next save appends it BEFORE its own snapshot (the ordering
     * contract is pinned in Task 3's writer test). A snapshot whose tree hash equals
     * the newest entry's tree hash is a no-op (the state is already the newest
     * timeline entry; nothing fires); a previously queued snapshot is replaced by
     * this one otherwise. The snapshot's object bytes are kept in the store's
     * bookkeeping (never garbage-collected while queued). Fires a {@link
     * HistoryChangedEvent} when the queue accepted the snapshot (the timeline
     * displays the queued marker).
     *
     * @param label       the human-readable label
     * @param description the human-readable description
     * @param content     the fully materialized snapshot
     */
    public synchronized void queuePreRestoreSnapshot(String label, String description, JIPipeSnapshotContent content) {
        Objects.requireNonNull(content, "content");
        if (!entries.isEmpty()) {
            JIPipePersistentHistoryEntry newest = entries.get(entries.size() - 1);
            if (newest.getTreeHash().equals(content.getTreeHash())) {
                return;
            }
        }
        queuedPreRestoreEntry = new JIPipePersistentHistoryEntry(
                UUID.randomUUID().toString(), LocalDateTime.now(), label, description, content.getTreeHash());
        queuedPreRestoreContent = content;
        contents.putIfAbsent(content.getTreeHash(), content);
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * Whether a pre-restore snapshot is queued for the next save.
     */
    public synchronized boolean hasQueuedPreRestoreSnapshot() {
        return queuedPreRestoreEntry != null;
    }

    /**
     * The queued pre-restore snapshot entry (metadata only), or null when none is queued.
     */
    public synchronized JIPipePersistentHistoryEntry peekQueuedPreRestoreSnapshot() {
        return queuedPreRestoreEntry;
    }

    /**
     * Returns the queued pre-restore snapshot entry and clears the queue; null when
     * nothing is queued. The entry's materialized content stays resolvable via
     * {@link #getEntryContent(JIPipePersistentHistoryEntry)} until the caller
     * re-appends it: between the take and that append the content is referenced by
     * nothing, so a caller that uses this method directly must not let a
     * garbage-collecting append run in that gap (under the store lock the gap is
     * exclusive to the caller anyway). The production save funnel does not use this
     * method directly: it uses {@link #appendQueuedPreRestoreSnapshot()}, which
     * holds the lock across the take and the append.
     */
    public synchronized JIPipePersistentHistoryEntry takeQueuedPreRestoreSnapshot() {
        JIPipePersistentHistoryEntry entry = queuedPreRestoreEntry;
        queuedPreRestoreEntry = null;
        queuedPreRestoreContent = null;
        return entry;
    }

    /**
     * The save funnel's atomic first step (called by the JIPX writer on the
     * save-queue thread): if a pre-restore snapshot is queued, it takes the queue
     * and appends the queued snapshot as the timeline's newest entry in ONE lock
     * hold, and returns the appended entry; null when nothing is queued. Holding
     * the lock across the take and the append closes the take/append gap of
     * {@link #takeQueuedPreRestoreSnapshot()} (a concurrent append's retention
     * trim can never garbage-collect the queued content in between), so the
     * queued entry always lands before the save's own snapshot.
     * <p>
     * The store lock is reentrant: this method enters {@link
     * #takeQueuedPreRestoreSnapshot()} and {@link #append(String, String,
     * JIPipeSnapshotContent)} without releasing.
     *
     * @return the appended entry, or null when nothing was queued
     */
    public synchronized JIPipePersistentHistoryEntry appendQueuedPreRestoreSnapshot() {
        JIPipeSnapshotContent content = queuedPreRestoreContent;
        if (content == null) {
            return null;
        }
        JIPipePersistentHistoryEntry queued = takeQueuedPreRestoreSnapshot();
        // Reentrantly enters append(), which fires the HistoryChangedEvent for the
        // whole state change (exactly once, after the entry landed)
        return append(queued.getLabel(), queued.getDescription(), content);
    }

    /**
     * The timeline entry with the given id (the queued pre-restore snapshot is not a
     * timeline entry yet and is not searched), or null when the id is unknown.
     */
    public synchronized JIPipePersistentHistoryEntry getEntryById(String id) {
        Objects.requireNonNull(id, "id");
        for (JIPipePersistentHistoryEntry entry : entries) {
            if (entry.getId().equals(id)) {
                return entry;
            }
        }
        return null;
    }

    /**
     * Drops all entries AND any queued snapshot (fired by the timeline's Clear action
     * and nothing else). The materialized contents are released as well. Fires a
     * {@link HistoryChangedEvent}.
     */
    public synchronized void clear() {
        entries.clear();
        queuedPreRestoreEntry = null;
        queuedPreRestoreContent = null;
        contents.clear();
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * Removes the unreferenced trees and objects from the store's in-memory
     * bookkeeping: a content is kept when its tree hash is still referenced by a
     * surviving timeline entry or by the queued pre-restore snapshot, otherwise it
     * is dropped. This is pure bookkeeping here; the deletion of the corresponding
     * {@code history/objects/} and {@code history/trees/} files is Task 3's IO
     * concern.
     *
     * @return the number of removed snapshot contents (each a tree document plus its objects)
     */
    public synchronized int gcUnreferenced() {
        int removed = 0;
        for (String treeHash : new ArrayList<>(contents.keySet())) {
            if (isReferenced(treeHash)) {
                continue;
            }
            contents.remove(treeHash);
            removed++;
        }
        return removed;
    }

    /**
     * The manifest envelope for the in-memory store:
     * {@code {"format": "jipipe-document-history", "version": 1, "entries": [...]}}
     * with the entries ordered oldest first, each as
     * {@code {"id", "timestamp" (ISO-8601 string), "label", "description", "tree"}}.
     * Task 3's writer persists this document to {@code history/manifest.json}.
     *
     * @return the manifest document as a Jackson object node
     */
    public synchronized ObjectNode getManifestDocument() {
        ObjectMapper mapper = JsonUtils.getObjectMapper();
        ArrayNode array = mapper.createArrayNode();
        for (JIPipePersistentHistoryEntry entry : entries) {
            array.add(entryNode(mapper, entry));
        }
        return manifestOf(mapper, array);
    }

    /**
     * The manifest envelope for a given timeline (e.g. the timeline the NEXT save
     * will persist: the queued pre-restore entry first, then the current entries,
     * then the save's own entry).
     *
     * @param timeline the entries, oldest first
     * @return the manifest document as a Jackson object node
     */
    public static ObjectNode manifestOfEntries(List<JIPipePersistentHistoryEntry> timeline) {
        ObjectMapper mapper = JsonUtils.getObjectMapper();
        ArrayNode array = mapper.createArrayNode();
        for (JIPipePersistentHistoryEntry entry : timeline) {
            array.add(entryNode(mapper, entry));
        }
        return manifestOf(mapper, array);
    }

    private static ObjectNode entryNode(ObjectMapper mapper, JIPipePersistentHistoryEntry entry) {
        ObjectNode node = mapper.createObjectNode();
        node.put("id", entry.getId());
        node.put("timestamp", entry.getTimestamp().toString());
        node.put("label", entry.getLabel());
        node.put("description", entry.getDescription());
        node.put("tree", entry.getTreeHash());
        return node;
    }

    private static ObjectNode manifestOf(ObjectMapper mapper, ArrayNode entriesArray) {
        ObjectNode node = mapper.createObjectNode();
        node.put("format", FORMAT_ID);
        node.put("version", FORMAT_VERSION);
        node.set("entries", entriesArray);
        return node;
    }

    private boolean isReferenced(String treeHash) {
        for (JIPipePersistentHistoryEntry entry : entries) {
            if (entry.getTreeHash().equals(treeHash)) {
                return true;
            }
        }
        return queuedPreRestoreEntry != null && queuedPreRestoreEntry.getTreeHash().equals(treeHash);
    }

    @Override
    public synchronized String toString() {
        return "JIPipePersistentHistory{entries=" + entries.size() + ", queued=" + (queuedPreRestoreEntry != null) + "}";
    }

    /**
     * Listener for {@link HistoryChangedEvent}s of a persistent history store.
     * Listeners are called synchronously, reentrantly under the store lock, and on
     * the thread of the state change (an EDT mutation notifies on the EDT; the
     * save-time append notifies on the save-queue thread): keep the listener work
     * cheap and marshal any UI work onto the EDT.
     */
    public interface HistoryChangedEventListener {

        void onHistoryChangedEvent(HistoryChangedEvent event);
    }

    /**
     * Event when the store's state changed (an entry was appended, a pre-restore
     * snapshot was queued, or the store was cleared). Carries only the store:
     * listeners read the new state through it (the journal's event shape).
     */
    public static class HistoryChangedEvent extends AbstractJIPipeEvent {

        private final JIPipePersistentHistory history;

        public HistoryChangedEvent(JIPipePersistentHistory history) {
            super(history);
            this.history = history;
        }

        public JIPipePersistentHistory getHistory() {
            return history;
        }
    }

    public static class HistoryChangedEventEmitter extends JIPipeEventEmitter<HistoryChangedEvent, HistoryChangedEventListener> {

        @Override
        protected void call(HistoryChangedEventListener historyChangedEventListener, HistoryChangedEvent event) {
            historyChangedEventListener.onHistoryChangedEvent(event);
        }
    }
}
