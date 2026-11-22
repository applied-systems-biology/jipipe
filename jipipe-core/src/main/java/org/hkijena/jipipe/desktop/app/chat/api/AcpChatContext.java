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

import org.hkijena.jipipe.api.acp.AcpAttachment;

/**
 * What the user is currently looking at ("chat sees what user sees"): the
 * project, the open editor location, and the current selection. Built by the
 * owning editor UI at prompt time and sent as a leading context block, so
 * the agent knows where the user is without asking.
 *
 * @param projectName         the project's display name, or null
 * @param location            where the user is (editor/compartment), or null
 * @param selectionText       the human-readable selection summary, or null
 * @param selectionAttachment the selection as an attachable item, or null
 *                            (the "Current selection" attach action)
 */
public record AcpChatContext(String projectName,
                             String location,
                             String selectionText,
                             AcpAttachment selectionAttachment) {

    /**
     * @return the context as the prompt's leading block, or null (nothing to
     *         report)
     */
    public String toContextBlock() {
        StringBuilder result = new StringBuilder("[Context]\n");
        boolean any = false;
        if (projectName != null && !projectName.isBlank()) {
            result.append("Project: ").append(projectName).append("\n");
            any = true;
        }
        if (location != null && !location.isBlank()) {
            result.append("Location: ").append(location).append("\n");
            any = true;
        }
        if (selectionText != null && !selectionText.isBlank()) {
            result.append("Selection: ").append(selectionText).append("\n");
            any = true;
        }
        return any ? result.toString().stripTrailing() : null;
    }
}
