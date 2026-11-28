package org.hkijena.jipipe.plugins.parameters.library.pairs;

import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;
import org.hkijena.jipipe.plugins.parameters.api.collections.JIPipeListParameter;

/**
 * A collection of multiple {@link StringQueryExpressionAndStringPairParameter}
 */
@AddJIPipeDocumentationDescription(description = "This parameter is a list of expression overrides: each item maps " +
        "one parameter to an expression that generates its value. The value written by agents is a JSON array of " +
        "objects <code>{\"key\": \"<parameter storage path>\", \"value\": \"<expression>\"}</code>, for example " +
        "<code>[{\"key\": \"size\", \"value\": \"#Area * 2\"}]</code>. The parameter key is the storage path that " +
        "query_node reports.")
public class StringQueryExpressionAndStringPairParameterList extends JIPipeListParameter<StringQueryExpressionAndStringPairParameter> {
    /**
     * Creates a new instance
     */
    public StringQueryExpressionAndStringPairParameterList() {
        super(StringQueryExpressionAndStringPairParameter.class);
    }

    /**
     * Creates a copy
     *
     * @param other the original
     */
    public StringQueryExpressionAndStringPairParameterList(StringQueryExpressionAndStringPairParameterList other) {
        super(StringQueryExpressionAndStringPairParameter.class);
        for (StringQueryExpressionAndStringPairParameter filter : other) {
            add(new StringQueryExpressionAndStringPairParameter(filter));
        }
    }
}
