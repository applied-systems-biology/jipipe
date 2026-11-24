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
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;

/**
 * Built-in canvas-space operations: the recovery and normalization paths of the agent
 * placement protocol's canvas space. The placement validator hard-rejects negative
 * coordinates (never clipped, never auto-expanded); {@code expand_canvas} is the way an
 * agent makes room, {@code crop_canvas} normalizes the stored locations back to the
 * one-cell margin. Both shift the whole compartment content and report their delta so
 * the agent converts its own cached coordinates.
 */
public class CanvasOperations {

    public static class ExpandCanvas implements AutomationOperation {
        @Override
        public String getId() {
            return "expand_canvas";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Make room in a compartment's canvas space by shifting EVERYTHING of that compartment"
                    + " (every node, note, and edge control point) right, down, or both by the given number of"
                    + " grid cells - the same shift the canvas drag performs when a move crosses the origin."
                    + " This is the recovery path for the placement protocol's negative-coordinate rejection:"
                    + " expand first, then retry the placement at the shifted position (positions_after ="
                    + " positions_before + delta). The response carries delta {dx, dy} in grid cells (positive"
                    + " = content moved right/down). An empty compartment still reports the requested delta"
                    + " (nothing moved, but convert your cached coordinates anyway). All previously tested"
                    + " placement spots of the compartment are invalidated: re-test before committing";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment", "Compartment whose canvas space is expanded (UUID, alias, or name);"
                        + " omit to expand the no-compartment space")
                .enumeration("side", "Where to make room: left makes room at the left edge (everything shifts"
                        + " right), top makes room at the top edge (everything shifts down), both shifts right"
                        + " and down", "left", "top", "both").required()
                .integer("cells", "How many grid cells of room to make (at least 1)").required().minimum(1)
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
            String compartment = params.has("compartment") ? params.get("compartment").asText() : null;
            if (!params.has("side")) {
                throw new IllegalArgumentException("side is required: left, top, or both");
            }
            if (!params.has("cells")) {
                throw new IllegalArgumentException("cells is required: how many grid cells of room to make (at least 1)");
            }
            return JIPipeAutomationAPI.expandCanvas(ctx, compartment,
                    params.get("side").asText(), params.get("cells").asInt());
        }
    }

    public static class CropCanvas implements AutomationOperation {
        @Override
        public String getId() {
            return "crop_canvas";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Normalize a compartment's canvas space: shift everything of that compartment (every node,"
                    + " note, and edge control point) so the top-leftmost content sits at grid cell (1, 1)"
                    + " (one cell of margin). The response carries delta {dx, dy} in grid cells (positive ="
                    + " content moved right/down). This is a coordinate normalization, not a content change:"
                    + " the modified flag is preserved (the canvas crop semantics). Destructive to coordinates:"
                    + " all previously tested placement spots of the compartment are invalidated, re-test"
                    + " before committing. An empty compartment (or one already at the margin) returns"
                    + " delta {0, 0} and changes nothing";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment", "Compartment whose canvas space is normalized (UUID, alias, or name);"
                        + " omit for the no-compartment space")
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
            String compartment = params.has("compartment") ? params.get("compartment").asText() : null;
            return JIPipeAutomationAPI.cropCanvas(ctx, compartment);
        }
    }
}
