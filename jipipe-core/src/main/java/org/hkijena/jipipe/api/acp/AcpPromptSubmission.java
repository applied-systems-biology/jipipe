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

import com.agentclientprotocol.sdk.spec.AcpSchema;

import java.util.List;

/**
 * One prompt to send: the protocol-native content blocks (text, resource
 * links for attached files and directories, inline attachment payloads) and
 * the human-readable transcript line they are recorded as.
 *
 * @param blocks         the prompt's content blocks (never null)
 * @param transcriptText the line recorded in the session transcript (never
 *                       null)
 */
public record AcpPromptSubmission(List<AcpSchema.ContentBlock> blocks, String transcriptText) {

    public AcpPromptSubmission {
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        transcriptText = transcriptText == null ? "" : transcriptText;
    }
}
