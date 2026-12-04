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

package org.hkijena.jipipe.api.history.diff;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;

/**
 * One changed element of a {@link JIPipeGraphDelta}: the kind of the element
 * (node or edge), the kind of the change (added, removed, or changed), the
 * identity key of the element, and the whole serialized element state on each
 * side (null on the absent side).
 * <p>
 * The granularity is whole-element: a changed node holds both complete
 * serialized trees, never an aspect-level list of changed fields. Aspect-level
 * facts are derived from the trees with the tree diff when needed.
 * <p>
 * Node changes of type {@link Type#Removed} may carry the live node instance
 * that was removed, so that a later inverse apply can re-register the same
 * instance instead of deserializing a copy (the node identity contract). The
 * reference is memory-only: it is never part of the JSON envelope, and
 * {@link JIPipeGraphDelta#fromJson(JsonNode)} leaves it null.
 */
public class JIPipeGraphElementChange {

    /**
     * The kind of change of an element.
     */
    public enum Type {
        /**
         * The element is absent in the before state and present in the after state.
         */
        Added,
        /**
         * The element is present in the before state and absent in the after state.
         */
        Removed,
        /**
         * The element is present in both states, but its serialized state differs.
         */
        Changed
    }

    /**
     * The kind of element that is changed.
     */
    public enum ElementKind {
        /**
         * A node of the graph (or of the compartment graph), keyed by its UUID string.
         */
        Node,
        /**
         * An edge of the graph, keyed by its {@link JIPipeGraphState#edgeKey(UUID, String, UUID, String)}.
         */
        Edge
    }

    private final Type type;
    private final ElementKind elementKind;
    private final String key;
    private final JsonNode before;
    private final JsonNode after;
    private JIPipeGraphNode retainedInstance;

    /**
     * Creates a change.
     *
     * @param type        the kind of the change
     * @param elementKind the kind of the element
     * @param key         the identity key of the element (node UUID string or edge key)
     * @param before      the serialized element state in the before state, or null if
     *                    the element was absent there
     * @param after       the serialized element state in the after state, or null if
     *                    the element is absent there
     */
    public JIPipeGraphElementChange(Type type, ElementKind elementKind, String key, JsonNode before, JsonNode after) {
        this.type = type;
        this.elementKind = elementKind;
        this.key = key;
        this.before = before;
        this.after = after;
    }

    /**
     * @return the kind of the change
     */
    public Type getType() {
        return type;
    }

    /**
     * @return the kind of the element
     */
    public ElementKind getElementKind() {
        return elementKind;
    }

    /**
     * @return the identity key of the element: the node UUID string or the
     * {@link JIPipeGraphState#edgeKey(UUID, String, UUID, String)}
     */
    public String getKey() {
        return key;
    }

    /**
     * @return the serialized element state in the before state, or null if the
     * element was absent there
     */
    public JsonNode getBefore() {
        return before;
    }

    /**
     * @return the serialized element state in the after state, or null if the
     * element is absent there
     */
    public JsonNode getAfter() {
        return after;
    }

    /**
     * Returns the live node instance that was removed, for a node change of type
     * {@link Type#Removed}: the inverse apply re-registers this instance (the
     * node identity contract) instead of deserializing a copy. The reference is
     * memory-only and is not part of the JSON envelope.
     *
     * @return the retained instance, or null if none is held
     */
    public JIPipeGraphNode getRetainedInstance() {
        return retainedInstance;
    }

    /**
     * Stores the live node instance that was removed, for a node change of type
     * {@link Type#Removed}.
     *
     * @param retainedInstance the instance, or null to clear the reference
     */
    public void setRetainedInstance(JIPipeGraphNode retainedInstance) {
        this.retainedInstance = retainedInstance;
    }

    @Override
    public String toString() {
        return type + " " + elementKind + " " + key;
    }
}
