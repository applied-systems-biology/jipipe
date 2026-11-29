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

package org.hkijena.jipipe.desktop.app.chat.api;

import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntryType;
import org.hkijena.jipipe.desktop.app.chat.events.JIPipeDesktopAcpChatLogEntriesAddedEvent;
import org.hkijena.jipipe.desktop.app.chat.events.JIPipeDesktopAcpChatLogEntriesAddedEventEmitter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * The ACP chat's log model: an ordered list of display entries plus a single
 * "entries added or updated" event so the log UI stays in sync without
 * polling.
 * <p>
 * <b>Streaming merge.</b> {@link #appendStreaming(AcpTranscriptEntry)}
 * implements the token-streaming behavior: when an incoming engine entry's
 * message id equals the <em>last</em> entry's message id and the display type
 * is mergeable ({@link JIPipeDesktopAcpEntryType#isMergeable()}, i.e. the
 * streamed {@code AGENT_MESSAGE}/{@code USER_MESSAGE} cases), its text is
 * appended to that last entry instead of adding a new row. Any other entry
 * (different message id, non-mergeable type, or an empty log) adds a row.
 * This is what makes consecutive agent chunks share a message id read as one
 * growing message.
 * <p>
 * <b>Threading.</b> The model is not EDT-specific: its mutating methods may
 * be called from any thread (in practice the SDK update-delivery thread via
 * {@code AcpSessionManager.onUpdate}). They emit the entries event
 * <em>synchronously on the calling thread</em>; the log UI is responsible
 * for hopping to the EDT before rendering, so callers may stay off-EDT.
 */
public class JIPipeDesktopAcpChatLog {

    private final List<JIPipeDesktopAcpChatLogEntry> entries = new ArrayList<>();
    private final JIPipeDesktopAcpChatLogEntriesAddedEventEmitter entriesAddedEventEmitter =
            new JIPipeDesktopAcpChatLogEntriesAddedEventEmitter();

    /**
     * @return the display entries in order (a live view; do not mutate
     *         directly)
     */
    public List<JIPipeDesktopAcpChatLogEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }

    /**
     * @return the number of entries
     */
    public int size() {
        return entries.size();
    }

    /**
     * @return the last entry, or null when the log is empty
     */
    public JIPipeDesktopAcpChatLogEntry getLastEntry() {
        return entries.isEmpty() ? null : entries.get(entries.size() - 1);
    }

    /**
     * Replaces the whole log with the given entries (a history load) and
     * emits a cleared event so the UI resets its rows first. May be called
     * off the EDT; the log UI hops to the EDT for rendering.
     *
     * @param newEntries the entries to set, may be null (empties the log)
     */
    public void setEntries(List<JIPipeDesktopAcpChatLogEntry> newEntries) {
        entries.clear();
        List<JIPipeDesktopAcpChatLogEntry> added = newEntries == null ? List.of() : newEntries;
        entries.addAll(added);
        // Cleared=true tells the UI to reset its rows; the entries are the new
        // ones to render (the UI clears, then renders this list).
        entriesAddedEventEmitter.emit(
                new JIPipeDesktopAcpChatLogEntriesAddedEvent(this, Collections.unmodifiableList(added), true));
    }

    /**
     * Appends one engine entry, merging it into the last entry when that
     * entry's message id matches and its type is mergeable; otherwise it
     * adds a new row. Emits the added/updated entry.
     *
     * @param engineEntry the engine transcript entry, may be null (adds an
     *                    empty entry)
     */
    public void appendStreaming(AcpTranscriptEntry engineEntry) {
        // Usage updates feed the toolbar's context indicator (the chat UI's
        // setUsage), not the transcript: they carry no conversational text and
        // would render as empty STATUS rows. They are dropped here, exactly
        // once, before they can reach any log consumer (live and history
        // replay share this path).
        if (engineEntry != null && engineEntry.type() == AcpTranscriptEntryType.USAGE) {
            return;
        }
        JIPipeDesktopAcpChatLogEntry entry = JIPipeDesktopAcpChatLogEntry.from(engineEntry);
        JIPipeDesktopAcpChatLogEntry last = getLastEntry();
        if (last != null
                && last.getType() != null
                && last.getType().isMergeable()
                && entry.getMessageId() != null
                && entry.getMessageId().equals(last.getMessageId())
                && entry.getType() == last.getType()) {
            last.appendContent(engineEntry == null ? null : engineEntry.text());
            entriesAddedEventEmitter.emit(new JIPipeDesktopAcpChatLogEntriesAddedEvent(this,
                    Collections.singletonList(last), false));
            return;
        }
        entries.add(entry);
        entriesAddedEventEmitter.emit(new JIPipeDesktopAcpChatLogEntriesAddedEvent(this,
                Collections.singletonList(entry), false));
    }

    /**
     * Adds a UI-only entry (a state the engine does not produce) as a new row.
     *
     * @param entry the entry to add
     */
    public void add(JIPipeDesktopAcpChatLogEntry entry) {
        entries.add(entry);
        entriesAddedEventEmitter.emit(new JIPipeDesktopAcpChatLogEntriesAddedEvent(this,
                Collections.singletonList(entry), false));
    }

    /**
     * @return the emitter for the entries-added/updated events
     */
    public JIPipeDesktopAcpChatLogEntriesAddedEventEmitter getEntriesAddedEventEmitter() {
        return entriesAddedEventEmitter;
    }

    /**
     * @return an iterator over the entries (kept for API symmetry with the
     *         donated log, which was a {@code Collection})
     */
    public Iterator<JIPipeDesktopAcpChatLogEntry> iterator() {
        return entries.iterator();
    }
}
