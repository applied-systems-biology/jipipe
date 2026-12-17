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

import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

import javax.swing.text.BadLocationException;

/**
 * VS Code-style typing feel for the RSTA editors (#1124): auto-close of the
 * language's pairs (with the VS Code preconditions), skip-over of a closer
 * that is already under the caret, selection wrapping, and the enter action
 * that splits a brace pair into the three-line block. The decision logic is
 * pure and unit-tested; this adapter only wires it into the editor.
 * <p>
 * Not implemented on purpose (per the port spec): pair-aware backspace,
 * multi-caret, electric-character reindent (the indent engine of RSTA
 * covers the common case for the brace languages).
 */
public class JIPipeTypingFeelAdapter {

    private JIPipeTypingFeelAdapter() {
    }

    /**
     * VS Code auto-close preconditions for typing an opener at the given
     * offset of the text:
     * <ul>
     * <li>next-character rule: do not close when the next character is a
     * word character or a closer (an opener right before a word or before an
     * existing closer would be nonsense),</li>
     * <li>quote rule: do not close a quote directly after a word character
     * (an apostrophe inside a word is not a string),</li>
     * <li>the typed character must be an opener of the language.</li>
     * </ul>
     *
     * @param pairs  the language's pair set
     * @param text   the editor text
     * @param offset the caret offset (the typed character lands here)
     * @param typed  the typed character
     * @return whether the closer should be inserted after the opener
     */
    public static boolean shouldAutoClose(JIPipeAutoClosePairSet pairs, String text, int offset, char typed) {
        JIPipeAutoClosePairSet.Pair pair = pairs.pairForOpener(typed);
        if (pair == null) {
            return false;
        }
        boolean isQuote = pair.opener() == pair.closer();
        char next = charAt(text, offset);
        if (isQuote) {
            // Quote rule: no quote directly after a word character
            char previous = charAt(text, offset - 1);
            if (Character.isLetterOrDigit(previous) || previous == '_') {
                return false;
            }
            // And never inside an existing unterminated quote of the same kind
            long count = text.chars().filter(c -> c == typed).count();
            if (count % 2 == 1) {
                return false;
            }
        }
        // Next-character rule
        if (Character.isLetterOrDigit(next) || next == '_' || next == typed) {
            return false;
        }
        return pairs.pairForCloser(next) == null || next != pair.closer();
    }

    /**
     * Skip-over: typing a closer when the character under the caret is that
     * same closer moves over it instead of inserting a duplicate.
     */
    public static boolean shouldSkipOver(JIPipeAutoClosePairSet pairs, String text, int offset, char typed) {
        JIPipeAutoClosePairSet.Pair pair = pairs.pairForCloser(typed);
        if (pair == null) {
            return false;
        }
        return charAt(text, offset) == typed;
    }

    /**
     * Selection wrapping: typing any pair opener with a selection wraps the
     * selection into the pair.
     */
    public static boolean wrapsSelection(JIPipeAutoClosePairSet pairs, char typed) {
        return pairs.pairForOpener(typed) != null;
    }

    /**
     * The enter action inside a brace pair: replace
     * {@code opener|closer} with opener, newline, (indented) newline, closer.
     *
     * @return the replacement text for the pair (opener + newlines + closer),
     * or null when the caret is not directly between an opener and its closer
     */
    public static String enterBetweenPair(JIPipeAutoClosePairSet pairs, String text, int offset, String indent, String nextIndent) {
        if (offset <= 0 || offset >= text.length()) {
            return null;
        }
        char before = text.charAt(offset - 1);
        char after = text.charAt(offset);
        for (JIPipeAutoClosePairSet.Pair pair : pairs.getPairs()) {
            if (pair.opener() == before && pair.closer() == after && pair.opener() != pair.closer()) {
                return "" + pair.opener() + "\n" + nextIndent + "\n" + indent + pair.closer();
            }
        }
        return null;
    }

    private static char charAt(String text, int offset) {
        if (offset < 0 || offset >= text.length()) {
            return '\0';
        }
        return text.charAt(offset);
    }

    /**
     * Installs the typing feel on the editor: auto-close, skip-over,
     * selection wrapping and the enter action, all guarded by the
     * precondition logic above.
     *
     * @param area   the editor
     * @param pairs  the language's pair set
     */
    public static void install(RSyntaxTextArea area, JIPipeAutoClosePairSet pairs) {
        // Auto-close and skip-over ride the key typing pipeline; the replace-selection
        // variant covers selection wrapping.
        area.addKeyListener(new java.awt.event.KeyAdapter() {
            @Override
            public void keyTyped(java.awt.event.KeyEvent e) {
                char typed = e.getKeyChar();
                if (typed == '\n' || Character.isISOControl(typed)) {
                    if (typed == '\n') {
                        handleEnter(area, pairs);
                    }
                    return;
                }
                try {
                    String text = area.getDocument().getText(0, area.getDocument().getLength());
                    int caret = area.getCaretPosition();
                    if (area.getSelectedText() != null && !area.getSelectedText().isEmpty()) {
                        if (wrapsSelection(pairs, typed)) {
                            wrapSelection(area, pairs, typed);
                            e.consume();
                        }
                        return;
                    }
                    if (shouldSkipOver(pairs, text, caret, typed)) {
                        area.setCaretPosition(caret + 1);
                        e.consume();
                        return;
                    }
                    if (shouldAutoClose(pairs, text, caret, typed)) {
                        JIPipeAutoClosePairSet.Pair pair = pairs.pairForOpener(typed);
                        area.getDocument().insertString(caret + 1, "" + pair.closer(), null);
                        // no consume: the opener itself is inserted by the editor
                    }
                } catch (BadLocationException ignored) {
                    // Out of range during fast typing: let the editor behave normally
                }
            }
        });
    }

    private static void handleEnter(RSyntaxTextArea area, JIPipeAutoClosePairSet pairs) {
        try {
            String text = area.getDocument().getText(0, area.getDocument().getLength());
            int caret = area.getCaretPosition();
            int lineStart = text.lastIndexOf('\n', Math.max(0, caret - 1)) + 1;
            String indent = text.substring(lineStart, Math.min(caret, text.length()));
            String replacement = enterBetweenPair(pairs, text, caret, indent, indent + "    ");
            if (replacement != null) {
                area.getDocument().remove(caret, 1);
                area.getDocument().insertString(caret, replacement, null);
                // Put the caret on the empty middle line, after its indent
                area.setCaretPosition(caret + 1 + indent.length() + 4);
            }
        } catch (BadLocationException ignored) {
            // Out of range: let the editor behave normally
        }
    }

    private static void wrapSelection(RSyntaxTextArea area, JIPipeAutoClosePairSet pairs, char typed) throws BadLocationException {
        JIPipeAutoClosePairSet.Pair pair = pairs.pairForOpener(typed);
        int start = Math.min(area.getSelectionStart(), area.getSelectionEnd());
        int end = Math.max(area.getSelectionStart(), area.getSelectionEnd());
        area.getDocument().insertString(end, "" + pair.closer(), null);
        area.getDocument().insertString(start, "" + pair.opener(), null);
        area.select(start + 1, end + 1);
    }
}
