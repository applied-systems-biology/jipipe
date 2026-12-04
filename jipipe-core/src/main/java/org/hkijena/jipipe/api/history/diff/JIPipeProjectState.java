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

import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.project.JIPipeProject;

/**
 * A point-in-time snapshot of a {@link JIPipeProject}: the state of the project
 * graph and the state of the compartment graph paired, because a mutation that
 * changes compartments (adding or removing one, rewiring the compartment graph)
 * changes both at once.
 */
public class JIPipeProjectState {

    private final JIPipeGraphState graph;
    private final JIPipeGraphState compartmentGraph;

    /**
     * Creates a project state from the given graph states. Package-private:
     * states are created by {@link #capture(JIPipeProject)} and by the fold of the
     * differ, and never by callers outside the package.
     *
     * @param graph            the state of the project's node graph
     * @param compartmentGraph the state of the project's compartment graph
     */
    JIPipeProjectState(JIPipeGraphState graph, JIPipeGraphState compartmentGraph) {
        this.graph = graph;
        this.compartmentGraph = compartmentGraph;
    }

    /**
     * Captures the current state of both graphs of a project.
     *
     * @param project the project to capture
     * @return the snapshot of the project
     */
    public static JIPipeProjectState capture(JIPipeProject project) {
        return new JIPipeProjectState(
                JIPipeGraphState.capture(project.getGraph()),
                JIPipeGraphState.capture(project.getCompartmentGraph()));
    }

    /**
     * Builds a project state from pre-existing graph states: the reconstruction seam
     * for states that were not captured from a live project, the project-level
     * mirror of {@link JIPipeGraphState#assemble}. The primary consumer is the
     * persistent document history (wave D): a snapshot's per-element objects
     * assemble into per-graph states ({@link JIPipeGraphState#assemble}) that pair
     * into a project state which diffs against captures like any captured state.
     *
     * @param graph            the state of the project graph
     * @param compartmentGraph the state of the compartment graph
     * @return the project state over the given graph states
     */
    public static JIPipeProjectState assemble(JIPipeGraphState graph, JIPipeGraphState compartmentGraph) {
        return new JIPipeProjectState(graph, compartmentGraph);
    }

    /**
     * @return the state of the project's node graph
     */
    public JIPipeGraphState getGraph() {
        return graph;
    }

    /**
     * @return the state of the project's compartment graph
     */
    public JIPipeGraphState getCompartmentGraph() {
        return compartmentGraph;
    }
}
