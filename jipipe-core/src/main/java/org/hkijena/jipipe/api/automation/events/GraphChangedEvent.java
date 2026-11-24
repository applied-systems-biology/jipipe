package org.hkijena.jipipe.api.automation.events;

import org.hkijena.jipipe.api.automation.InstrumentationEvent;

/**
 * Announces that the graph of a project changed from any source (an editor
 * edit, an operation write, an undo, an arrange, ...).
 * <p>
 * The event carries only the project id: a graph change is a batch of edits
 * that can span compartments, so the event cannot identify one. Consumers
 * that track per-compartment state must invalidate conservatively, the whole
 * project's state; for example the placement validation ledger stales every
 * tested spot of the project on this event. The commit-time re-validation is
 * the safety net for everything such a coarse invalidation is joined with.
 */
public class GraphChangedEvent extends InstrumentationEvent {

    public GraphChangedEvent(String projectId) {
        super(projectId);
    }
}
