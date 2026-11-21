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

package org.hkijena.jipipe.desktop.app.chat.content;

import org.hkijena.jipipe.desktop.commons.theme.JIPipeDesktopModernThemeStyle;
import org.hkijena.jipipe.plugins.parameters.library.markup.MarkdownText;
import org.hkijena.jipipe.utils.ColorUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import java.awt.*;

/**
 * Renders a chat log entry's Markdown content (the shared master
 * {@link MarkdownText} renderer, styled to the current theme). Extracted from
 * the donated {@code JIPipeDesktopChatLogMarkdownContentUI}.
 * <p>
 * The font sizes in the stylesheet come from the theme style
 * ({@code getFontSizeNormal}/{@code getFontSizeLarge}/{@code getFontSizeHuge})
 * and the colors from the current style, so nothing is hardcoded.
 */
public class JIPipeDesktopAcpMarkdownContentUI extends JTextPane {
    public JIPipeDesktopAcpMarkdownContentUI(String text) {
        setBorder(null);
        setMargin(new Insets(0, 0, 0, 0));
        setEditable(false);
        setOpaque(false);
        getCaret().setVisible(false);

        JIPipeDesktopModernThemeStyle style = ThemeUtils.getCurrentStyle();

        HTMLEditorKit kit = new HTMLEditorKit();
        StyleSheet css = kit.getStyleSheet();
        css.addRule("body { font-family: \"Dialog\"; font-size: " + style.getFontSizeNormal() + "pt; color: "
                + ColorUtils.colorToHexString(style.getTextForeground()) + "; margin: 0; padding: 0; }");
        css.addRule("p { margin-top: 0; margin-bottom: 0; }");
        css.addRule("p + p { margin-top: 8px; }");
        css.addRule("pre { background-color: " + ColorUtils.colorToHexString(style.getSelectionBackground())
                + "; border: 3px " + ColorUtils.colorToHexString(style.getBorderColor()) + " solid; }");
        css.addRule("code { background-color: " + ColorUtils.colorToHexString(style.getFormBackground())
                + "; border: none; }");
        css.addRule("pre code { background-color: " + ColorUtils.colorToHexString(style.getSelectionBackground()) + "; }");
        css.addRule("h1 { padding-top: 5px; font-weight: bolder; font-size: " + style.getFontSizeHuge() + "pt }");
        css.addRule("h2 { padding-top: 20px; font-size: " + style.getFontSizeLarge() + "pt }");
        css.addRule("h3 { padding-top: 20px; font-size: " + style.getFontSizeLarge() + "pt }");
        css.addRule("h4 { padding-top: 20px; font-size: " + style.getFontSizeNormal() + "pt }");
        css.addRule("h5 { padding-top: 20px; font-size: " + style.getFontSizeNormal() + "pt }");
        css.addRule("th { border-bottom: 1px solid " + ColorUtils.colorToHexString(style.getBorderColor()) + "; }");
        css.addRule("a { color: " + ColorUtils.colorToHexString(style.getTextLink()) + "; }");

        setEditorKit(kit);
        setContentType("text/html");
        addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                if (e.getURL() != null) {
                    UIUtils.desktopOpenURL(e.getURL().toString(), true);
                }
            }
        });

        setText(text == null ? "" : new MarkdownText(text).getRenderedHTML());
    }
}
