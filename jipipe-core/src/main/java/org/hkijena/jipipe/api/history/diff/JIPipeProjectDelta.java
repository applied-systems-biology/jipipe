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
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.utils.json.JsonUtils;

/**
 * The delta of one project between two {@link JIPipeProjectState} snapshots:
 * the delta of the project graph paired with the delta of the compartment
 * graph, because a mutation that changes compartments (adding or removing one,
 * rewiring the compartment graph) changes both at once.
 * <p>
 * <b>JSON envelope.</b> This is the unit that carries the pinned envelope:
 * {@link #toJson()} serializes the project delta as
 * <pre>{@code
 * {
 *   "format": "jipipe-graph-delta",
 *   "version": 1,
 *   "graph": { "nodes": [...], "edges": [...] },
 *   "compartment-graph": { "nodes": [...], "edges": [...] }
 * }
 * }</pre>
 * where each section is the per-graph part of its {@link JIPipeGraphDelta#toJson()}
 * (node entries identified by their {@code "uuid"}, edge entries by their
 * {@code "key"}). {@link #fromJson(JsonNode)} reads the same shape and refuses
 * an unknown {@code format} identifier or {@code version} with an
 * {@link IllegalArgumentException} naming the offending value.
 *
 * @see JIPipeGraphDelta
 */
public class JIPipeProjectDelta {

    private final JIPipeGraphDelta graph;
    private final JIPipeGraphDelta compartmentGraph;

    /**
     * Creates a project delta.
     *
     * @param graph            the delta of the project graph
     * @param compartmentGraph the delta of the compartment graph
     */
    public JIPipeProjectDelta(JIPipeGraphDelta graph, JIPipeGraphDelta compartmentGraph) {
        this.graph = graph;
        this.compartmentGraph = compartmentGraph;
    }

    /**
     * @return the delta of the project's node graph
     */
    public JIPipeGraphDelta getGraph() {
        return graph;
    }

    /**
     * @return the delta of the project's compartment graph
     */
    public JIPipeGraphDelta getCompartmentGraph() {
        return compartmentGraph;
    }

    /**
     * @return true if neither the project graph nor the compartment graph
     * changed
     */
    public boolean isEmpty() {
        return graph.isEmpty() && compartmentGraph.isEmpty();
    }

    /**
     * Serializes the project delta to the pinned JSON envelope (see the class
     * Javadoc), with the {@code format} and {@code version} header and the
     * paired {@code "graph"} and {@code "compartment-graph"} sections.
     *
     * @return the envelope, an object node
     */
    public JsonNode toJson() {
        ObjectNode root = JsonUtils.getObjectMapper().createObjectNode();
        root.put("format", JIPipeGraphDelta.FORMAT_ID);
        root.put("version", JIPipeGraphDelta.FORMAT_VERSION);
        root.set("graph", graph.toJson());
        root.set("compartment-graph", compartmentGraph.toJson());
        return root;
    }

    /**
     * Restores a project delta from the pinned JSON envelope (see the class
     * Javadoc). An unknown {@code format} identifier or {@code version}
     * refuses with an {@link IllegalArgumentException} naming the offending
     * value, and a missing {@code graph} or {@code compartment-graph}
     * section refuses with an {@link IllegalArgumentException} naming the
     * missing section.
     *
     * @param json the envelope
     * @return the restored project delta
     * @throws IllegalArgumentException if the {@code format} or {@code version}
     * field does not match {@link JIPipeGraphDelta#FORMAT_ID} /
     * {@link JIPipeGraphDelta#FORMAT_VERSION}, or if the {@code graph} or
     * {@code compartment-graph} section is missing
     */
    public static JIPipeProjectDelta fromJson(JsonNode json) {
        String format = json.get("format").asText();
        if (!JIPipeGraphDelta.FORMAT_ID.equals(format)) {
            throw new IllegalArgumentException("Unknown delta envelope format '" + format + "' (expected '" + JIPipeGraphDelta.FORMAT_ID + "')");
        }
        int version = json.get("version").asInt();
        if (version != JIPipeGraphDelta.FORMAT_VERSION) {
            throw new IllegalArgumentException("Unknown delta envelope version " + version + " (expected " + JIPipeGraphDelta.FORMAT_VERSION + ")");
        }
        JsonNode graph = json.get("graph");
        if (graph == null || graph.isMissingNode()) {
            throw new IllegalArgumentException("The delta envelope is missing the 'graph' section");
        }
        JsonNode compartmentGraph = json.get("compartment-graph");
        if (compartmentGraph == null || compartmentGraph.isMissingNode()) {
            throw new IllegalArgumentException("The delta envelope is missing the 'compartment-graph' section");
        }
        return new JIPipeProjectDelta(
                JIPipeGraphDelta.fromJson(graph),
                JIPipeGraphDelta.fromJson(compartmentGraph));
    }
}
