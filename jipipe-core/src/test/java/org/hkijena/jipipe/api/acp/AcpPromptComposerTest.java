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

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The prompt composition contract: context first, then attachments, then
 * the user's text; empty parts are omitted.
 */
class AcpPromptComposerTest {

    @Test
    void plainTextPassesThroughUnchanged() {
        assertEquals("Hello agent", AcpPromptComposer.compose("Hello agent", List.of(), null));
    }

    @Test
    void contextComesFirstThenText() {
        String prompt = AcpPromptComposer.compose("What is here?", List.of(),
                "[Context]\nProject: demo\nLocation: Compartments editor");
        assertEquals("""
                [Context]
                Project: demo
                Location: Compartments editor

                What is here?""", prompt);
    }

    @Test
    void attachmentsListPathAndInlinePayload() {
        List<AcpAttachment> attachments = List.of(
                AcpAttachment.file(Path.of("/data/image.png")),
                AcpAttachment.of(AcpAttachment.Kind.Selection, "Current selection", null,
                        "Threshold\nSplit channels"));
        String prompt = AcpPromptComposer.compose("Analyze", attachments, null);
        assertTrue(prompt.startsWith("[Attachments]\n"), "attachments lead when there is no context");
        assertTrue(prompt.contains("- File: image.png (/data/image.png)\n"));
        assertTrue(prompt.contains("- Directory: ") == false, "the file must not be tagged Directory");
        assertTrue(prompt.contains("- Selection: Current selection\n"), "inline attachments carry no detail");
        assertTrue(prompt.contains("    Threshold\n    Split channels\n"),
                "the payload is indented under its header");
        assertTrue(prompt.endsWith("\n\nAnalyze"), "the user text comes last");
    }

    @Test
    void attachmentOnlyPromptHasNoUserText() {
        String prompt = AcpPromptComposer.compose("", List.of(AcpAttachment.directory(Path.of("/data/run"))), null);
        assertEquals("[Attachments]\n- Directory: run (/data/run)", prompt);
    }

    @Test
    void nullPartsAreOmitted() {
        String prompt = AcpPromptComposer.compose(null, null, null);
        assertEquals("", prompt);
        assertFalse(prompt.contains("[Attachments]"));
    }
}
