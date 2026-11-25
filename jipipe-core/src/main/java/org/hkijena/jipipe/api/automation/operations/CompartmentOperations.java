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
}
