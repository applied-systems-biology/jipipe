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
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The prompt composition contract: context first, then the attachments
 * (resource links for paths, inline text for the rest), then the user's
 * text; commands travel as-is.
 */
class AcpPromptComposerTest {

    @Test
    void slashCommandsAreDetected() {
        assertTrue(AcpPromptComposer.isCommand("/think"));
        assertTrue(AcpPromptComposer.isCommand("  /help"));
        assertFalse(AcpPromptComposer.isCommand("analyze /data/file.png"));
        assertFalse(AcpPromptComposer.isCommand(""));
        assertFalse(AcpPromptComposer.isCommand(null));
    }

    @Test
    void contextComesFirstThenText() {
        List<AcpSchema.ContentBlock> blocks = AcpPromptComposer.toBlocks("What is here?", List.of(),
                "[Context]\nProject: demo\nLocation: Compartments editor");
        assertEquals(2, blocks.size());
        AcpSchema.TextContent first = assertInstanceOf(AcpSchema.TextContent.class, blocks.get(0));
        assertEquals("[Context]\nProject: demo\nLocation: Compartments editor", first.text());
        AcpSchema.TextContent second = assertInstanceOf(AcpSchema.TextContent.class, blocks.get(1));
        assertEquals("What is here?", second.text());
    }

    @Test
    void fileAttachmentsBecomeResourceLinks() {
        List<AcpSchema.ContentBlock> blocks = AcpPromptComposer.toBlocks("Analyze",
                List.of(AcpAttachment.file(Path.of("/data/image.png")),
                        AcpAttachment.directory(Path.of("/data/run"))), null);
        assertEquals(3, blocks.size());
        AcpSchema.ResourceLink link = assertInstanceOf(AcpSchema.ResourceLink.class, blocks.get(0));
        assertEquals("image.png", link.name());
        assertEquals(Path.of("/data/image.png").toUri().toString(), link.uri());
        AcpSchema.ResourceLink dirLink = assertInstanceOf(AcpSchema.ResourceLink.class, blocks.get(1));
        assertEquals("run", dirLink.name());
        AcpSchema.TextContent text = assertInstanceOf(AcpSchema.TextContent.class, blocks.get(2));
        assertEquals("Analyze", text.text());
    }

    @Test
    void inlineAttachmentsTravelAsText() {
        List<AcpSchema.ContentBlock> blocks = AcpPromptComposer.toBlocks(null,
                List.of(AcpAttachment.of(AcpAttachment.Kind.Selection, "Current selection", null,
                        "Threshold\nSplit channels")), null);
        assertEquals(1, blocks.size());
        AcpSchema.TextContent text = assertInstanceOf(AcpSchema.TextContent.class, blocks.get(0));
        assertEquals("[Selection: Current selection]\nThreshold\nSplit channels", text.text());
    }

    @Test
    void attachmentOnlyPromptHasNoUserTextBlock() {
        List<AcpSchema.ContentBlock> blocks = AcpPromptComposer.toBlocks("",
                List.of(AcpAttachment.file(Path.of("/data/a.png"))), null);
        assertEquals(1, blocks.size());
        assertInstanceOf(AcpSchema.ResourceLink.class, blocks.get(0));
    }

    @Test
    void transcriptCarriesUserTextAndAttachmentNoteButNoContext() {
        String line = AcpPromptComposer.transcriptText("Analyze this",
                List.of(AcpAttachment.file(Path.of("/data/a.png")),
                        AcpAttachment.file(Path.of("/data/b.png"))));
        assertEquals("Analyze this\n(2 attachments: a.png, b.png)", line);
        assertEquals("Solo", AcpPromptComposer.transcriptText("Solo", List.of()));
    }
}
