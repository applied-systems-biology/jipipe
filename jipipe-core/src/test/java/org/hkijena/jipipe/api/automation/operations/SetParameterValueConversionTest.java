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
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.parameters.AbstractJIPipeParameterCollection;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.nodes.JIPipeTextAnnotationMatchingMethod;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.parameters.api.collections.JIPipeListParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalIntegerRange;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalTextAnnotationNameParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.ranges.IntegerRange;
import org.hkijena.jipipe.plugins.parameters.library.ranges.FloatNumberRangeParameter;
import org.hkijena.jipipe.plugins.parameters.library.ranges.IntNumberRangeParameter;
import org.hkijena.jipipe.plugins.parameters.library.scripts.PythonScriptParameter;
import org.hkijena.jipipe.api.runtimepartitioning.RuntimePartitionReferenceParameter;
import org.hkijena.jipipe.plugins.parameters.api.options.JIPipeDynamicSetParameter;
import org.hkijena.jipipe.plugins.parameters.library.colors.OptionalColorParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.JIPipeFontFamilySizeStyleParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalTextAnnotationNameParameter;
import org.hkijena.jipipe.plugins.parameters.library.quantities.OptionalQuantity;
import org.hkijena.jipipe.plugins.parameters.library.primitives.vectors.Vector2dParameter;
import org.hkijena.jipipe.plugins.parameters.library.quantities.Quantity;
import org.hkijena.jipipe.plugins.parameters.library.references.JIPipeDataInfoRef;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The set_parameter value-conversion contract, fixed from a real agent session
 * (the session could not set list or CamelCase-enum parameters at all):
 * <ul>
 * <li>enum parameters accept the constant name, the constant name
 * case-insensitively, and the display string (toString) case-insensitively;
 * the error lists the ACCEPTED values;</li>
 * <li>list parameters parse a JSON array (or a single bare item) through
 * Jackson, including case-insensitive enum items - the raw String used to
 * reach the reflection setter and every list parameter failed with
 * "argument type mismatch".</li>
 * </ul>
 * The test drives the real setParameter over a small registered node whose
 * parameter collection carries one enum and two list parameters.
 */
class SetParameterValueConversionTest {

    /** CamelCase constants with display toStrings: the exact shape that failed. */
    public enum DisplayEnum {
        FirstValue,
        SecondValue;

        @Override
        public String toString() {
            return this == FirstValue ? "The first value" : "The second value";
        }
    }

    public static class DisplayEnumList extends JIPipeListParameter<DisplayEnum> {
        public DisplayEnumList() {
            super(DisplayEnum.class);
        }
    }

    public static class StringList extends JIPipeListParameter<String> {
        public StringList() {
            super(String.class);
        }
    }

    /** A concrete dynamic set with a fixed allowed set: the measurement-set shape. */
    public static class TestItemSet extends JIPipeDynamicSetParameter<String> {
        public TestItemSet() {
            setAllowedValues(new java.util.HashSet<>(java.util.List.of("Alpha", "Beta")));
        }
    }

    public static class ConversionSettings extends AbstractJIPipeParameterCollection {
        private DisplayEnum enumValue = DisplayEnum.FirstValue;
        private DisplayEnumList enumList = new DisplayEnumList();
        private StringList stringList = new StringList();
        private OptionalTextAnnotationNameParameter optionalAnnotation = new OptionalTextAnnotationNameParameter();
        private OptionalIntegerRange optionalRange = new OptionalIntegerRange();
        private IntNumberRangeParameter intNumberRange = new IntNumberRangeParameter();
        private FloatNumberRangeParameter floatNumberRange = new FloatNumberRangeParameter();
        private Vector2dParameter vector2d = new Vector2dParameter();
        private JIPipeDataInfoRef dataInfoRef = new JIPipeDataInfoRef();
        private PythonScriptParameter pythonScript = new PythonScriptParameter();
        private RuntimePartitionReferenceParameter partitionReference = new RuntimePartitionReferenceParameter();
        private JIPipeFontFamilySizeStyleParameter fontFamilySizeStyle = new JIPipeFontFamilySizeStyleParameter();
        private TestItemSet itemSet = new TestItemSet();
        private OptionalColorParameter optionalColor = new OptionalColorParameter();
        private OptionalQuantity optionalQuantity = new OptionalQuantity();

