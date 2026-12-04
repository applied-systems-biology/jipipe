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

package org.hkijena.jipipe.desktop.app.history;

import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeDeltaSummaries;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;

import java.util.UUID;

/**
 * Display names for the editing contexts and the elements of a recorded delta, shared by the
 * history dock and the cross-context warning dialog. All lookups fail soft: an unknown name
 * resolves to null and the consumer falls back to the UUID string.
 */
public final class JIPipeDesktopHistoryNames {

    private JIPipeDesktopHistoryNames() {
    }

    /**
     * The display name of an editing context: the session-scope sentinels by their editor
     * names, the compartment's name for a compartment context, and a fallback for everything
     * else (an unattributed context, a removed compartment, an unknown id). Never null.
     *
     * @param project the project the contexts belong to (may be null: the sentinels and the
     *                fallback still resolve)
     * @param context the editing context (may be null for an unattributed context)
     * @return the display name
     */
    public static String contextDisplayName(JIPipeProject project, UUID context) {
        if (context == null) {
            return "Unattributed changes";
        }
        if (context.equals(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT)) {
            return "Compartments";
        }
        if (context.equals(JIPipeProjectHistoryJournal.PROJECT_OVERVIEW_CONTEXT)) {
            return "Project overview";
        }
        if (context.equals(JIPipeProjectHistoryJournal.PROJECT_SETTINGS_CONTEXT)) {
            return "Project settings";
        }
        if (project != null) {
            JIPipeProjectCompartment compartment = project.getCompartments().get(context);
            if (compartment != null) {
                return "Compartment '" + compartment.getName() + "'";
            }
        }
        return context.toString();
    }

    /**
     * The name resolver for {@link JIPipeDeltaSummaries}: node names from the project graph
     * (falling back to the compartment graph, whose nodes are the compartments), compartment
     * names from the project's compartment registry. Every lookup returns null when the name
     * is unknown, so the summarizer falls back to the stored JSON and then to the UUID string.
     *
     * @param project the project the names come from (may be null: the resolver resolves nothing
     *                and the summaries render the stored JSON names, else the UUID strings)
     * @return the resolver
     */
    public static JIPipeDeltaSummaries.NameResolver buildNameResolver(JIPipeProject project) {
        return new JIPipeDeltaSummaries.NameResolver() {
            @Override
            public String nodeName(String nodeUuid) {
                if (project == null || nodeUuid == null) {
                    return null;
                }
                UUID uuid;
                try {
                    uuid = UUID.fromString(nodeUuid);
                } catch (IllegalArgumentException e) {
                    return null;
                }
                JIPipeGraphNode node = project.getGraph().getNodeByUUID(uuid);
                if (node == null) {
                    node = project.getCompartmentGraph().getNodeByUUID(uuid);
                }
                return node != null ? node.getName() : null;
            }

            @Override
            public String compartmentName(UUID compartmentUuid) {
                if (project == null || compartmentUuid == null) {
                    return null;
                }
                JIPipeProjectCompartment compartment = project.getCompartments().get(compartmentUuid);
                return compartment != null ? compartment.getName() : null;
            }
        };
    }
}
