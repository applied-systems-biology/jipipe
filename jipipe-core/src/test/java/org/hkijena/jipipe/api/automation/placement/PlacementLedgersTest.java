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

package org.hkijena.jipipe.api.automation.placement;

import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.events.GraphChangedEvent;
import org.hkijena.jipipe.api.automation.events.ParameterChangedEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotSame;

/**
 * Tests the placement validation ledger, the agent placement protocol's
 * discipline enforcer: an agent must test a spot (without commit) before it
 * may commit a placement there. The (compartment, target, x, y) tuple is the
 * implicit token; the ledger refuses a commit whose tuple has no matching,
 * non-stale tested entry.
 * Staleness hooks: a GraphChangedEvent (any source) invalidates, a parameter
 * change that affects a node name or a note size invalidates, and the direct
 * invalidateCompartment call is the entry point the canvas-drag wiring
 * (Task 12) uses, because a drag emits no GraphChangedEvent.
 */
class PlacementLedgersTest {

    /**
     * Freshness requires an exact tuple match: same compartment key, same
     * target, same x and y. Any differing component is a different token.
     * Null and the empty string are the same no-compartment key (the
     * nullToEmpty derivation of the placement operations).
     */
    @Test
    void commitRequiresAMatchingFreshEntry() {
        PlacementLedgers.PlacementValidationLedger ledger = newLedger("ledger-test-freshness-project");
        assertFalse(ledger.isFresh("compartment-a", "node-1", 3, 4));
        ledger.markTested("compartment-a", "node-1", 3, 4);
        assertTrue(ledger.isFresh("compartment-a", "node-1", 3, 4));
        assertFalse(ledger.isFresh("compartment-a", "node-1", 4, 3));
        assertFalse(ledger.isFresh("compartment-a", "node-2", 3, 4));
        assertFalse(ledger.isFresh("compartment-b", "node-1", 3, 4));
        ledger.markTested(null, "node-3", 1, 2);
        assertTrue(ledger.isFresh("", "node-3", 1, 2));
    }

    /**
     * The commit consumes the entry: after the write the spot is no longer
     * fresh, so a second commit at the same spot is refused until it is
     * tested again.
     */
    @Test
    void consumeKillsTheEntry() {
        PlacementLedgers.PlacementValidationLedger ledger = newLedger("ledger-test-consume-project");
        ledger.markTested("compartment-a", "node-1", 3, 4);
        assertTrue(ledger.isFresh("compartment-a", "node-1", 3, 4));
        ledger.consume("compartment-a", "node-1", 3, 4);
        assertFalse(ledger.isFresh("compartment-a", "node-1", 3, 4));
    }

    /**
     * A GraphChangedEvent on the subscribed bus invalidates. The event
     * identifies no compartment (a graph change is a batch of edits that can
     * span compartments), so the ledger invalidates conservatively: every
     * entry of the project goes stale. Events of other projects sharing the
     * bus change nothing.
     */
    @Test
    void graphChangeEventInvalidatesTheCompartment() {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        PlacementLedgers.PlacementValidationLedger ledger = PlacementLedgers.forProject("ledger-test-graph-project", eventBus);
        ledger.markTested("compartment-a", "node-1", 3, 4);
        ledger.markTested("compartment-b", "node-1", 3, 4);
        eventBus.publish(new GraphChangedEvent("some-other-project"));
        assertTrue(ledger.isFresh("compartment-a", "node-1", 3, 4));
        eventBus.publish(new GraphChangedEvent("ledger-test-graph-project"));
        assertFalse(ledger.isFresh("compartment-a", "node-1", 3, 4));
        assertFalse(ledger.isFresh("compartment-b", "node-1", 3, 4));
    }

    /**
     * A parameter change that affects a footprint (the node name, a text-box
     * note's grid-width/grid-height) invalidates. The event carries a node id,
     * not a compartment, so the invalidation is conservative like the graph
     * event's. Any other parameter moves nothing and keeps entries fresh.
     */
    @Test
    void parameterChangeEventInvalidatesTheCompartment() {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        PlacementLedgers.PlacementValidationLedger ledger = PlacementLedgers.forProject("ledger-test-parameter-project", eventBus);
        ledger.markTested("compartment-a", "node-1", 3, 4);
        eventBus.publish(new ParameterChangedEvent("ledger-test-parameter-project", "node-1", "jipipe:node:name", "Renamed"));
        assertFalse(ledger.isFresh("compartment-a", "node-1", 3, 4));
        ledger.markTested("compartment-a", "note-1", 3, 4);
        eventBus.publish(new ParameterChangedEvent("ledger-test-parameter-project", "note-1", "grid-width", "8"));
        assertFalse(ledger.isFresh("compartment-a", "note-1", 3, 4));
        ledger.markTested("compartment-a", "note-1", 5, 6);
        eventBus.publish(new ParameterChangedEvent("ledger-test-parameter-project", "note-1", "grid-height", "4"));
        assertFalse(ledger.isFresh("compartment-a", "note-1", 5, 6));
        ledger.markTested("compartment-a", "node-1", 7, 8);
        eventBus.publish(new ParameterChangedEvent("ledger-test-parameter-project", "node-1", "some-numeric-parameter", "42"));
        assertTrue(ledger.isFresh("compartment-a", "node-1", 7, 8));
    }

    /**
     * The direct invalidation entry point: the canvas-drag wiring (Task 12)
     * calls invalidateCompartment because a drag emits no GraphChangedEvent.
     * Only the dragged compartment's entries go stale.
     */
    @Test
    void canvasMoveInvalidatesTheLedger() {
        PlacementLedgers.PlacementValidationLedger ledger = newLedger("ledger-test-canvas-project");
        ledger.markTested("compartment-a", "node-1", 3, 4);
        ledger.markTested("compartment-b", "node-1", 3, 4);
        ledger.invalidateCompartment("compartment-a");
        assertFalse(ledger.isFresh("compartment-a", "node-1", 3, 4));
        assertTrue(ledger.isFresh("compartment-b", "node-1", 3, 4));
    }

    /**
     * The registry hands out one ledger per project id: operations of the
     * same project share the ledger no matter how often they ask, which is
     * what makes the test-then-commit discipline hold across calls. The event
     * bus is honored when the ledger is created (the first forProject call
     * for the id); later calls return the existing ledger unchanged.
     */
    @Test
    void forProjectReturnsOneLedgerPerProject() {
        PlacementLedgers.PlacementValidationLedger first = PlacementLedgers.forProject("ledger-test-registry-project", new InstrumentationEventBus());
        PlacementLedgers.PlacementValidationLedger second = PlacementLedgers.forProject("ledger-test-registry-project", new InstrumentationEventBus());
        assertSame(first, second);
        PlacementLedgers.PlacementValidationLedger other = PlacementLedgers.forProject("ledger-test-registry-other-project", new InstrumentationEventBus());
        assertNotSame(first, other);
    }

    private static PlacementLedgers.PlacementValidationLedger newLedger(String projectId) {
        return PlacementLedgers.forProject(projectId, new InstrumentationEventBus());
    }
}