        @JIPipeParameter("matching-method")
        public DisplayEnum getEnumValue() {
            return enumValue;
        }

        @JIPipeParameter("matching-method")
        public void setEnumValue(DisplayEnum enumValue) {
            this.enumValue = enumValue;
        }

        @JIPipeParameter("enum-list")
        public DisplayEnumList getEnumList() {
            return enumList;
        }

        @JIPipeParameter("enum-list")
        public void setEnumList(DisplayEnumList enumList) {
            this.enumList = enumList;
        }

        @JIPipeParameter("string-list")
        public StringList getStringList() {
            return stringList;
        }

        @JIPipeParameter("string-list")
        public void setStringList(StringList stringList) {
            this.stringList = stringList;
        }

        @JIPipeParameter("optional-annotation")
        public OptionalTextAnnotationNameParameter getOptionalAnnotation() {
            return optionalAnnotation;
        }

        @JIPipeParameter("optional-annotation")
        public void setOptionalAnnotation(OptionalTextAnnotationNameParameter optionalAnnotation) {
            this.optionalAnnotation = optionalAnnotation;
        }

        @JIPipeParameter("optional-range")
        public OptionalIntegerRange getOptionalRange() {
            return optionalRange;
        }

        @JIPipeParameter("optional-range")
        public void setOptionalRange(OptionalIntegerRange optionalRange) {
            this.optionalRange = optionalRange;
        }

        @JIPipeParameter("int-number-range")
        public IntNumberRangeParameter getIntNumberRange() {
            return intNumberRange;
        }

        @JIPipeParameter("int-number-range")
        public void setIntNumberRange(IntNumberRangeParameter intNumberRange) {
            this.intNumberRange = intNumberRange;
        }

        @JIPipeParameter("float-number-range")
        public FloatNumberRangeParameter getFloatNumberRange() {
            return floatNumberRange;
        }

        @JIPipeParameter("float-number-range")
        public void setFloatNumberRange(FloatNumberRangeParameter floatNumberRange) {
            this.floatNumberRange = floatNumberRange;
        }

        @JIPipeParameter("vector-2d")
        public Vector2dParameter getVector2d() {
            return vector2d;
        }

        @JIPipeParameter("vector-2d")
        public void setVector2d(Vector2dParameter vector2d) {
            this.vector2d = vector2d;
        }

        @JIPipeParameter("data-info-ref")
        public JIPipeDataInfoRef getDataInfoRef() {
            return dataInfoRef;
        }

        @JIPipeParameter("data-info-ref")
        public void setDataInfoRef(JIPipeDataInfoRef dataInfoRef) {
            this.dataInfoRef = dataInfoRef;
        }

        @JIPipeParameter("python-script")
        public PythonScriptParameter getPythonScript() {
            return pythonScript;
        }

        @JIPipeParameter("python-script")
        public void setPythonScript(PythonScriptParameter pythonScript) {
            this.pythonScript = pythonScript;
        }

        @JIPipeParameter("partition-reference")
        public RuntimePartitionReferenceParameter getPartitionReference() {
            return partitionReference;
        }

        @JIPipeParameter("partition-reference")
        public void setPartitionReference(RuntimePartitionReferenceParameter partitionReference) {
            this.partitionReference = partitionReference;
        }

        @JIPipeParameter("font")
        public JIPipeFontFamilySizeStyleParameter getFontFamilySizeStyle() {
            return fontFamilySizeStyle;
        }

        @JIPipeParameter("font")
        public void setFontFamilySizeStyle(JIPipeFontFamilySizeStyleParameter fontFamilySizeStyle) {
            this.fontFamilySizeStyle = fontFamilySizeStyle;
        }

        @JIPipeParameter("item-set")
        public TestItemSet getItemSet() {
            return itemSet;
        }

        @JIPipeParameter("item-set")
        public void setItemSet(TestItemSet itemSet) {
            this.itemSet = itemSet;
        }

