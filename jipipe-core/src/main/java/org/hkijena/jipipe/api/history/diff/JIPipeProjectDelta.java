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

/**
 * The delta of one project between two {@link JIPipeProjectState} snapshots:
 * the delta of the project graph paired with the delta of the compartment
 * graph, because a mutation that changes compartments (adding or removing one,
 * rewiring the compartment graph) changes both at once.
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
}
