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

/**
 * The editor surface roles (#1124): the role decides the default feature
 * set the factory applies (which features make sense for how the editor is
 * used). Settings can turn the toggle-able features off.
 */
public enum JIPipeDesktopCodeEditorRole {
    /**
     * The small single-line-ish expression fields inside parameter panels:
     * completion, squiggles, typing feel; no folding/ErrorStrip (too large).
     */
    INLINE_EXPRESSION,
    /**
     * Multi-row expression editors (function builder etc.): completion,
     * squiggles, typing feel, error strip.
     */
    EXPRESSION,
    /**
     * Script editors (ImageJ macro, Python, R, ...): typing feel, folding,
     * mark occurrences, whitespace, error strip, keyword completion.
     */
    SCRIPT,
    /**
     * The standalone code editor: everything the script role gets.
     */
    CODE_EDITOR;

    /**
     * @return whether this role hosts the expression language
     */
    public boolean isExpression() {
        return this == INLINE_EXPRESSION || this == EXPRESSION;
    }

    /**
     * @return whether the large-editor chrome (folding, mark occurrences,
     * whitespace display) applies
     */
    public boolean hasLargeEditorChrome() {
        return this == SCRIPT || this == CODE_EDITOR;
    }
}