        @JIPipeParameter("optional-color")
        public OptionalColorParameter getOptionalColor() {
            return optionalColor;
        }

        @JIPipeParameter("optional-color")
        public void setOptionalColor(OptionalColorParameter optionalColor) {
            this.optionalColor = optionalColor;
        }

        @JIPipeParameter("optional-quantity")
        public OptionalQuantity getOptionalQuantity() {
            return optionalQuantity;
        }

        @JIPipeParameter("optional-quantity")
        public void setOptionalQuantity(OptionalQuantity optionalQuantity) {
            this.optionalQuantity = optionalQuantity;
        }
    }

    @AddJIPipeInputSlot(value = JIPipeData.class, name = "Input", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Output", create = true)
    public static class ConversionTestNode extends JIPipeSimpleIteratingAlgorithm {
        private ConversionSettings settings = new ConversionSettings();

        public ConversionTestNode(JIPipeNodeInfo info) {
            super(info);
        }

        public ConversionTestNode(ConversionTestNode other) {
            super(other);
            this.settings = new ConversionSettings();
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            iterationStep.addOutputData(getFirstOutputSlot(), iterationStep.getInputData(getFirstInputSlot(), JIPipeData.class, progressInfo), progressInfo);
        }

        @JIPipeParameter("settings")
        public ConversionSettings getSettings() {
            return settings;
        }
    }

    private static final String NODE_ID = "test-set-parameter-conversion-node";

    @BeforeAll
    static void ensureJIPipe() {
        org.hkijena.jipipe.JIPipe.ensureInstance();
        if (!org.hkijena.jipipe.JIPipe.getNodes().hasNodeInfoWithId(NODE_ID)) {
            org.hkijena.jipipe.JIPipe.getNodes().register(
                    new org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo(NODE_ID, ConversionTestNode.class),
                    new org.hkijena.jipipe.JIPipeMutableDependency("set-parameter-conversion-test", "1.0.0",
                            "set-parameter-conversion-test"));
        }
    }

    private static JIPipeGraphNode createNode() {
        return org.hkijena.jipipe.JIPipe.createNode(NODE_ID);
    }

    private static JsonNode setParameter(JIPipeGraphNode node, String key, String value) {
        JIPipeProject project = new JIPipeProject();
        project.getGraph().insertNode(node, null);
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        AutomationContext ctx = new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
        return JIPipeAutomationAPI.setParameter(ctx, project.getGraph().getAliasIdOf(node), key, value);
    }

    private static IllegalArgumentException expectFailure(JIPipeGraphNode node, String key, String value) {
        try {
            setParameter(node, key, value);
        } catch (IllegalArgumentException e) {
            return e;
        }
        throw new AssertionError("Expected an IllegalArgumentException for '" + value + "'");
    }

    @Test
    void enumAcceptsTheExactConstantName() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/matching-method", "SecondValue");
        assertEquals(DisplayEnum.SecondValue,
                ((ConversionTestNode) node).getSettings().getEnumValue());
    }

