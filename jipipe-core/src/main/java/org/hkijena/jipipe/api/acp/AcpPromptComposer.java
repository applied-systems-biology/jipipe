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

package org.hkijena.jipipe.api.acp;

import java.util.List;

/**
 * Composes the final prompt text from the user's message, the current
 * attachments, and the context block ("chat sees what user sees"). Pure
 * string composition, so the ordering contract is testable: context first,
 * then attachments, then the user's text.
 */
public final class AcpPromptComposer {

    private AcpPromptComposer() {
    }

    /**
     * Composes the prompt. Empty parts are omitted; a prompt that has only
     * the user text is returned unchanged.
     *
     * @param userText     the user's message (may be null or blank when only
     *                     attachments are sent)
     * @param attachments  the current attachments (may be null or empty)
     * @param contextBlock the pre-formatted context block, or null/blank
     * @return the prompt text (never null)
     */
    public static String compose(String userText, List<AcpAttachment> attachments, String contextBlock) {
        StringBuilder result = new StringBuilder();
        if (contextBlock != null && !contextBlock.isBlank()) {
            result.append(contextBlock.strip()).append("\n\n");
        }
        if (attachments != null && !attachments.isEmpty()) {
            result.append("[Attachments]\n");
            for (AcpAttachment attachment : attachments) {
                result.append("- ").append(attachment.getKind().getLabel()).append(": ")
                        .append(attachment.getLabel());
                if (attachment.getDetail() != null && !attachment.getDetail().isBlank()) {
                    result.append(" (").append(attachment.getDetail()).append(")");
                }
                result.append("\n");
                if (attachment.getPayload() != null && !attachment.getPayload().isBlank()) {
                    // The inline content the agent could not look up: indented
                    // under its header line.
                    for (String line : attachment.getPayload().strip().split("\n", -1)) {
                        result.append("    ").append(line).append("\n");
                    }
                }
            }
            result.append("\n");
        }
        if (userText != null && !userText.isBlank()) {
            result.append(userText.strip());
        }
        return result.toString().stripTrailing();
    }
}
