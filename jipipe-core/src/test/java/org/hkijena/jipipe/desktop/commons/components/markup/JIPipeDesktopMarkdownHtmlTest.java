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

package org.hkijena.jipipe.desktop.commons.components.markup;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless tests of the shared markdown-to-HTML pipeline
 * ({@link JIPipeDesktopMarkdownHtml}). These assert on pure strings and never
 * touch the JIPipe registry or a display.
 */
class JIPipeDesktopMarkdownHtmlTest {

    @Test
    void toHtmlRendersListAndCode() {
        // Real flexmark shape for "- a\n- b\n\n`code`":
        // "<ul>\n<li>a</li>\n<li>b</li>\n</ul>\n<p><code>code</code></p>\n"
        String html = JIPipeDesktopMarkdownHtml.toHtml("- a\n- b\n\n`code`");
        assertTrue(html.contains("<li>a</li>"));
        assertTrue(html.contains("<li>b</li>"));
        assertTrue(html.contains("<code>code</code>") || html.contains("<p><code>code</code>"));
    }

    @Test
    void themeCssStylesBodyAndPre() {
        String css = JIPipeDesktopMarkdownHtml.themeCss();
        assertTrue(css.contains("body {"));
        assertTrue(css.contains("pre {"));
    }
}
