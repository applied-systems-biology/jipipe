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

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.parser.AbstractParser;
import org.fife.ui.rsyntaxtextarea.parser.DefaultParseResult;
import org.fife.ui.rsyntaxtextarea.parser.DefaultParserNotice;
import org.fife.ui.rsyntaxtextarea.parser.ParseResult;
import org.fife.ui.rsyntaxtextarea.parser.ParserNotice;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionEvaluator;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameter;

import javax.swing.text.Element;

/**
 * Live expression validation for the expression editors (#1124): runs the
 * evaluator's position-aware syntax check and reports one ERROR notice at
 * the offending token, which RSTA renders as a squiggle (and the error strip
 * picks up). Valid or empty expressions produce no notice.
 */
public class JIPipeExpressionParser extends AbstractParser {

    private boolean parsing;

    public JIPipeExpressionParser() {
        super();
    }

    @Override
    public ParseResult parse(RSyntaxDocument doc, String style) {
        DefaultParseResult result = new DefaultParseResult(this);
        if (parsing) {
            // Re-entrancy guard: notice changes trigger document events; never
            // parse again from inside our own parse
            return result;
        }
        parsing = true;
        try {
            String expression;
            try {
                expression = doc.getText(0, doc.getLength());
            } catch (javax.swing.text.BadLocationException e) {
                return result;
            }
            JIPipeExpressionEvaluator.SyntaxCheckResult syntax =
                    JIPipeExpressionParameter.getEvaluatorInstance().checkSyntaxDetailed(expression);
            if (syntax == null) {
                return result;
            }
            int line = lineOfOffset(doc, syntax.getStartOffset());
            DefaultParserNotice notice = new DefaultParserNotice(this, syntax.getMessage(), line,
                    syntax.getStartOffset(), syntax.getLength());
            notice.setLevel(ParserNotice.Level.ERROR);
            result.addNotice(notice);
        } finally {
            parsing = false;
        }
        return result;
    }

    private static int lineOfOffset(RSyntaxDocument doc, int offset) {
        Element root = doc.getDefaultRootElement();
        return root.getElementIndex(Math.max(0, Math.min(offset, doc.getLength() - 1))) + 1;
    }
}
