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

package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the permission-gated {@code undo} and {@code redo} automation operations:
 * they act on an editing context's history-journal stack with the same inverse/forward
 * delta semantics the UI's Ctrl+Z / Ctrl+Shift+Z use. The schema is closed
 * (additionalProperties false) and documents the three named contexts; resolution is
 * explicit selector (named context to its journal sentinel, otherwise a compartment
 * reference via the requireCompartment contract) with no selector and no stage graph
 * override failing by naming the accepted selectors. A refused undo/redo surfaces the
 * journal's pinned refusal reason verbatim (a failed execution, not an invented string).
 */
public class AutomationUndoRedoOperationsTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
    }

    /**
     * The whitelist of core node-type ids known to instantiate headless (the canvas
     * annotation nodes, registered by the prepackaged core plugin): the probe used to
     * instantiate the WHOLE node registry (slow, and it touched every type's constructor)
     * is narrowed to these. The assumeTrue skip stays: a future environment without the
     * annotation nodes (or a rename) degrades to a skip instead of a failure.
     */
    private static JIPipeNodeInfo findInstantiableNodeInfo() {
        for (String id : List.of("graph-annotation-text-box", "graph-annotation-arrow")) {
            JIPipeNodeInfo info = JIPipe.getNodes().getInfoById(id);
            if (info != null) {
                try {
                    info.newInstance();
                    return info;
                } catch (Exception ignored) {
                    // Uninstantiable in this environment: try the next whitelisted id
                }
            }
        }
        return null;
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    @Test
    void schemaIsClosedAndDocumentsSelectors() {
        JsonNode schema = new HistoryOperations.Undo().getInputSchema();
        assertEquals("object", schema.get("type").asText(), "the input schema must be an object");
        assertFalse(schema.get("additionalProperties").asBoolean(),
                "the schema must be closed (additionalProperties false)");

        JsonNode property = schema.get("properties").get("compartment-id");
        assertNotNull(property, "the schema must declare the compartment-id property");
        assertEquals("string", property.get("type").asText());

        JsonNode required = schema.get("required");
        boolean isRequired = required != null && required.isArray()
                && required.findValue("compartment-id") != null;
        assertFalse(isRequired, "compartment-id must be optional (omitted means the stage context)");

        String description = property.get("description").asText();
        assertTrue(description.contains("compartments"),
                "the description must name the 'compartments' context: " + description);
        assertTrue(description.contains("project-overview"),
                "the description must name the 'project-overview' context: " + description);
        assertTrue(description.contains("project-settings"),
                "the description must name the 'project-settings' context: " + description);
    }

    @Test
    void undoAppliesTheInverseDeltaViaTheJournal() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Undo");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);

        int before = project.getGraph().getGraphNodes().size();
        JIPipeAutomationAPI.addNode(ctx, context.toString(), info.getId(), 0, 0);
        int after = project.getGraph().getGraphNodes().size();
        assertTrue(after > before, "the agent mutation added a node");

        JsonNode params = mapper.createObjectNode().put("compartment-id", context.toString());
        JsonNode result = new HistoryOperations.Undo().execute(ctx, params);

        assertTrue(result.path("undone").asBoolean(),
                "a successful undo reports undone=true: " + result);
        assertEquals(before, project.getGraph().getGraphNodes().size(),
                "the agent-added node is undone: the pre-mutation state is restored");
    }

    @Test
    void refusalSurfacesVerbatim() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Empty");
        AutomationContext ctx = createContext(project);
        JsonNode params = mapper.createObjectNode()
                .put("compartment-id", compartment.getProjectCompartmentUUID().toString());

        // A compartment with no entries on its undo stack: the journal refuses with its
        // pinned empty-stack string, which the operation must surface verbatim (a failed
        // execution, not an invented message).
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new HistoryOperations.Undo().execute(ctx, params));
        assertEquals("no changes to undo in this context", ex.getMessage(),
                "the refusal must be the journal's pinned reason, verbatim");
    }

    @Test
    void namedContextsResolve() {
        JIPipeProject project = new JIPipeProject();
        AutomationContext ctx = createContext(project);

        // 'compartments' resolves to COMPARTMENTS_CONTEXT and works on a compartment-graph
        // entry (the add_compartment mutation is attributed to that sentinel).
        int compartmentsBefore = project.getCompartments().size();
        JIPipeAutomationAPI.addCompartment(ctx, "New compartment");
        assertEquals(compartmentsBefore + 1, project.getCompartments().size(),
                "the add_compartment mutation created a compartment");

        JsonNode compartmentsParams = mapper.createObjectNode().put("compartment-id", "compartments");
        JsonNode result = new HistoryOperations.Undo().execute(ctx, compartmentsParams);
        assertTrue(result.path("undone").asBoolean(),
                "undo of the 'compartments' context reverts the add_compartment entry: " + result);
        assertEquals(compartmentsBefore, project.getCompartments().size(),
                "the created compartment is gone again");

        // 'project-overview' and 'project-settings' resolve to their sentinels (they are NOT
        // unknown-compartment refusals); their stacks are empty by design, so the undo/redo
        // refuse with the pinned empty-stack string.
        IllegalStateException overview = assertThrows(IllegalStateException.class,
                () -> new HistoryOperations.Undo().execute(ctx,
                        mapper.createObjectNode().put("compartment-id", "project-overview")));
        assertEquals("no changes to undo in this context", overview.getMessage(),
                "project-overview resolves to a real (empty) context, not an unknown one");

        IllegalStateException settings = assertThrows(IllegalStateException.class,
                () -> new HistoryOperations.Redo().execute(ctx,
                        mapper.createObjectNode().put("compartment-id", "project-settings")));
        assertEquals("no changes to redo in this context", settings.getMessage(),
                "project-settings resolves to a real (empty) context, not an unknown one");
    }

    @Test
    void unknownCompartmentFailsInvalid() {
        JIPipeProject project = new JIPipeProject();
        AutomationContext ctx = createContext(project);
        JsonNode params = mapper.createObjectNode().put("compartment-id", "not-a-real-compartment");

        // An unknown compartment reference (not a named context, not a UUID/alias/name of a
        // registered compartment) fails with the requireCompartment contract (an
        // IllegalArgumentException, which the endpoint maps to code 'invalid').
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new HistoryOperations.Undo().execute(ctx, params));
        assertTrue(ex.getMessage().contains("Compartment not found"),
                "the unknown-compartment refusal must use the requireCompartment message: "
                        + ex.getMessage());
    }

    @Test
    void missingSelectorFailsNamingSelectors() {
        JIPipeProject project = new JIPipeProject();
        AutomationContext ctx = createContext(project); // no stage graph override

        // No compartment-id and no override: the operation must fail (IAE, endpoint 'invalid')
        // naming the accepted selectors, so the agent knows what to pass.
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new HistoryOperations.Undo().execute(ctx, mapper.createObjectNode()));
        String message = ex.getMessage();
        assertTrue(message.contains("compartments"),
                "the missing-selector error must name the 'compartments' context: " + message);
        assertTrue(message.contains("project-overview"),
                "the missing-selector error must name the 'project-overview' context: " + message);
        assertTrue(message.contains("project-settings"),
                "the missing-selector error must name the 'project-settings' context: " + message);
    }
}
