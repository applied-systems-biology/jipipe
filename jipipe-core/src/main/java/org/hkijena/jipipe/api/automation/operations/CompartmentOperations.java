package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;

/**
 * Built-in compartment operations.
 */
public class CompartmentOperations {

    /**
     * Removes a compartment (and every node inside it).
     * <p>
     * The operation carries its own permission default ({@code Ask}, pinned at
     * registration via {@code setDefaultState}): destroying a whole compartment
     * is not covered by grants of other graph edit operations.
     */
    public static class RemoveCompartment implements AutomationOperation {
        @Override
        public String getId() {
            return "graph.remove_compartment";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Removes the compartment and every node inside it. Asks for its own permission; not covered by graph edit grants.";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment-id", "Compartment UUID or alias to remove").required()
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Modify;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JIPipeAutomationAPI.removeCompartment(ctx, params.get("compartment-id").asText());
            return new ObjectMapper().createObjectNode().put("success", true);
        }
    }

    /**
     * Disconnects two compartments (severs the compartment-to-compartment connection).
     * <p>
     * The operation carries its own permission default ({@code Ask}, pinned at
     * registration via {@code setDefaultState}): the disconnect cascades into other
     * compartments (the boundary visibility is recomputed, invalidated main-graph edges
     * are force-disconnected, an IO interface is inserted at the boundary), which is not
     * covered by grants of other graph edit operations.
     */
    public static class DisconnectCompartment implements AutomationOperation {
        @Override
        public String getId() {
            return "graph.disconnect_compartment";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Disconnects two compartments: severs the compartment connection and lets the boundary cascade run (visibility recompute, forced disconnects, IO interface transfer). Asks for its own permission; not covered by graph edit grants.";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("source-compartment-id", "UUID or alias of the source compartment (the one whose output feeds the connection)").required()
                .string("target-compartment-id", "UUID or alias of the target compartment (the one that receives the connection)").required()
                .string("output-slot-name", "Name of the source compartment's output slot to sever. Optional when the source compartment has exactly one output slot")
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Modify;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JsonNode slotName = params.get("output-slot-name");
            JIPipeAutomationAPI.disconnectCompartment(ctx,
                    params.get("source-compartment-id").asText(),
                    params.get("target-compartment-id").asText(),
                    slotName == null || slotName.isNull() ? null : slotName.asText());
            return new ObjectMapper().createObjectNode().put("success", true);
        }
    }
}
