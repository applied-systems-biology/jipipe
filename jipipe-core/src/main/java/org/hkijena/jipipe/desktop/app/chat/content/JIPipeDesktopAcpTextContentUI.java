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

import javax.swing.*;

/**
 * Renders a chat log entry's plain-text content. Extracted from the donated
 * {@code JIPipeDesktopChatLogTextContentUI}.
 */
public class JIPipeDesktopAcpTextContentUI extends JTextPane {
    public JIPipeDesktopAcpTextContentUI(String text) {
        setBorder(null);
        setEditable(false);
        setOpaque(false);
        getCaret().setVisible(false);
        setText(text == null ? "" : text);
    }
}
