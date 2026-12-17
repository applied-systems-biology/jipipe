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
import org.fife.ui.rsyntaxtextarea.parser.ParserNotice;
import org.junit.jupiter.api.Test;

import javax.swing.text.BadLocationException;

import static org.junit.jupiter.api.Assertions.*;

class ExpressionParserTest {

    private static RSyntaxDocument document(String text) {
        RSyntaxDocument doc = new RSyntaxDocument("text/expression");
        try {
            doc.insertString(0, text, null);
        } catch (BadLocationException e) {
            throw new RuntimeException(e);
        }
        return doc;
    }

    @Test
    void invalidExpressionProducesNoticeAtTokenOffset() {
        JIPipeExpressionParser parser = new JIPipeExpressionParser();
        var result = parser.parse(document("1 + 2)"), "1 + 2)");
        assertEquals(1, result.getNotices().size());
        ParserNotice notice = result.getNotices().get(0);
        assertEquals(5, notice.getOffset());
        assertEquals(1, notice.getLength());
        assertEquals(ParserNotice.Level.ERROR, notice.getLevel());
        assertTrue(notice.getMessage().contains("parenthes"));
    }

    @Test
    void validExpressionProducesNoNotice() {
        JIPipeExpressionParser parser = new JIPipeExpressionParser();
        var result = parser.parse(document("1 + 2"), "1 + 2");
        assertTrue(result.getNotices().isEmpty());
    }

    @Test
    void emptyExpressionProducesNoNotice() {
        JIPipeExpressionParser parser = new JIPipeExpressionParser();
        var result = parser.parse(document(""), "");
        assertTrue(result.getNotices().isEmpty());
    }
}