    @Test
    void enumAcceptsTheConstantNameCaseInsensitively() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/matching-method", "secondvalue");
        assertEquals(DisplayEnum.SecondValue,
                ((ConversionTestNode) node).getSettings().getEnumValue());
    }

    @Test
    void enumAcceptsTheDisplayStringCaseInsensitively() {
        // The old error message ADVERTISED the display strings while accepting
        // neither them nor the constants ("CustomExpression" was rejected).
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/matching-method", "the second value");
        assertEquals(DisplayEnum.SecondValue,
                ((ConversionTestNode) node).getSettings().getEnumValue());
    }

    @Test
    void enumErrorListsTheAcceptedValues() {
        JIPipeGraphNode node = createNode();
        IllegalArgumentException error = expectFailure(node, "settings/matching-method", "wrong");
        String message = error.getMessage();
        assertTrue(message.contains("SecondValue"), "the error must list the constant names: " + message);
        assertTrue(message.contains("The second value"),
                "the error must list the display strings (they are what the UI shows): " + message);
    }

    @Test
    void listAcceptsAJsonArray() {
        // The old code fell through to returning the raw String, which the
        // reflection setter rejected with "argument type mismatch".
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/string-list", "[\"a\",\"b\"]");
        assertEquals(List.of("a", "b"),
                ((ConversionTestNode) node).getSettings().getStringList());
    }

    @Test
    void listAcceptsASingleBareItem() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/string-list", "a");
        assertEquals(List.of("a"),
                ((ConversionTestNode) node).getSettings().getStringList());
    }

    @Test
    void enumListAcceptsCaseInsensitiveConstantNames() {
        // The Cellpose model list's real shape: a list of enums whose
        // constants are CamelCase/underscore names.
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/enum-list", "[\"secondvalue\"]");
        assertEquals(1, ((ConversionTestNode) node).getSettings().getEnumList().size());
        assertEquals(DisplayEnum.SecondValue, ((ConversionTestNode) node).getSettings().getEnumList().get(0));
    }

    /**
     * The I-c field repro: a flat key ("custom-annotation-matching") failed
     * while the working key is the nested
     * "jipipe:data-batch-generation/custom-annotation-matching". The not-found
     * error must enumerate the node's available parameter keys so an agent
     * can discover the right path, and hint that sub-parameters need their
     * full path.
     */
    @Test
    void notFoundErrorEnumeratesAvailableKeys() {
        JIPipeGraphNode node = createNode();
        IllegalArgumentException error = expectFailure(node, "matching-method", "wrong");
        String message = error.getMessage();
        assertTrue(message.contains("matching-method"),
                "the error must repeat the requested key: " + message);
        assertTrue(message.contains("settings/matching-method"),
                "the error must enumerate the available keys (the nested sibling): " + message);
        assertTrue(message.contains("settings/string-list"),
                "the error must enumerate the other keys too: " + message);
        assertTrue(message.toLowerCase().contains("full path"),
                "the error must hint that sub-parameters need their full path: " + message);
    }

    /**
     * The optional-parameter contract, fixed from the blob-analysis agent
     * session (the session could not enable the import node's title
     * annotation in ANY encoding, so the pipeline could not annotate its data
     * and the whole per-image grouping collapsed): a plain content value
     * ENABLES the optional parameter and stores the content, and the
     * project-file JSON {"enabled": ..., "value"|"content": ...} controls the
     * flag explicitly. The assertion reads the LIVE node's parameter, the
     * same path an import node's title annotation takes.
     */
    @Test
    void optionalParameterPlainValueEnablesAndStoresTheContent() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/optional-annotation", "Image");

        OptionalTextAnnotationNameParameter stored =
                ((ConversionTestNode) node).getSettings().getOptionalAnnotation();
        assertTrue(stored.isEnabled(), "the plain value must enable the optional parameter");
        assertEquals("Image", stored.getContent());
    }

    @Test
    void optionalParameterJsonObjectControlsEnabledAndContent() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/optional-annotation", "{\"enabled\": false, \"value\": \"Image\"}");

        OptionalTextAnnotationNameParameter stored =
                ((ConversionTestNode) node).getSettings().getOptionalAnnotation();
        assertFalse(stored.isEnabled(), "the JSON form sets the enabled flag verbatim");
        assertEquals("Image", stored.getContent(), "'value' is accepted as the content alias");
    }

    /**
     * The Paul_Kerstin agent session (#1425): the agent set the hyperstack
     * splitter's target-dimension-annotation to the value '"Frame"' - with
     * literal double quotes, likely over-generalizing the plot-column quoting
     * rule. The quotes became part of the annotation NAME, no downstream node
     * could reference the annotation, and the whole per-frame data management
     * matched nothing. An annotation name is a plain string: surrounding
     * quotes are stripped and reported.
     */
    @Test
    void annotationNamePlainValueStripsSurroundingDoubleQuotes() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/optional-annotation", "\"Frame\"");

        OptionalTextAnnotationNameParameter stored =
                ((ConversionTestNode) node).getSettings().getOptionalAnnotation();
        assertTrue(stored.isEnabled(), "the plain value must enable the optional parameter");
        assertEquals("Frame", stored.getContent(),
                "surrounding double quotes must not become part of the annotation name");
    }

    @Test
    void annotationNamePlainValueStripsSurroundingSingleQuotes() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/optional-annotation", "'Frame'");

        OptionalTextAnnotationNameParameter stored =
                ((ConversionTestNode) node).getSettings().getOptionalAnnotation();
        assertEquals("Frame", stored.getContent(),
                "surrounding single quotes must not become part of the annotation name");
    }

    /**
     * The response must say WHAT happened: the operation contract says the
     * response carries the effective value, and the stripping is a change of
     * the agent's literal input, so the response names it in a warning.
     */
    @Test
    void annotationNameQuoteStrippingAddsAWarningToTheResponse() {
        JIPipeGraphNode node = createNode();
        JsonNode response = setParameter(node, "settings/optional-annotation", "\"Frame\"");

        assertTrue(response.has("warning") && !response.get("warning").isNull(),
                "the response must carry a warning when quotes were stripped: " + response);
        assertTrue(response.get("warning").asText().toLowerCase().contains("quote"),
                "the warning must mention the quotes: " + response);
    }

    @Test
    void annotationNameValueWithoutQuotesWarnsNothing() {
        JIPipeGraphNode node = createNode();
        JsonNode response = setParameter(node, "settings/optional-annotation", "Frame");

        assertFalse(response.has("warning"),
                "a verbatim value must not produce a warning: " + response);
    }

    @Test
    void annotationNameJsonFormStripsQuotesFromTheContent() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/optional-annotation", "{\"enabled\": true, \"content\": \"\\\"Frame\\\"\"}");

        OptionalTextAnnotationNameParameter stored =
                ((ConversionTestNode) node).getSettings().getOptionalAnnotation();
        assertEquals("Frame", stored.getContent(),
                "the JSON form's content must not carry literal quotes either");
    }

    /**
     * The same agent session tried to limit the Cellpose test run to two
     * frames with "0-1" - the batch limit is an OptionalIntegerRange, and the
     * range text form (the exact form the project file itself stores) was
     * refused, so the agent skipped its sanity run and started the full
     * 361-frame GPU run instead.
     */
    @Test
    void optionalIntegerRangeAcceptsTheRangeTextForm() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/optional-range", "0-1");

        OptionalIntegerRange stored = ((ConversionTestNode) node).getSettings().getOptionalRange();
        assertTrue(stored.isEnabled(), "the plain value must enable the optional parameter");
        assertEquals(List.of(0, 1),
                IntegerRange.getIntegersFromRangeString(stored.getContent().getValue()),
                "the stored range must be the requested frames");
    }

    @Test
    void optionalIntegerRangeRejectsGarbageWithTheFormatHint() {
        JIPipeGraphNode node = createNode();
        IllegalArgumentException error = expectFailure(node, "settings/optional-range", "abc");
        String message = error.getMessage();
        assertTrue(message.contains("abc"), "the error must repeat the value: " + message);
        assertTrue(message.contains("[from]-[to]"),
                "the error must state the range format so an agent can retry: " + message);
    }

    /**
     * The #1425 audit's functional gaps: parameter types with NO accepted
     * set_parameter encoding at all. Each contract below pins the encoding
     * the audit documented, so the agent-facing value forms stay true.
     */
    @Test
    void intNumberRangeAcceptsTheMinMaxJson() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/int-number-range", "{\"min\": 0, \"max\": 10}");

        IntNumberRangeParameter stored = ((ConversionTestNode) node).getSettings().getIntNumberRange();
        assertEquals(0, stored.getMin(), "the stored minimum");
        assertEquals(10, stored.getMax(), "the stored maximum");
    }

    @Test
    void floatNumberRangeAcceptsTheMinMaxJson() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/float-number-range", "{\"min\": 0.5, \"max\": 2.0}");

        FloatNumberRangeParameter stored = ((ConversionTestNode) node).getSettings().getFloatNumberRange();
        assertEquals(0.5f, stored.getMin(), 1e-6, "the stored minimum");
        assertEquals(2.0f, stored.getMax(), 1e-6, "the stored maximum");
    }

    @Test
    void numberRangeRejectsGarbageWithTheJsonHint() {
        JIPipeGraphNode node = createNode();
        IllegalArgumentException error = expectFailure(node, "settings/int-number-range", "abc");
        assertTrue(error.getMessage().contains("min"), "the error must state the JSON encoding: "
                + error.getMessage());
    }

    @Test
    void vector2dAcceptsTheXYJson() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/vector-2d", "{\"x\": 1.5, \"y\": -2.0}");

        Vector2dParameter stored = ((ConversionTestNode) node).getSettings().getVector2d();
        assertEquals(1.5, stored.getX(), 1e-9, "the stored x");
        assertEquals(-2.0, stored.getY(), 1e-9, "the stored y");
    }

    @Test
    void dataInfoRefAcceptsARegisteredDataTypeId() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/data-info-ref", "jipipe:data");

        JIPipeDataInfoRef stored = ((ConversionTestNode) node).getSettings().getDataInfoRef();
        assertEquals("jipipe:data", stored.getInfo().getId(), "the referenced data type");
    }

    @Test
    void dataInfoRefRejectsAnUnknownDataTypeId() {
        JIPipeGraphNode node = createNode();
        IllegalArgumentException error = expectFailure(node, "settings/data-info-ref", "no-such-data-type");
        assertTrue(error.getMessage().toLowerCase().contains("data type"),
                "the error must say what the value must be: " + error.getMessage());
    }

    @Test
    void pythonScriptAcceptsTheCodeJson() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/python-script", "{\"code\": \"print(1)\"}");

        assertEquals("print(1)", ((ConversionTestNode) node).getSettings().getPythonScript().getCode(),
                "the stored script code");
    }

    @Test
    void partitionReferenceAcceptsTheIndexJson() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/partition-reference", "{\"index\": 2}");

        assertEquals(2, ((ConversionTestNode) node).getSettings().getPartitionReference().getIndex(),
                "the referenced partition index");
    }

    @Test
    void fontFamilySizeStyleAcceptsTheProjectFileJson() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/font", "{\"family\": \"Arial\", \"size\": 12, \"style\": 1}");

        JIPipeFontFamilySizeStyleParameter stored = ((ConversionTestNode) node).getSettings().getFontFamilySizeStyle();
        assertEquals("Arial", stored.getFamily(), "the stored family");
        assertEquals(12, stored.getSize(), "the stored size");
        assertEquals(1, stored.getStyle(), "the stored style flags");
    }

    @Test
    void dynamicSetAcceptsAnArrayOfAllowedItemNames() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/item-set", "[\"alpha\"]");

        var stored = ((ConversionTestNode) node).getSettings().getItemSet();
        assertEquals(java.util.Set.of("Alpha"), stored.getValues(),
                "item names match the allowed values case-insensitively");
    }

    @Test
    void dynamicSetRejectsUnknownItemNamesWithTheAllowedList() {
        JIPipeGraphNode node = createNode();
        IllegalArgumentException error = expectFailure(node, "settings/item-set", "[\"Alpha\", \"Gamma\"]");
        String message = error.getMessage();
        assertTrue(message.contains("Gamma"), "the error must repeat the unknown item: " + message);
        assertTrue(message.contains("Alpha"), "the error must list the allowed items: " + message);
    }

    @Test
    void optionalColorAcceptsTheHexContent() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/optional-color", "#FF0000");

        OptionalColorParameter stored = ((ConversionTestNode) node).getSettings().getOptionalColor();
        assertTrue(stored.isEnabled(), "the plain value must enable the optional parameter");
        assertEquals(java.awt.Color.RED, stored.getContent(), "the stored color");
    }

    @Test
    void optionalQuantityAcceptsTheValueUnitContent() {
        JIPipeGraphNode node = createNode();
        setParameter(node, "settings/optional-quantity", "5 px");

        OptionalQuantity stored = ((ConversionTestNode) node).getSettings().getOptionalQuantity();
        assertTrue(stored.isEnabled(), "the plain value must enable the optional parameter");
        assertEquals(new Quantity(5.0, "px"), stored.getContent(), "the stored quantity");
    }
}