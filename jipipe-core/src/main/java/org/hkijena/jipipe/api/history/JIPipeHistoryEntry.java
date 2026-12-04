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

package org.hkijena.jipipe.api.history;

import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;

import javax.swing.*;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One entry of the state-diff history journals (shared by the project journal and the
 * dedicated graph journal): the identity of the action that opened it (id, creation time,
 * name, description, icon, primary editing context), the delta between the state captured at
 * open and the state captured when the entry closed, and the lifecycle flags. The entry is
 * created when a journal's {@code snapshot} is called ({@link
 * JIPipeProjectHistoryJournal#snapshot} for the project journal), is visible in that journal's
 * {@code getSnapshots()} from that moment on ({@link #isPending()} until the next journal
 * interaction closes it), and then holds the delta. A delta that is empty at close discards
 * the entry entirely: no-op mutations write nothing.
 * <p>
 * An entry belongs to the undo stacks of all of its member contexts (the primary context plus,
 * for attributed entries, every compartment the delta touches): one entry object, several
 * lists. A shared {@code undone} flag decides which side of a member stack it sits on, so a
 * cross-listed entry is consistent in every context at once. The id is a session-stable UUID
 * string assigned at open (wave D persists it).
 */
public class JIPipeHistoryEntry implements JIPipeHistoryJournalSnapshot {

    /**
     * The journal an entry is created for: both history journals (the project journal and the
     * dedicated graph journal) create entries, so the field type is the shared
     * {@link JIPipeHistoryJournal} interface. The target of {@link #restore()} is resolved
     * through it. Package-private: entries are created by the journals.
     */
    final JIPipeHistoryJournal journal;

    private final String id;
    private final LocalDateTime creationTime;
    private final String name;
    private final String description;
    private final Icon icon;
    private final UUID primaryContext;
    /**
     * The member contexts (the undo/redo stacks the entry belongs to). The set DELIBERATELY
     * tolerates a null element: unattributed entries (for example agent mutations) act as their
     * own context, the null pseudo-context, and their member set is {null}. Do NOT replace this
     * set with a null-hostile set type (or wrap it in one that rejects nulls): the journal's
     * stack maps key the unattributed stacks under null.
     */
    private final Set<UUID> memberContexts = new HashSet<>();
    private boolean pending = true;
    private boolean undone = false;
    private JIPipeProjectDelta delta;

    /**
     * Creates an entry in the open (pending) state: no delta, no member contexts.
     *
     * @param journal        the owning journal
     * @param creationTime   the time the entry was opened
     * @param name           the display name of the action
     * @param description    the description of the action
     * @param icon           the icon of the action. can be null.
     * @param primaryContext the editing context the entry was opened in. can be null for
     *                       unattributed entries (for example agent mutations).
     */
    JIPipeHistoryEntry(JIPipeHistoryJournal journal, LocalDateTime creationTime, String name,
                       String description, Icon icon, UUID primaryContext) {
        this.journal = journal;
        this.id = UUID.randomUUID().toString();
        this.creationTime = creationTime;
        this.name = name;
        this.description = description;
        this.icon = icon;
        this.primaryContext = primaryContext;
    }

    /**
     * Gets the session-stable id of the entry: a random UUID string assigned at open.
     *
     * @return the id
     */
    public String getId() {
        return id;
    }

    @Override
    public LocalDateTime getCreationTime() {
        return creationTime;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getDescription() {
        return description;
    }

    @Override
    public Icon getIcon() {
        return icon;
    }

    /**
     * Gets the primary editing context the entry was opened in, or null for unattributed
     * entries.
     *
     * @return the primary context
     */
    @Override
    public UUID getCompartment() {
        return primaryContext;
    }

    /**
     * Gets the delta of the entry, or null while the entry is pending (the after-state has
     * not been captured yet).
     *
     * @return the delta, or null while pending
     */
    public JIPipeProjectDelta getDelta() {
        return delta;
    }

    /**
     * Gets the member contexts of the entry: the undo stacks the entry belongs to. The primary
     * context plus, for attributed entries, every compartment the delta touches (the
     * compartments of the changed nodes and edges, and the compartments context with the
     * compartment-graph changes). Unattributed entries act as their own context and are
     * never cross-listed, so their member set is {null}.
     *
     * @return the member contexts, an unmodifiable set
     */
    public Set<UUID> getMemberContexts() {
        return Collections.unmodifiableSet(memberContexts);
    }

    /**
     * True while the entry has not been closed by the next journal interaction.
     *
     * @return if the entry is still pending
     */
    public boolean isPending() {
        return pending;
    }

    /**
     * True if the entry is currently undone, i.e. its inverse has been applied and its forward
     * delta is what a redo re-applies. Shared across every member stack.
     *
     * @return if the entry is undone
     */
    public boolean isUndone() {
        return undone;
    }

    /**
     * Sets the delta, the member contexts, and the retained instances of the removed node
     * changes, and closes the entry. Called by the owning journal at close.
     *
     * @param delta         the computed delta
     * @param members       the member contexts
     * @param retainedNodes the live node instances retained by the removals of the project
     *                      graph between the captures (memory-only; attached to the
     *                      corresponding Removed node changes so a later inverse apply can
     *                      re-register the same instances)
     */
    void close(JIPipeProjectDelta delta, Set<UUID> members, Map<UUID, JIPipeGraphNode> retainedNodes) {
        this.delta = delta;
        this.pending = false;
        members.forEach(memberContexts::add);
        if (retainedNodes != null) {
            for (JIPipeGraphElementChange change : delta.getGraph().getNodeChanges()) {
                if (change.getType() == JIPipeGraphElementChange.Type.Removed
                        && change.getElementKind() == JIPipeGraphElementChange.ElementKind.Node) {
                    JIPipeGraphNode retained = retainedNodes.get(UUID.fromString(change.getKey()));
                    if (retained != null) {
                        change.setRetainedInstance(retained);
                    }
                }
            }
        }
    }

    /**
     * Sets the undone flag. Called by the owning journal when the entry moves between the
     * undo and redo sides of its member stacks.
     *
     * @param undone the new state
     */
    void setUndone(boolean undone) {
        this.undone = undone;
    }

    /**
     * Removes the given context from the member contexts. Called by the owning journal when a
     * restore discards the entry for the acting context: the entry must not be re-added to the
     * acting context's stacks by a later move of another member context (the membership and the
     * stack presence must stay consistent). An entry whose member set becomes empty no longer
     * belongs to any stack and leaves the journal (the Task-6 rule).
     *
     * @param context the context to remove
     */
    void removeMember(UUID context) {
        memberContexts.remove(context);
    }

    /**
     * Restores this entry by asking the owning journal to go to it with the entry's own
     * attribution.
     *
     * @return if the entry was restored
     */
    @Override
    public boolean restore() {
        return journal.goToSnapshot(this, primaryContext);
    }
}
