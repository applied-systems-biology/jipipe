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

package org.hkijena.jipipe.api.nodes;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Declares that saved projects referencing the node type {@code fromId} must
 * load the node type the migration resolves to instead. Migrations are
 * registered by plugins on {@link org.hkijena.jipipe.api.service.components.JIPipeNodesServiceComponent}
 * (usually via {@link org.hkijena.jipipe.JIPipeDefaultJavaPlugin#registerNodeMigration(String, String, JIPipeNodeMigration)})
 * and are applied by {@link JIPipeGraph} when a graph is loaded from JSON.
 * <p>
 * A migration only fires when {@code fromId} itself is not registered: an
 * installation that still provides the real node keeps loading it. The
 * resolution is additionally fail-safe: if the resolved replacement is not
 * registered, the original id is kept.
 * <p>
 * The target id is either fixed ({@link #of(String, String)}) or chosen per
 * node by a {@link TargetIdResolver} ({@link #resolving(String, TargetIdResolver)}).
 * The resolver form exists for replacements where the saved node JSON decides
 * which native node is correct: the {@code toId} of a registry entry cannot
 * depend on the loaded node, so a resolver receives the serialized node JSON
 * and returns the target id. The (optional) {@link JIPipeNodeMigration} hook
 * is different: it runs after the replacement node was instantiated and its
 * parameters were deserialized, and can adjust the loaded node.
 * <p>
 * Both the resolver and the hook must not throw: an exception propagates and
 * aborts the graph load. This fail-fast behavior is deliberate; the load path
 * does not catch and degrade.
 */
public final class JIPipeNodeIdMigration {

    /**
     * Chooses the target node id for a migration, based on the serialized node JSON.
     */
    @FunctionalInterface
    public interface TargetIdResolver {

        /**
         * Resolves the target node id for the given node JSON. Must not
         * throw: an exception propagates and aborts the graph load.
         *
         * @param serializedNodeJson the serialized node JSON. Can be null if the caller has no node JSON available.
         * @return the target node id, or null to keep the original id
         */
        String resolveTargetId(JsonNode serializedNodeJson);
    }

    /**
     * Hook that adjusts a node after it was loaded as the target of a migration.
     */
    @FunctionalInterface
    public interface JIPipeNodeMigration {

        /**
         * Adjusts the loaded node. Runs after the node was instantiated and
         * {@link JIPipeGraphNode#fromJson(com.fasterxml.jackson.databind.JsonNode,
         * org.hkijena.jipipe.api.validation.JIPipeValidationReportContext,
         * org.hkijena.jipipe.api.validation.JIPipeValidationReport,
         * org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox)} completed,
         * so the hook reads and overrides the deserialized parameter values.
         * Must not throw: an exception propagates and aborts the graph load.
         *
         * @param node               the loaded node (an instance of the resolved target node type)
         * @param serializedNodeJson the serialized node JSON the node was loaded from
         */
        void migrate(JIPipeGraphNode node, JsonNode serializedNodeJson);
    }

    private final String fromId;
    private final TargetIdResolver targetIdResolver;
    private final JIPipeNodeMigration migrator;

    private JIPipeNodeIdMigration(String fromId, TargetIdResolver targetIdResolver, JIPipeNodeMigration migrator) {
        this.fromId = fromId;
        this.targetIdResolver = targetIdResolver;
        this.migrator = migrator;
    }

    /**
     * Creates a migration that always resolves to the fixed target id.
     *
     * @param fromId the legacy node id as it is saved in projects
     * @param toId   the replacement node id
     * @return the migration
     */
    public static JIPipeNodeIdMigration of(String fromId, String toId) {
        return new JIPipeNodeIdMigration(fromId, serializedNodeJson -> toId, null);
    }

    /**
     * Creates a migration whose target id is chosen per node from the saved
     * node JSON. Use this when the correct replacement depends on the saved
     * parameters of the node.
     *
     * @param fromId           the legacy node id as it is saved in projects
     * @param targetIdResolver resolves the target id from the node JSON. Returning null keeps the original id.
     * @return the migration
     */
    public static JIPipeNodeIdMigration resolving(String fromId, TargetIdResolver targetIdResolver) {
        return new JIPipeNodeIdMigration(fromId, targetIdResolver, null);
    }

    /**
     * Returns a copy of this migration that runs the given hook after the
     * replacement node was loaded.
     *
     * @param migrator the hook. Can be null for no hook.
     * @return the migration
     */
    public JIPipeNodeIdMigration withHook(JIPipeNodeMigration migrator) {
        return new JIPipeNodeIdMigration(fromId, targetIdResolver, migrator);
    }

    /**
     * @return the legacy node id as it is saved in projects
     */
    public String getFromId() {
        return fromId;
    }

    /**
     * @return the hook that runs after the replacement node was loaded. Can be null.
     */
    public JIPipeNodeMigration getMigrator() {
        return migrator;
    }

    /**
     * Resolves the target node id for the given node JSON.
     *
     * @param serializedNodeJson the serialized node JSON. Can be null if the caller has no node JSON available.
     * @return the target node id, or null if the resolver returned null
     */
    public String resolveTargetId(JsonNode serializedNodeJson) {
        return targetIdResolver.resolveTargetId(serializedNodeJson);
    }
}
