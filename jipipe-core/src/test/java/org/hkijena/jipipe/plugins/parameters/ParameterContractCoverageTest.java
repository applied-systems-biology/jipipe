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

package org.hkijena.jipipe.plugins.parameters;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.automation.operations.InfoOperations;
import org.hkijena.jipipe.api.grouping.parameters.GraphNodeParameterReferenceGroupCollection;
import org.hkijena.jipipe.api.grouping.parameters.NodeGroupContents;
import org.hkijena.jipipe.api.runtimepartitioning.RuntimePartitionReferenceParameter;
import org.hkijena.jipipe.plugins.expressions.OptionalJIPipeExpressionParameter;
import org.hkijena.jipipe.plugins.parameters.library.colors.OptionalColorParameter;
import org.hkijena.jipipe.plugins.parameters.library.colors.OptionalColorMapParameter;
import org.hkijena.jipipe.plugins.parameters.library.images.ImageParameter;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.parameters.library.matrix.Matrix2DFloat;
import org.hkijena.jipipe.plugins.parameters.library.primitives.DynamicStringSetParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.JIPipeFontFamilySizeStyleColorParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.JIPipeFontFamilySizeStyleParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalDoubleParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalFloatParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalIntegerParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalIntegerRange;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalStringParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalTextAnnotationNameParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.vectors.OptionalVector2iParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.vectors.Vector2dParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.vectors.Vector2iParameter;
import org.hkijena.jipipe.plugins.parameters.library.quantities.OptionalQuantity;
import org.hkijena.jipipe.plugins.parameters.library.quantities.Quantity;
import org.hkijena.jipipe.plugins.parameters.library.references.ImageJDataExporterRef;
import org.hkijena.jipipe.plugins.parameters.library.references.ImageJDataImporterRef;
import org.hkijena.jipipe.plugins.parameters.library.references.IconRef;
import org.hkijena.jipipe.plugins.parameters.library.references.JIPipeDataInfoRef;
import org.hkijena.jipipe.plugins.parameters.library.references.OptionalDataInfoRefParameter;
import org.hkijena.jipipe.plugins.parameters.library.ranges.FloatNumberRangeParameter;
import org.hkijena.jipipe.plugins.parameters.library.ranges.IntNumberRangeParameter;
import org.hkijena.jipipe.plugins.parameters.library.roi.FixedMargin;
import org.hkijena.jipipe.plugins.parameters.library.roi.InnerMargin;
import org.hkijena.jipipe.plugins.parameters.library.roi.Margin;
import org.hkijena.jipipe.plugins.parameters.library.scripts.ImageJMacroParameter;
import org.hkijena.jipipe.plugins.parameters.library.scripts.PythonScriptParameter;
import org.hkijena.jipipe.plugins.parameters.library.table.ParameterTable;
import org.hkijena.jipipe.plugins.processes.ProcessEnvironment;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The agent-facing parameter contract gate (#1425): every parameter type
 * listed here carries a value-form contract (the type documentation that
 * get_node_docs and query_node append to parameter descriptions, and
 * set_parameter errors cite). The list is explicit - new types are covered
 * by the {@code ParameterContractAuditToolTest} audit, which produces the
 * worklist; this gate only keeps the audited types from eroding.
 * <p>
 * The annotation-name types (OptionalTextAnnotationNameParameter) are the
 * pilot case: an agent set '"Frame"' as the annotation name because the type
 * carried no contract.
 */
class ParameterContractCoverageTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    static Stream<Class<?>> parameterTypes() {
        return Stream.of(
                // optional wrappers (the content form per type)
                OptionalIntegerParameter.class,
                OptionalDoubleParameter.class,
                OptionalFloatParameter.class,
                OptionalStringParameter.class,
                OptionalJIPipeExpressionParameter.class,
                OptionalColorParameter.class,
                OptionalIntegerRange.class,
                OptionalQuantity.class,
                OptionalColorMapParameter.class,
                OptionalVector2iParameter.class,
                OptionalDataInfoRefParameter.class,
                OptionalTextAnnotationNameParameter.class,
                // composites
                Quantity.class,
                JIPipeDataInfoRef.class,
                HTMLText.class,
                IntNumberRangeParameter.class,
                FloatNumberRangeParameter.class,
                Vector2dParameter.class,
                Vector2iParameter.class,
                RuntimePartitionReferenceParameter.class,
                JIPipeFontFamilySizeStyleParameter.class,
                JIPipeFontFamilySizeStyleColorParameter.class,
                PythonScriptParameter.class,
                ImageJMacroParameter.class,
                DynamicStringSetParameter.class,
                Matrix2DFloat.class,
                ParameterTable.class,
                ImageParameter.class,
                IconRef.class,
                NodeGroupContents.class,
                GraphNodeParameterReferenceGroupCollection.class,
                ImageJDataImporterRef.class,
                ImageJDataExporterRef.class,
                ProcessEnvironment.class,
                Margin.class,
                InnerMargin.class,
                FixedMargin.class
        );
    }

    @ParameterizedTest
    @MethodSource("parameterTypes")
    void parameterTypeCarriesAValueFormContract(Class<?> parameterType) {
        String contract = InfoOperations.findParameterTypeDocs(parameterType);
        assertFalse(contract == null || contract.isBlank(),
                parameterType.getName() + " must carry a value-form contract "
                        + "(an @AddJIPipeDocumentationDescription on the class chain); "
                        + "without it agents infer the value form and set_parameter data is silently wrong");
    }

    /**
     * The contract of the annotation-name types must state that the name is
     * not an expression: the exact confusion of the #1425 session.
     */
    @Test
    void annotationNameContractStatesThePlainNameRule() {
        String contract = InfoOperations.findParameterTypeDocs(OptionalTextAnnotationNameParameter.class);
        assertTrue(contract.contains("not an expression"), "the contract: " + contract);
        assertTrue(contract.contains("annotation name"), "the contract: " + contract);
    }
}
