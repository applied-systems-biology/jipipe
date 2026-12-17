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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AutoClosePairSetTest {

    @Test
    void parenthesisAutoClosesAtEndOfText() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertTrue(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "1 + ", 4, '('));
    }

    @Test
    void closerSkipsOverExistingCloser() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertTrue(JIPipeTypingFeelAdapter.shouldSkipOver(pairs, "()", 1, ')'));
        assertFalse(JIPipeTypingFeelAdapter.shouldSkipOver(pairs, "(", 1, ')'));
    }

    @Test
    void quoteNotClosedAfterWordChar() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertFalse(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "abc", 3, '"'));
        assertTrue(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "1 + ", 4, '"'));
    }

    @Test
    void openerNotClosedWhenNextCharIsWordChar() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertFalse(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "(x)", 0, '('));
    }

    @Test
    void openerNotClosedWhenNextCharIsCloser() {
        // Typing ( before an existing ) must not double-close (VS Code next-char rule)
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertFalse(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "f())", 2, '('));
    }

    @Test
    void pairSetsAreLanguageDefined() {
        assertNotNull(JIPipeAutoClosePairSet.forMimeType("text/expression"));
        assertNotNull(JIPipeAutoClosePairSet.forMimeType("text/x-python"));
        assertNotNull(JIPipeAutoClosePairSet.forMimeType("text/x-opencl-src"));
        assertNotNull(JIPipeAutoClosePairSet.forMimeType("text/ijm"));
        // Unknown languages fall back to a plain bracket set (no quotes)
        assertNotNull(JIPipeAutoClosePairSet.forMimeType("text/unknown"));
    }

    @Test
    void selectionWrappingIsSupportedForPairs() {
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertTrue(JIPipeTypingFeelAdapter.wrapsSelection(pairs, '('));
        assertTrue(JIPipeTypingFeelAdapter.wrapsSelection(pairs, '"'));
        assertFalse(JIPipeTypingFeelAdapter.wrapsSelection(pairs, 'x'));
    }

    @Test
    void unbalancedTypingDoesNotAutoClose() {
        // VS Code bracket-balance rule: typing ( inside an unbalanced text
        // still closes; but a closer with no opener never inserts
        var pairs = JIPipeAutoClosePairSet.forMimeType("text/expression");
        assertFalse(JIPipeTypingFeelAdapter.shouldSkipOver(pairs, "abc", 3, ')'));
        assertTrue(JIPipeTypingFeelAdapter.shouldAutoClose(pairs, "", 0, '('));
    }
}
