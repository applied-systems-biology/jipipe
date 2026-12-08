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

package org.hkijena.jipipe.api.runs;

import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartmentOutput;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.parameters.JIPipeParameterAccess;
import org.hkijena.jipipe.api.parameters.JIPipeParameterTree;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.run.JIPipeGraphRunConfiguration;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.contexts.UnspecifiedValidationReportContext;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

/**
 * Applies a {@link JIPipeRunRequest} to a loaded project and produces the matching
 * {@link JIPipeGraphRunConfiguration}. This is the single implementation of "what a run
 * request means"; the launcher's headless {@code run} command and the run server both call
 * it, so their semantics cannot drift apart.
 * <p>
 * Failure reporting: a request that cannot be applied throws {@link JIPipeRunRequestException}
 * with a message that names the offending node, parameter, or value (the CLI printed the same
 * texts; they are kept verbatim so existing operator knowledge still applies).
 */
public final class JIPipeRunProjectApplier {

    private JIPipeRunProjectApplier() {
    }

    /**
     * Loads the project and applies overrides.
     *
     * @param projectFile the project file (already validated to exist by the caller)
     * @param request     the run request
     * @param progress    progress sink; pass a headless sink, never a desktop one
     * @return the loaded project plus the run configuration to execute it
     * @throws IOException if the project cannot be read
     * @throws JIPipeRunRequestException if an override cannot be applied
     */
    public static AppliedRun loadAndApply(Path projectFile, JIPipeRunRequest request, JIPipeProgressInfo progress)
            throws IOException {
        JIPipeValidationReport projectIssues = new JIPipeValidationReport();
        JIPipeNotificationInbox notifications = new JIPipeNotificationInbox();
        JIPipeProject project = JIPipeProject.loadProject(projectFile, new UnspecifiedValidationReportContext(),
                projectIssues, notifications, progress);

        applyParameters(project, request.getParameters());
        applyUserPaths(project, request.getUserPaths());

        JIPipeGraphRunConfiguration configuration = new JIPipeGraphRunConfiguration();
        configuration.setNumThreads(request.getNumThreads());
        configuration.setStoreToDisk(request.getStoreToDisk() != JIPipeRunStoreToDisk.NONE);
        configuration.setStoreToCache(false);
        if (request.getStoreToDisk() == JIPipeRunStoreToDisk.ONLY_COMPARTMENT_OUTPUTS) {
            for (JIPipeGraphNode graphNode : project.getGraph().getGraphNodes()) {
                if (!(graphNode instanceof JIPipeProjectCompartmentOutput)) {
                    configuration.getDisableStoreToDiskNodes().add(graphNode.getUUIDInParentGraph());
                }
            }
        }
        return new AppliedRun(project, configuration);
    }

    /**
     * Applies {@link JIPipeRunRequest#getParameters()}. The key is {@code "<nodeId>/<parameterId>"};
     * an empty node id addresses a global parameter. Values are JSON text deserialized into the
     * parameter's field class.
     */
    public static void applyParameters(JIPipeProject project, Map<String, String> overrides) {
        for (Map.Entry<String, String> entry : overrides.entrySet()) {
            String[] components = entry.getKey().split("/");
            String nodeId = components[0];
            String parameterId = String.join("/", Arrays.copyOfRange(components, 1, components.length));

            JIPipeParameterAccess access;
            if (!StringUtils.isNullOrEmpty(nodeId)) {
                JIPipeGraphNode node = project.getGraph().findNode(nodeId);
                if (node == null) {
                    throw new JIPipeRunRequestException("Could not find node nodeId='" + nodeId
                            + "'. Check if the UUID or alias ID are provided in the pipeline.");
                }
                JIPipeParameterTree tree = new JIPipeParameterTree(node);
                access = tree.getParameters().getOrDefault(parameterId, null);
                if (access == null) {
                    throw new JIPipeRunRequestException("Could not find parameter parameterId='" + parameterId
                            + "' in nodeId='" + nodeId + "'. Check if the UUID or alias ID are provided in the pipeline.");
                }
            } else {
                access = project.getMetadata().getGlobalParameters().get(parameterId);
                if (access == null) {
                    throw new JIPipeRunRequestException("Could not find parameter parameterId='" + parameterId
                            + "' in the set of global parameters.");
                }
            }

            Object value;
            try {
                value = JsonUtils.getObjectMapper().readerFor(access.getFieldClass()).readValue(entry.getValue());
            } catch (IOException e) {
                throw new JIPipeRunRequestException("Could not read parameter value '" + entry.getValue()
                        + "' into data type " + access.getFieldClass() + "!", e);
            }
            access.set(value);
        }
    }

    /**
     * Applies {@link JIPipeRunRequest#getUserPaths()}.
     */
    public static void applyUserPaths(JIPipeProject project, Map<String, String> userPaths) {
        for (Map.Entry<String, String> entry : userPaths.entrySet()) {
            project.getMetadata().getUserPaths().setUserPath(entry.getKey(), Path.of(entry.getValue()));
        }
    }

    /**
     * Result of {@link #loadAndApply(Path, JIPipeRunRequest, JIPipeProgressInfo)}.
     *
     * @param project       the loaded project (caller must {@code close()} it)
     * @param configuration the run configuration to pass to {@code JIPipeGraphRun}
     */
    public record AppliedRun(JIPipeProject project, JIPipeGraphRunConfiguration configuration) {
    }
}