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
import org.junit.jupiter.api.io.TempDir;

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
    void inlineAttachmentsTravelAsText(@TempDir java.nio.file.Path tempDir) throws Exception {
        // A log WITH a real file path is a resource link (the agent reads
        // the NDJSON itself); a log without one falls back to inline text.
        java.nio.file.Path logFile = java.nio.file.Files.writeString(
                tempDir.resolve("run.ndjson"), "{}\n");
        List<AcpSchema.ContentBlock> blocks = AcpPromptComposer.toBlocks(null,
                List.of(AcpAttachment.of(AcpAttachment.Kind.Log, "Run log", logFile.toString(), null),
                        AcpAttachment.of(AcpAttachment.Kind.Log, "Detached log", null, "line one")),
                null);
        assertEquals(2, blocks.size());
        AcpSchema.ResourceLink link = assertInstanceOf(AcpSchema.ResourceLink.class, blocks.get(0));
        assertEquals(logFile.toUri().toString(), link.uri());
        AcpSchema.TextContent text = assertInstanceOf(AcpSchema.TextContent.class, blocks.get(1));
        assertTrue(text.text().startsWith("[Log: Detached log]"));

        List<AcpSchema.ContentBlock> selection = AcpPromptComposer.toBlocks(null,
                List.of(AcpAttachment.of(AcpAttachment.Kind.Selection, "Current selection", null,
                        "Threshold\nSplit channels")), null);
        assertEquals(1, selection.size());
        AcpSchema.TextContent selText = assertInstanceOf(AcpSchema.TextContent.class, selection.get(0));
        assertEquals("[Selection: Current selection]\nThreshold\nSplit channels", selText.text());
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

    @Test
    void promptBlocksKeepThePartsOrderAndDropBlankText() {
        List<AcpSchema.ContentBlock> mixed = AcpPromptComposer.toPromptBlocks(List.of(
                "  look at ", AcpAttachment.file(Path.of("/data/a.png")),
                " and tell me the size ", AcpAttachment.file(Path.of("/data/b.png")), "  "), null);
        assertEquals(4, mixed.size());
        AcpSchema.TextContent head = assertInstanceOf(AcpSchema.TextContent.class, mixed.get(0));
        assertEquals("look at", head.text().strip());
        AcpSchema.ResourceLink first = assertInstanceOf(AcpSchema.ResourceLink.class, mixed.get(1));
        assertEquals(Path.of("/data/a.png").toUri().toString(), first.uri());
        AcpSchema.TextContent middle = assertInstanceOf(AcpSchema.TextContent.class, mixed.get(2));
        assertEquals("and tell me the size", middle.text().strip());
        AcpSchema.ResourceLink second = assertInstanceOf(AcpSchema.ResourceLink.class, mixed.get(3));
        assertEquals(Path.of("/data/b.png").toUri().toString(), second.uri());
    }

    @Test
    void promptBlocksPrependTheContextBlock() {
        List<AcpSchema.ContentBlock> blocks = AcpPromptComposer.toPromptBlocks(
                List.of("Analyze this"),
                "[Context]\nProject: demo");
        assertEquals(2, blocks.size());
        AcpSchema.TextContent context = assertInstanceOf(AcpSchema.TextContent.class, blocks.get(0));
        assertTrue(context.text().startsWith("[Context]"));
        AcpSchema.TextContent body = assertInstanceOf(AcpSchema.TextContent.class, blocks.get(1));
        assertEquals("Analyze this", body.text());
    }

    @Test
    void promptBlocksIgnoreForeignPartTypesAndBlankSegments() {
        List<AcpSchema.ContentBlock> blocks = AcpPromptComposer.toPromptBlocks(
                java.util.List.of("   ", 42, "hello"), null);
        assertEquals(1, blocks.size());
        AcpSchema.TextContent text = assertInstanceOf(AcpSchema.TextContent.class, blocks.get(0));
        assertEquals("hello", text.text());
    }

    @Test
    void attachmentOnlyPromptBlocksCarryJustTheAttachment() {
        List<AcpSchema.ContentBlock> blocks = AcpPromptComposer.toPromptBlocks(
                List.of(AcpAttachment.directory(Path.of("/data/runs"))), null);
        assertEquals(1, blocks.size());
        AcpSchema.ResourceLink link = assertInstanceOf(AcpSchema.ResourceLink.class, blocks.get(0));
        assertEquals(Path.of("/data/runs").toUri().toString(), link.uri());
    }

    @Test
    void resourceLinkPartsSuppressTheContextBlock(@TempDir java.nio.file.Path tempDir) throws Exception {
        // The IntelliJ pattern: a prompt that carries a resource link is its
        // own context (the agent reads the file itself), so the caller
        // suppresses the auto-generated [Context] block.
        java.nio.file.Path logFile = java.nio.file.Files.writeString(
                tempDir.resolve("run.ndjson"), "{}\n");
        assertTrue(AcpPromptComposer.hasResourceLink(
                List.of("look at ", AcpAttachment.file(Path.of("/data/a.png")))));
        assertTrue(AcpPromptComposer.hasResourceLink(
                List.of(AcpAttachment.directory(Path.of("/data/runs")))));
        assertTrue(AcpPromptComposer.hasResourceLink(
                List.of(AcpAttachment.of(AcpAttachment.Kind.Log, "Run log", logFile.toString(), null))));
        assertFalse(AcpPromptComposer.hasResourceLink(
                List.of(AcpAttachment.of(AcpAttachment.Kind.Selection, "2 Nodes", null, "A\nB"))));
        assertFalse(AcpPromptComposer.hasResourceLink(List.of("plain text")));
        assertFalse(AcpPromptComposer.hasResourceLink(List.of()));
        assertFalse(AcpPromptComposer.hasResourceLink(null));
    }
}
