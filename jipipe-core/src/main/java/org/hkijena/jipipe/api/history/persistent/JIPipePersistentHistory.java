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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.hkijena.jipipe.utils.json.JsonUtils;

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
 * This class is headless (no IO, no Swing) and is not synchronized: a JIPipe project's
 * operations run on the EDT or on the project's save queue, matching the session
 * journal's single-threaded usage.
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

    private final JIPipeProject project;
    private final List<JIPipePersistentHistoryEntry> entries = new ArrayList<>();
    /**
     * Materialized snapshot per distinct tree hash (deduped: identical saves reuse
     * the same content and its objects).
     */
    private final Map<String, JIPipeSnapshotContent> contents = new LinkedHashMap<>();
    private JIPipePersistentHistoryEntry queuedPreRestoreEntry;
    private JIPipeSnapshotContent queuedPreRestoreContent;

    public JIPipePersistentHistory(JIPipeProject project) {
        this.project = Objects.requireNonNull(project, "project");
    }

    public JIPipeProject getProject() {
        return project;
    }

    /**
     * The timeline entries, ordered oldest first (defensive copy).
     */
    public List<JIPipePersistentHistoryEntry> getEntries() {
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
    public JIPipePersistentHistoryEntry append(String label, String description, JIPipeSnapshotContent content) {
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
    public JIPipeSnapshotContent getEntryContent(JIPipePersistentHistoryEntry entry) {
        Objects.requireNonNull(entry, "entry");
        return contents.get(entry.getTreeHash());
    }

    /**
     * The current retention cap, read from the journal settings sheet
     * ({@code persistent-history-max-snapshots}): 0 (or a negative value) = unlimited.
     */
    public int getCapacity() {
        return JIPipeHistoryJournalApplicationSettings.getInstance().getPersistentHistoryMaxSnapshots();
    }

    /**
     * Holds the given fully materialized snapshot as the QUEUED PRE-RESTORE
     * snapshot: the next save appends it BEFORE its own snapshot (the ordering
     * contract is pinned in Task 3's writer test). A snapshot whose tree hash equals
     * the newest entry's tree hash is a no-op (the state is already the newest
     * timeline entry); a previously queued snapshot is replaced by this one
     * otherwise. The snapshot's object bytes are kept in the store's bookkeeping
     * (never garbage-collected while queued).
     *
     * @param label       the human-readable label
     * @param description the human-readable description
     * @param content     the fully materialized snapshot
     */
    public void queuePreRestoreSnapshot(String label, String description, JIPipeSnapshotContent content) {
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
    }

    /**
     * Whether a pre-restore snapshot is queued for the next save.
     */
    public boolean hasQueuedPreRestoreSnapshot() {
        return queuedPreRestoreEntry != null;
    }

    /**
     * The queued pre-restore snapshot entry (metadata only), or null when none is queued.
     */
    public JIPipePersistentHistoryEntry peekQueuedPreRestoreSnapshot() {
        return queuedPreRestoreEntry;
    }

    /**
     * Returns the queued pre-restore snapshot entry and clears the queue; null when
     * nothing is queued. The entry's materialized content stays resolvable via
     * {@link #getEntryContent(JIPipePersistentHistoryEntry)}: the caller (the save
     * funnel, Task 3) re-appends it as the first timeline entry of that save. The
     * content is unreferenced between the take and the append, so no garbage
     * collection may run in that gap (the writer's pinned order: take, append the
     * queued entry, append the save's entry, persist).
     */
    public JIPipePersistentHistoryEntry takeQueuedPreRestoreSnapshot() {
        JIPipePersistentHistoryEntry entry = queuedPreRestoreEntry;
        queuedPreRestoreEntry = null;
        queuedPreRestoreContent = null;
        return entry;
    }

    /**
     * The timeline entry with the given id (the queued pre-restore snapshot is not a
     * timeline entry yet and is not searched), or null when the id is unknown.
     */
    public JIPipePersistentHistoryEntry getEntryById(String id) {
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
     * and nothing else). The materialized contents are released as well.
     */
    public void clear() {
        entries.clear();
        queuedPreRestoreEntry = null;
        queuedPreRestoreContent = null;
        contents.clear();
    }

    /**
     * Removes the unreferenced trees and objects from the store's in-memory
     * bookkeeping: a content is kept when its tree hash is still referenced by a
     * surviving timeline entry or by the queued pre-restore snapshot, otherwise it
     * is dropped. This is pure bookkeeping here; the deletion of the corresponding
     * {@code history/objects/} and {@code history/trees/} files is Task 3's IO
     * concern.
     *
     * @return the number of removed object/tree hashes
     */
    public int gcUnreferenced() {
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
    public ObjectNode getManifestDocument() {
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
    public String toString() {
        return "JIPipePersistentHistory{entries=" + entries.size() + ", queued=" + (queuedPreRestoreEntry != null) + "}";
    }
}
