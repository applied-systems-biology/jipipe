/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichweite-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.plugins.expressions;

import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PositionAwareSyntaxCheckTest {

    @BeforeAll
    static void initialize() {
        // Initialize the registry first: a bare getEvaluatorInstance() would
        // cache a function-less evaluator without the rebuild hook (the static
        // singleton lives until a later extension-registered event)
        JIPipe.ensureInstance();
    }

    @Test
    void validExpressionHasNoResult() {
        assertNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed("1 + 2"));
    }

    @Test
    void unmatchedParenReportsPosition() {
        JIPipeExpressionEvaluator.SyntaxCheckResult result =
                JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed("1 + (2");
        assertNotNull(result);
        assertTrue(result.getMessage().contains("parenthes"), result.getMessage());
        assertTrue(result.getStartOffset() >= 0);
        assertTrue(result.getLength() > 0);
        assertEquals("1 + (2".length(), result.getStartOffset() + result.getLength(),
                "the unclosed opener is the squiggle anchor");
    }

    @Test
    void unmatchedClosingParenReportsItsToken() {
        JIPipeExpressionEvaluator.SyntaxCheckResult result =
                JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed("1 + 2)");
        assertNotNull(result);
        assertEquals(5, result.getStartOffset());
        assertEquals(1, result.getLength());
    }

    @Test
    void blankExpressionIsValid() {
        assertNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed(""));
        assertNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed("   "));
    }

    @Test
    void plainCheckSyntaxBehaviorIsUnchanged() {
        assertNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntax("1 + 2"));
        assertNotNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntax("1 + (2"));
        assertNotNull(JIPipeExpressionParameter.getEvaluatorInstance().checkSyntax("1 + 2)"));
        assertEquals("Unmatched parentheses!",
                JIPipeExpressionParameter.getEvaluatorInstance().checkSyntax("1 + (2").getMessage());
    }
}
