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

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the headless persistent document history store: the ordered append with
 * fresh UUID ids, the retention cap read from the journal settings sheet at append
 * time, the unreferenced-object garbage collection (a shared object of a surviving
 * entry is never counted as garbage), and the queued pre-restore snapshot (held for
 * the next save, skipped when its tree hash equals the newest timeline entry).
 * <p>
 * The tests use the public API only (no reflection) and build stub
 * {@link JIPipeSnapshotContent}s by hand: a deterministic single-object tree per
 * name, so equal names produce equal tree hashes and different names do not.
 */
public class JIPipePersistentHistoryTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * A stub snapshot: one own object ("<name>-object") plus any shared objects,
     * referenced by the tree. Deterministic: equal names produce equal tree
     * documents and tree hashes; different names do not.
     */
    private static JIPipeSnapshotContent content(String name) {
        return content(name, null);
    }

    private static JIPipeSnapshotContent content(String name, Map<String, byte[]> sharedObjects) {
        String ownHash = sha256Hex(name + "-object");
        Map<String, byte[]> objects = new LinkedHashMap<>();
        objects.put(ownHash, ("{" + name + "-object}").getBytes(StandardCharsets.UTF_8));
        if (sharedObjects != null) {
            objects.putAll(sharedObjects);
        }
        Map<String, String> tree = new LinkedHashMap<>();
        tree.put(name + "/document", ownHash);
        if (sharedObjects != null) {
            for (String sharedHash : sharedObjects.keySet()) {
                tree.put("shared/" + sharedHash, sharedHash);
            }
        }
        return new JIPipeSnapshotContent(tree, objects);
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * The total object count across the entries that are still present in memory.
     * The store keeps one object map per distinct object hash (dedup), so this is
     * the live size of the store's object bookkeeping over the given entries.
     */
    private static int totalStoredObjects(JIPipePersistentHistory store) {
        int total = 0;
        for (JIPipePersistentHistoryEntry entry : store.getEntries()) {
            JIPipeSnapshotContent content = store.getEntryContent(entry);
            assertNotNull(content, "the entry's content is still in the store: " + entry.getLabel());
            total += content.getObjects().size();
        }
        return total;
    }

    /**
     * Two appends produce oldest-first entries with fresh unique UUID ids, a
     * timestamp, and the carried label/description/tree hash; getEntries returns
     * a defensive copy.
     */
    @Test
    void appendReturnsOrderedEntries() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();

        JIPipeSnapshotContent first = content("first");
        JIPipeSnapshotContent second = content("second");
        JIPipePersistentHistoryEntry firstEntry = store.append("First", "the first snapshot", first);
        JIPipePersistentHistoryEntry secondEntry = store.append("Second", "the second snapshot", second);

        List<JIPipePersistentHistoryEntry> entries = store.getEntries();
        assertEquals(2, entries.size());
        assertEquals(firstEntry, entries.get(0), "oldest first");
        assertEquals(secondEntry, entries.get(1));

        // Fresh unique UUID ids, timestamp set, label/description/tree hash carried
        UUID.fromString(firstEntry.getId());
        UUID.fromString(secondEntry.getId());
        assertNotEquals(firstEntry.getId(), secondEntry.getId(), "ids are unique");
        assertNotNull(firstEntry.getTimestamp());
        assertNotNull(secondEntry.getTimestamp());
        assertEquals("First", firstEntry.getLabel());
        assertEquals("the first snapshot", firstEntry.getDescription());
        assertEquals(first.getTreeHash(), firstEntry.getTreeHash());
        assertEquals("Second", secondEntry.getLabel());
        assertEquals("the second snapshot", secondEntry.getDescription());
        assertEquals(second.getTreeHash(), secondEntry.getTreeHash());
        assertNotEquals(first.getTreeHash(), second.getTreeHash(), "different stub contents have different tree hashes");

        // Defensive copy: mutating the returned list does not touch the store
        entries.clear();
        assertEquals(2, store.getEntries().size());

        // The manifest envelope is pinned: format id and version are stable
        // literals, the entries are oldest first with the documented fields
        com.fasterxml.jackson.databind.node.ObjectNode manifest = store.getManifestDocument();
        assertEquals("jipipe-document-history", manifest.get("format").asText());
        assertEquals(1, manifest.get("version").asInt());
        assertEquals(2, manifest.get("entries").size());
        com.fasterxml.jackson.databind.JsonNode firstNode = manifest.get("entries").get(0);
        assertTrue(firstNode.isObject());
        assertEquals(firstEntry.getId(), firstNode.get("id").asText());
        assertEquals(firstEntry.getTimestamp().toString(), firstNode.get("timestamp").asText());
        assertEquals("First", firstNode.get("label").asText());
        assertEquals("the first snapshot", firstNode.get("description").asText());
        assertEquals(first.getTreeHash(), firstNode.get("tree").asText());
    }

    /**
     * Cap 3 via the settings object: appending 5 distinct contents leaves 3
     * entries (the oldest are dropped), and the retention GC removes the dropped
     * trees and their private objects (all contents differ, so nothing survives
     * by reference).
     */
    @Test
    void capTrimsOldestAndCountsGc() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousCap = settings.getPersistentHistoryMaxSnapshots();
        try {
            settings.setPersistentHistoryMaxSnapshots(3);
            assertEquals(3, store.getCapacity(), "the cap is read from the settings sheet at append time");

            store.append("One", "1", content("one"));
            store.append("Two", "2", content("two"));
            store.append("Three", "3", content("three"));
            JIPipePersistentHistoryEntry firstEntry = store.getEntries().get(0);
            JIPipePersistentHistoryEntry secondEntry = store.getEntries().get(1);
            assertEquals(3, store.getEntries().size());

            store.append("Four", "4", content("four"));
            store.append("Five", "5", content("five"));

            List<JIPipePersistentHistoryEntry> entries = store.getEntries();
            assertEquals(3, entries.size(), "the cap trims the oldest entries");
            assertEquals("Three", entries.get(0).getLabel(), "oldest dropped");
            assertEquals("Four", entries.get(1).getLabel());
            assertEquals("Five", entries.get(2).getLabel());
            assertNull(store.getEntryContent(firstEntry), "the dropped entry's tree document was garbage-collected");
            assertNull(store.getEntryContent(secondEntry));
            assertEquals(3, totalStoredObjects(store), "the dropped entries' objects were garbage-collected; only the survivors' objects remain");
            assertEquals(0, store.gcUnreferenced(), "the append's gc pass left no orphans; an explicit pass removes nothing");
        } finally {
            settings.setPersistentHistoryMaxSnapshots(previousCap);
        }
    }

    /**
     * Two contents share an object hash; trimming the first must NOT count the
     * shared object as garbage: the surviving entry still references it.
     */
    @Test
    void gcKeepsReferencedObjects() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousCap = settings.getPersistentHistoryMaxSnapshots();
        try {
            settings.setPersistentHistoryMaxSnapshots(1);

            String sharedHash = sha256Hex("shared-object");
            Map<String, byte[]> shared = new LinkedHashMap<>();
            shared.put(sharedHash, "{\"shared\":true}".getBytes(StandardCharsets.UTF_8));
            JIPipeSnapshotContent a = content("A", shared);
            JIPipeSnapshotContent b = content("B", shared);
            assertNotEquals(a.getTreeHash(), b.getTreeHash(), "the trees differ in their own objects");

            store.append("A", "a", a);
            JIPipePersistentHistoryEntry entryA = store.getEntries().get(0);
            store.append("B", "b", b);

            // Appending B trimmed A (cap 1)
            assertEquals(1, store.getEntries().size());
            assertEquals("B", store.getEntries().get(0).getLabel());
            assertNull(store.getEntryContent(entryA), "A's tree document was dropped");

            JIPipeSnapshotContent surviving = store.getEntryContent(store.getEntries().get(0));
            assertNotNull(surviving);
            assertTrue(surviving.getObjects().containsKey(sharedHash), "the shared object is NOT counted as garbage: B still references it");
            assertEquals(2, surviving.getObjects().size(), "B's own object plus the shared object");
            assertEquals(0, store.gcUnreferenced(), "nothing orphaned left to remove");

            store.clear();
            assertTrue(store.getEntries().isEmpty());
            assertEquals(0, totalStoredObjects(store), "clear drops all in-memory objects, the shared one included");
        } finally {
            settings.setPersistentHistoryMaxSnapshots(previousCap);
        }
    }

    /**
     * Cap 0 = unlimited: no trimming, all appends kept.
     */
    @Test
    void capZeroKeepsEverything() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousCap = settings.getPersistentHistoryMaxSnapshots();
        try {
            settings.setPersistentHistoryMaxSnapshots(0);
            assertEquals(0, store.getCapacity(), "0 = unlimited");
            for (int i = 0; i < 25; i++) {
                store.append("Snapshot " + i, "i=" + i, content("z" + i));
            }
            assertEquals(25, store.getEntries().size(), "no trimming at cap 0");
        } finally {
            settings.setPersistentHistoryMaxSnapshots(previousCap);
        }
    }

    /**
     * Queue X, append Y: the store's pending queue holds X (a plain append does
     * not consume it; the NEXT save appends it before its own snapshot, and Task
     * 3's writer pins that ordering). The duplicate skip also applies to the
     * queue: a snapshot whose tree hash equals the newest timeline entry's is a
     * no-op.
     */
    @Test
    void queuePreRestoreSnapshotAppendsBeforeTheNextSave() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();
        JIPipeSnapshotContent x = content("x");
        JIPipeSnapshotContent y = content("y");

        assertFalse(store.hasQueuedPreRestoreSnapshot());
        store.queuePreRestoreSnapshot("Pre-restore", "the state before a time-machine jump", x);
        assertTrue(store.hasQueuedPreRestoreSnapshot());

        store.append("Saved", "the next save", y);
        assertEquals(1, store.getEntries().size());
        assertEquals("Saved", store.getEntries().get(0).getLabel());
        assertTrue(store.hasQueuedPreRestoreSnapshot(), "the pending queue survives an append; the next save consumes it");
        JIPipePersistentHistoryEntry queued = store.peekQueuedPreRestoreSnapshot();
        assertNotNull(queued);
        assertEquals(x.getTreeHash(), queued.getTreeHash());
        assertEquals("Pre-restore", queued.getLabel());
        assertEquals("the state before a time-machine jump", queued.getDescription());
        assertNotNull(queued.getTimestamp());
        UUID.fromString(queued.getId());

        // Duplicate skip: the current state is already the newest timeline entry
        store.queuePreRestoreSnapshot("Pre-restore", "duplicate of the newest entry", y);
        assertTrue(store.hasQueuedPreRestoreSnapshot());
        assertEquals(x.getTreeHash(), store.peekQueuedPreRestoreSnapshot().getTreeHash(), "the duplicate was skipped; the queue still holds the first snapshot");

        // The queued snapshot stays fully materialized in the store (not GC'd)
        JIPipeSnapshotContent queuedContent = store.getEntryContent(queued);
        assertNotNull(queuedContent, "the queued snapshot's object bytes are kept in memory");
        assertEquals(x.getTreeHash(), queuedContent.getTreeHash());

        // take clears the queue, resolves the entry by id, and leaves the content
        // resolvable (the save funnel re-appends it as the first entry of that save)
        JIPipePersistentHistoryEntry taken = store.takeQueuedPreRestoreSnapshot();
        assertSame(queued, taken, "take returns the queued entry");
        assertFalse(store.hasQueuedPreRestoreSnapshot(), "the queue is cleared by take");
        assertNull(store.peekQueuedPreRestoreSnapshot());
        assertNull(store.takeQueuedPreRestoreSnapshot(), "a second take is empty");
        assertNull(store.getEntryById(queued.getId()), "the queued id is not a timeline entry yet");
        assertNull(store.getEntryById(UUID.randomUUID().toString()));
        assertNotNull(store.getEntryContent(taken), "the taken snapshot's object bytes are still held (no GC ran in the gap)");
    }

    /**
     * Queuing a snapshot whose tree hash equals the newest entry's tree hash is
     * a no-op (the state is already the newest timeline entry); a different
     * state is accepted.
     */
    @Test
    void queueSkipsWhenTreeHashEqualsNewestEntry() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();
        JIPipeSnapshotContent current = content("current");
        store.append("Saved", "the newest save", current);

        assertFalse(store.hasQueuedPreRestoreSnapshot());
        store.queuePreRestoreSnapshot("Pre-restore", "same state as the newest entry", content("current"));
        assertFalse(store.hasQueuedPreRestoreSnapshot(), "a duplicate of the newest entry is a no-op");
        assertNull(store.peekQueuedPreRestoreSnapshot());

        // A different state is accepted
        JIPipeSnapshotContent other = content("other");
        store.queuePreRestoreSnapshot("Pre-restore", "a different state", other);
        assertTrue(store.hasQueuedPreRestoreSnapshot());
        assertEquals(other.getTreeHash(), store.peekQueuedPreRestoreSnapshot().getTreeHash());
    }

    /**
     * The save funnel's atomic path: a queued pre-restore snapshot is consumed by
     * {@code appendQueuedPreRestoreSnapshot()} (the no-arg production method: the
     * entry carries the label and description the queue call stored) into the
     * timeline in one step; the queue is empty afterwards (a second call returns
     * null), and a call on an empty queue returns null without side effects.
     */
    @Test
    void appendQueuedPreRestoreSnapshotConsumesTheQueueAtomically() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();

        // Empty queue: null, no side effects
        assertNull(store.appendQueuedPreRestoreSnapshot(), "nothing queued: the atomic append is a no-op that returns null");
        assertTrue(store.getEntries().isEmpty());
        assertFalse(store.hasQueuedPreRestoreSnapshot());

        // A pre-existing timeline entry: the queued snapshot lands as the NEWEST
        JIPipeSnapshotContent existing = content("existing");
        JIPipePersistentHistoryEntry existingEntry = store.append("Saved", "an earlier save", existing);
        JIPipeSnapshotContent queued = content("queued-state");
        store.queuePreRestoreSnapshot("Before restore", "the state before a jump", queued);
        assertTrue(store.hasQueuedPreRestoreSnapshot());

        JIPipePersistentHistoryEntry appended = store.appendQueuedPreRestoreSnapshot();
        assertNotNull(appended, "the queued snapshot was appended");
        List<JIPipePersistentHistoryEntry> entries = store.getEntries();
        assertEquals(2, entries.size());
        assertEquals(existingEntry, entries.get(0), "the earlier entry stays oldest");
        assertSame(appended, entries.get(1), "the queued snapshot lands as the newest entry");
        assertEquals(queued.getTreeHash(), appended.getTreeHash());
        assertEquals("Before restore", appended.getLabel(), "the entry carries the queued label");
        assertEquals("the state before a jump", appended.getDescription(), "the entry carries the queued description");
        assertNotNull(store.getEntryContent(appended), "the appended content is resolvable");

        // The queue is empty afterwards: a second call returns null
        assertFalse(store.hasQueuedPreRestoreSnapshot());
        assertNull(store.peekQueuedPreRestoreSnapshot());
        assertNull(store.appendQueuedPreRestoreSnapshot(), "the queue is consumed once");
        assertEquals(2, store.getEntries().size(), "the second call appended nothing");
    }

    /**
     * clear() drops all entries AND the queued snapshot; the project keeps
     * owning the same (now empty, usable) store.
     */
    @Test
    void clearDropsEntriesAndQueue() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();
        store.append("One", "1", content("one"));
        store.append("Two", "2", content("two"));
        store.queuePreRestoreSnapshot("Pre-restore", "queued", content("q"));
        assertEquals(2, store.getEntries().size());
        assertTrue(store.hasQueuedPreRestoreSnapshot());

        store.clear();
        assertTrue(store.getEntries().isEmpty());
        assertFalse(store.hasQueuedPreRestoreSnapshot());
        assertNull(store.peekQueuedPreRestoreSnapshot());
        assertEquals(0, totalStoredObjects(store));
        assertSame(store, project.getPersistentHistory(), "the project still owns the same store");

        // The store is usable after a clear
        JIPipePersistentHistoryEntry entry = store.append("Three", "3", content("three"));
        assertEquals(1, store.getEntries().size());
        assertEquals("Three", entry.getLabel());
    }

    /**
     * The store's change emitter (the session journal's {@code HistoryChangedEvent}
     * precedent): append, an accepted queue, the save funnel's atomic append (which
     * reentrantly enters append), and clear each fire exactly once, synchronously
     * (the event is observable when the call returns); the event carries the store.
     * Nothing else fires: the queue's duplicate skip, the save funnel on an empty
     * queue, and every pure read (entries, manifest, entry lookup, peek, GC pass).
     */
    @Test
    void historyChangedEventFiresOnStateChangesOnly() {
        JIPipeProject project = new JIPipeProject();
        JIPipePersistentHistory store = project.getPersistentHistory();
        List<JIPipePersistentHistory.HistoryChangedEvent> events = new ArrayList<>();
        store.getHistoryChangedEventEmitter().subscribeLambda((emitter, event) -> events.add(event));

        // Pure reads fire nothing
        assertTrue(store.getEntries().isEmpty());
        assertFalse(store.hasQueuedPreRestoreSnapshot());
        assertNull(store.peekQueuedPreRestoreSnapshot());
        assertNull(store.getEntryById(UUID.randomUUID().toString()));
        assertNull(store.appendQueuedPreRestoreSnapshot(), "the save funnel on an empty queue is a no-op");
        store.getManifestDocument();
        assertEquals(0, store.gcUnreferenced(), "an explicit GC pass on an empty store");
        assertTrue(events.isEmpty(), "pure reads fire nothing");

        // append fires exactly once; the event carries the store
        JIPipePersistentHistoryEntry entry = store.append("Saved", "1", content("x"));
        assertEquals(1, events.size(), "append fires exactly once");
        assertSame(store, events.get(0).getHistory(), "the event carries the store");

        // An accepted queue fires exactly once; the duplicate skip fires nothing
        store.queuePreRestoreSnapshot("Pre-restore", "queued", content("q"));
        assertEquals(2, events.size(), "the accepted queue fires exactly once");
        assertTrue(store.hasQueuedPreRestoreSnapshot());
        store.queuePreRestoreSnapshot("Pre-restore", "duplicate of the newest entry", content("x"));
        assertEquals(content("q").getTreeHash(), store.peekQueuedPreRestoreSnapshot().getTreeHash(),
                "the duplicate was skipped; the queue still holds the first snapshot");
        assertEquals(2, events.size(), "the duplicate skip fires nothing");

        // The save funnel's atomic append reentrantly enters append: exactly one fire
        assertNotNull(store.appendQueuedPreRestoreSnapshot());
        assertEquals(3, events.size(), "the atomic funnel fires exactly once");
        assertNull(store.appendQueuedPreRestoreSnapshot(), "the funnel on the consumed queue fires nothing");
        assertEquals(3, events.size());

        // clear fires exactly once (also on an already-empty store: the path notifies)
        store.clear();
        assertEquals(4, events.size(), "clear fires exactly once");
        store.clear();
        assertEquals(5, events.size(), "a clear of an empty store is still the clear path");
    }
}
