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

package org.hkijena.jipipe.desktop.app.chat.api;

/**
 * How a chat log entry's content is rendered. The ACP chat renders plain-text
 * and Markdown content; there is no interactive (structured-input) content,
 * because ACP prompts are plain text (the old chat's structured-input model
 * does not apply).
 */
public enum JIPipeDesktopAcpChatLogEntryContentType {
    /** No content to render. */
    None,
    /** Plain text content. */
    Text,
    /** Markdown content, rendered through the shared Markdown renderer. */
    Markdown
}
