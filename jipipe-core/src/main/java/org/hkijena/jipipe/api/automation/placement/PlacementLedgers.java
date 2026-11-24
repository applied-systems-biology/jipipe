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

import org.hkijena.jipipe.api.automation.InstrumentationEvent;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.events.GraphChangedEvent;
import org.hkijena.jipipe.api.automation.events.ParameterChangedEvent;
import org.hkijena.jipipe.utils.StringUtils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The placement validation ledger of the agent placement protocol: it
 * enforces the test-then-commit discipline. An agent must test a spot (a
 * placement operation without commit) before it may commit a placement
 * there; {@link PlacementValidationLedger#isFresh} answers whether the spot
 * has a matching, non-stale tested entry, and the commit paths refuse
 * otherwise ("validate the position first"). The
 * (compartment, target, x, y) tuple is the implicit token: no opaque tokens
 * that agent round-trips could lose.
 * <p>
 * Ledgers live per project id in the static {@link #forProject} registry,
 * following the {@link org.hkijena.jipipe.api.automation.AutomationProgressHandles}
 * conventions: the map is LRU-bounded, access is synchronized, and an evicted
 * ledger keeps working for whoever still holds it. A later forProject call
 * for an evicted id gets a fresh, empty ledger, which fails safe: nothing is
 * fresh, so commits are refused until spots are tested again. The event bus
 * is honored when the ledger is created (the first forProject call for the
 * id); later calls return the existing ledger unchanged.
 * <p>
 * Staleness hooks, subscribed on the passed bus at creation (the bus is
 * synchronous: listeners run on the emitting thread):
 * <ul>
 * <li>A {@link GraphChangedEvent} (any source) invalidates. The event
 * identifies no compartment (a graph change is a batch of edits that can span
 * compartments), so the invalidation is conservative: every entry of the
 * project goes stale.</li>
 * <li>A {@link ParameterChangedEvent} whose key affects a footprint (the node
 * name {@code jipipe:node:name} changes the rendered label, a text-box note's
 * {@code grid-width}/{@code grid-height} change the declared footprint)
 * invalidates likewise. The event carries a node id, not a compartment, so
 * the invalidation is conservative the same way. Any other parameter moves
 * nothing and keeps entries fresh.</li>
 * <li>{@link PlacementValidationLedger#invalidateCompartment} is the direct
 * entry point for sources with no event-bus presence: the canvas-drag wiring
 * (the desktop integration) calls it on every canvas update, because a drag
 * emits no GraphChangedEvent.</li>
 * </ul>
 * The commit-time re-validation (the commit paths re-run the
 * {@link PlacementValidator} immediately before writing) is the safety net
 * for everything these hooks miss.
 * <p>
 * A compartment key is the same string key the placement operations use:
 * the compartment UUID string, or the empty string for no compartment
 * (the {@link StringUtils#nullToEmpty} derivation of
 * {@code JIPipeGraphNode.setNodeUILocationWithin}); a null key is normalized
 * the same way. The ledger is thread-safe: events can fire from any thread,
 * so all state is guarded by one monitor (the invalidation listeners run
 * inside the emitting thread's publish call and never call out while holding
 * it, so no lock cycle exists).
 */
public class PlacementLedgers {

    /**
     * Maximum number of tracked project ids. Open projects are few; the bound
     * exists so a long-lived session cannot accumulate unbounded entries
     * (the same convention AutomationProgressHandles applies).
     */
    private static final int MAX_TRACKED_PROJECTS = 32;

    private static final Map<String, PlacementValidationLedger> ledgers = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, PlacementValidationLedger> eldest) {
            return size() > MAX_TRACKED_PROJECTS;
        }
    };

    private PlacementLedgers() {
    }

    /**
     * Returns the ledger of a project, creating and subscribing it on the
     * first call for the id. Two calls with the same id return the same
     * ledger instance, so the test-then-commit discipline holds across
     * operations.
     *
     * @param projectId the project id (must not be null)
     * @param eventBus  the event bus the ledger subscribes its staleness
     *                  hooks to (must not be null; honored on creation only)
     * @return the per-project ledger
     */
    public static PlacementValidationLedger forProject(String projectId, InstrumentationEventBus eventBus) {
        Objects.requireNonNull(projectId, "Project id must not be null");
        Objects.requireNonNull(eventBus, "Event bus must not be null");
        synchronized (PlacementLedgers.class) {
            return ledgers.computeIfAbsent(projectId, key -> new PlacementValidationLedger(key, eventBus));
        }
    }

    /**
     * The per-project validation ledger. See the {@link PlacementLedgers}
     * class documentation for the protocol role and the staleness hooks.
     */
    public static final class PlacementValidationLedger {

        private final String projectId;
        private final Object lock = new Object();
        private final Map<String, Set<Entry>> entriesByCompartment = new HashMap<>();

        private PlacementValidationLedger(String projectId, InstrumentationEventBus eventBus) {
            this.projectId = projectId;
            eventBus.subscribe(GraphChangedEvent.class, this::onGraphChanged);
            eventBus.subscribe(ParameterChangedEvent.class, this::onParameterChanged);
        }

        /**
         * Records that a spot was tested (a placement operation without
         * commit ran for this tuple).
         *
         * @param compartmentKey the compartment UUID string, or null/empty
         *                       for no compartment
         * @param target         the placement target (the node type id for an
         *                       add, the node id for a move)
         * @param x              the tested grid x
         * @param y              the tested grid y
         */
        public void markTested(String compartmentKey, String target, int x, int y) {
            synchronized (lock) {
                entriesByCompartment.computeIfAbsent(StringUtils.nullToEmpty(compartmentKey),
                        key -> new HashSet<>()).add(new Entry(target, x, y));
            }
        }

        /**
         * Returns if the spot has a matching, non-stale tested entry: the
         * commit precondition.
         *
         * @param compartmentKey the compartment UUID string, or null/empty
         *                       for no compartment
         * @param target         the placement target
         * @param x              the tested grid x
         * @param y              the tested grid y
         * @return if an entry for exactly this tuple is fresh
         */
        public boolean isFresh(String compartmentKey, String target, int x, int y) {
            synchronized (lock) {
                Set<Entry> entries = entriesByCompartment.get(StringUtils.nullToEmpty(compartmentKey));
                return entries != null && entries.contains(new Entry(target, x, y));
            }
        }

        /**
         * Removes the entry after the write completed (the commit paths call
         * this once the placement is written, so a second commit at the same
         * spot is refused until it is tested again). Absent entries are
         * ignored.
         *
         * @param compartmentKey the compartment UUID string, or null/empty
         *                       for no compartment
         * @param target         the placement target
         * @param x              the tested grid x
         * @param y              the tested grid y
         */
        public void consume(String compartmentKey, String target, int x, int y) {
            synchronized (lock) {
                String key = StringUtils.nullToEmpty(compartmentKey);
                Set<Entry> entries = entriesByCompartment.get(key);
                if (entries == null) {
                    return;
                }
                entries.remove(new Entry(target, x, y));
                if (entries.isEmpty()) {
                    entriesByCompartment.remove(key);
                }
            }
        }

        /**
         * Stales every entry of a compartment. The direct entry point for
         * invalidation sources with no event-bus presence: the canvas-drag
         * wiring calls this on every canvas update (a drag emits no
         * GraphChangedEvent).
         *
         * @param compartmentKey the compartment UUID string, or null/empty
         *                       for no compartment
         */
        public void invalidateCompartment(String compartmentKey) {
            synchronized (lock) {
                entriesByCompartment.remove(StringUtils.nullToEmpty(compartmentKey));
            }
        }

        /**
         * A graph change invalidates the whole project's entries: the event
         * carries no compartment identity, so the ledger cannot route
         * tighter (documented conservatism).
         */
        private void onGraphChanged(GraphChangedEvent event) {
            if (!projectId.equals(event.getProjectId())) {
                return;
            }
            synchronized (lock) {
                entriesByCompartment.clear();
            }
        }

        /**
         * A footprint-affecting parameter change invalidates the whole
         * project's entries: the event carries a node id, not a compartment,
         * so the ledger cannot route tighter (documented conservatism).
         */
        private void onParameterChanged(ParameterChangedEvent event) {
            if (!projectId.equals(event.getProjectId())) {
                return;
            }
            if (!affectsFootprint(event.getKey())) {
                return;
            }
            synchronized (lock) {
                entriesByCompartment.clear();
            }
        }

        /**
         * Returns if a parameter key changes a footprint: the node name
         * (changes the rendered label) and the text-box note size (changes
         * the declared footprint).
         */
        private static boolean affectsFootprint(String key) {
            return "jipipe:node:name".equals(key) || "grid-width".equals(key) || "grid-height".equals(key);
        }

        /**
         * One tested spot: the placement target and the grid position. The
         * record's value equality makes the tuple the implicit token.
         */
        private record Entry(String target, int x, int y) {
        }
    }
}
