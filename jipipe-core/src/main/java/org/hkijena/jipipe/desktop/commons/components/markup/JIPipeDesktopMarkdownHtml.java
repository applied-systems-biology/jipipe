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

import com.vladsch.flexmark.ext.autolink.AutolinkExtension;
import com.vladsch.flexmark.ext.tables.TablesExtension;
import com.vladsch.flexmark.ext.toc.TocExtension;
import com.vladsch.flexmark.html.HtmlRenderer;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.ast.Node;
import com.vladsch.flexmark.util.data.MutableDataHolder;
import com.vladsch.flexmark.util.data.MutableDataSet;
import org.hkijena.jipipe.desktop.commons.theme.JIPipeDesktopModernThemeStyle;
import org.hkijena.jipipe.utils.ColorUtils;
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.JTextPane;
import javax.swing.text.html.HTMLEditorKit;
import java.util.Arrays;
import java.util.List;

/**
 * Shared markdown-to-HTML pipeline.
 * <p>
 * This is the single source for the flexmark options, the themed CSS rules,
 * and the themed text pane that {@link JIPipeDesktopMarkdownReader} and the
 * chat transcript renderers build on. The parsing and CSS methods are
 * headless: they only read the current theme style, so they can be used and
 * tested without a display or a JIPipe instance.
 */
public class JIPipeDesktopMarkdownHtml {

    /**
     * The flexmark options shared by all markdown rendering in the desktop UI:
     * Tables, Autolink, and Toc extensions.
     */
    public static final MutableDataHolder OPTIONS = new MutableDataSet()
            .set(Parser.EXTENSIONS, Arrays.asList(TablesExtension.create(), AutolinkExtension.create(), TocExtension.create()));

    private JIPipeDesktopMarkdownHtml() {
    }

    /**
     * Renders markdown as HTML using {@link #OPTIONS}.
     *
     * @param markdown the markdown source
     * @return the rendered HTML fragment (no surrounding document)
     */
    public static String toHtml(String markdown) {
        Parser parser = Parser.builder(OPTIONS).build();
        Node document = parser.parse(markdown);
        HtmlRenderer renderer = HtmlRenderer.builder(OPTIONS).build();
        return renderer.render(document);
    }

    /**
     * @return the default CSS rules of the current theme style, as one string
     */
    public static String themeCss() {
        StringBuilder css = new StringBuilder();
        for (String rule : cssRules()) {
            css.append(rule).append(" ");
        }
        return css.toString();
    }

    /**
     * The default CSS rules of the current theme style, one rule per entry.
     * These are the exact rules the markdown reader applied to its content
     * pane, moved here so all renderers share them.
     *
     * @return the CSS rules, in order
     */
    public static List<String> cssRules() {
        JIPipeDesktopModernThemeStyle style = ThemeUtils.getCurrentStyle();
        return List.of(
                "body { font-family: \"Dialog\"; font-size: " + style.getFontSizeNormal() + "pt; color: " + ColorUtils.colorToHexString(style.getTextForeground()) + "; }",
                "pre { background-color: " + ColorUtils.colorToHexString(style.getSelectionBackground()) + "; border: 3px " + ColorUtils.colorToHexString(style.getBorderColor()) + " solid; }",
                "code { background-color: " + ColorUtils.colorToHexString(style.getFormBackground()) + "; border: none; }",
                "h1 { padding-top: 5px; font-weight bolder; font-size: " + style.getFontSizeHuge() + "pt }",
                "h2 { padding-top: 20px; font-size: " + style.getFontSizeLarge() + "pt }",
                "h3 { padding-top: 20px; font-size: " + style.getFontSizeLarge() + "pt }",
                "h4 { padding-top: 20px; font-size: " + style.getFontSizeNormal() + "pt }",
                "h5 { padding-top: 20px; font-size: " + style.getFontSizeNormal() + "pt }",
                "th { border-bottom: 1px solid " + ColorUtils.colorToHexString(style.getBorderColor()) + "; }",
                "a { color: " + ColorUtils.colorToHexString(style.getTextLink()) + "; }",
                ".toc-list { list-style: none; }"
        );
    }

    /**
     * Creates a non-editable text pane for rendering HTML with the themed
     * stylesheet: the rules of {@link #cssRules()} are added to the pane's
     * {@code HTMLEditorKit} stylesheet one by one (the same rules
     * {@link #themeCss()} concatenates into one string, for callers that set
     * the CSS in the document itself).
     * <p>
     * The pane is meant to be embedded in a parent that owns its sizing (it
     * has no toolbar and no scroll pane) and its background is transparent,
     * so the parent's background shows through.
     *
     * @return the themed HTML text pane
     */
    public static JTextPane createThemedPane() {
        JTextPane pane = new JTextPane();
        pane.setEditable(false);
        pane.setOpaque(false);

        HTMLEditorKit kit = new HTMLEditorKit();
        for (String rule : cssRules()) {
            kit.getStyleSheet().addRule(rule);
        }
        pane.setEditorKit(kit);
        pane.setContentType("text/html");
        return pane;
    }
}
