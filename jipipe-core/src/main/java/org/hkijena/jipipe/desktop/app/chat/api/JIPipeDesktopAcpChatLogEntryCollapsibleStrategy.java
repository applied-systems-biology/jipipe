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
 * How a chat log entry's content visibility is handled. The ACP chat renders
 * content inline (the donation branch's {@code Default} strategy was gated
 * behind a detail-expander toggle button that does not exist on master, so
 * here {@code Default} behaves like {@code AlwaysShown}; the value is kept
 * so the entry types read the same as the donated design).
 */
public enum JIPipeDesktopAcpChatLogEntryCollapsibleStrategy {
    /** No content is shown (the entry carries no content). */
    Disabled,
    /** The content is always shown if available. */
    AlwaysShown,
    /**
     * Content is shown inline. On the donation branch this gated the content
     * behind a detail expander; the ACP chat renders it inline (no expander
     * component on master), so this is equivalent to {@link #AlwaysShown}.
     */
    Default
}
