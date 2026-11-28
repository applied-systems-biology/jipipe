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

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Composes the prompt's content blocks from the user's message and the
 * current attachments, in a testable order: the session context link first
 * (a user-invisible resource link to a project-local file, attached when the
 * context changed), then the attachments (protocol-native {@code
 * resource_link} blocks for files and directories, inline text for the
 * rest), then the user's text.
 * <p>
 * There is no standard ACP method that pushes session context: the protocol
 * places for client-supplied information are the {@code session/new}
 * parameters ({@code cwd}, {@code additionalDirectories}, {@code mcpServers}),
 * the prompt's content blocks themselves, and the {@code _meta} extension
 * maps (which agents must opt into). The context therefore travels as a
 * resource link to a file the agent reads itself (the IntelliJ pattern).
 */
public final class AcpPromptComposer {

    private AcpPromptComposer() {
    }

    /**
     * @param text the raw input, may be null
     * @return whether the input is a slash command (the first non-whitespace
     *         character is "/"). Commands travel as-is: no context block, no
     *         attachments - the agent parses the command from the prompt's
     *         first token, and a prefix would break that.
     */
    public static boolean isCommand(String text) {
        if (text == null) {
            return false;
        }
        String stripped = text.stripLeading();
        return stripped.startsWith("/");
    }

    /**
     * Composes the prompt's content blocks. Empty parts are omitted.
     *
     * @param userText    the user's message (may be null or blank when only
     *                    attachments are sent)
     * @param attachments the current attachments (may be null or empty)
     * @return the content blocks (never null)
     */
    public static List<AcpSchema.ContentBlock> toBlocks(String userText,
                                                        List<AcpAttachment> attachments) {
        List<AcpSchema.ContentBlock> blocks = new ArrayList<>();
        if (attachments != null) {
            for (AcpAttachment attachment : attachments) {
                blocks.add(blockOf(attachment));
            }
        }
        if (userText != null && !userText.isBlank()) {
            blocks.add(textBlock(userText.strip()));
        }
        return blocks;
    }

    /**
     * Composes the prompt from the composer's ordered parts: text segments
     * and inline attachment entities, in the order the user wove them into
     * their sentence ("look at [a.png], currently we get y"). Empty text
     * segments are dropped, text is stripped, and the context attachment (if
     * any) rides ahead of everything as a resource link PLUS its file
     * content inline, so an agent that does not resolve links still sees the
     * context (the field repro of 2026-11-27: an agent received the link,
     * searched the disk for the file name instead of reading the URI, and
     * gave up; the context is a few lines, so it travels inline too).
     *
     * @param parts             the ordered parts (each entry a {@code String}
     *                          or an {@code AcpAttachment}); other types are
     *                          ignored
     * @param contextAttachment the session context as a user-invisible
     *                          resource link (a File attachment pointing at
     *                          the context file), or null
     * @return the content blocks (never null)
     */
    public static List<AcpSchema.ContentBlock> toPromptBlocks(List<Object> parts, AcpAttachment contextAttachment) {
        List<AcpSchema.ContentBlock> blocks = new ArrayList<>();
        if (contextAttachment != null) {
            blocks.add(blockOf(contextAttachment));
            String inline = inlineContextText(contextAttachment);
            if (inline != null) {
                blocks.add(textBlock(inline));
            }
        }
        if (parts != null) {
            for (Object part : parts) {
                if (part instanceof AcpAttachment attachment) {
                    blocks.add(blockOf(attachment));
                } else if (part instanceof String text && !text.isBlank()) {
                    blocks.add(textBlock(text.strip()));
                }
            }
        }
        return blocks;
    }

    /**
     * Reads the session context file for the inline copy of the context.
     * Bounded at 8 KiB: the context is a short state summary, and a runaway
     * file must not flood the prompt. A read failure returns null (the link
     * alone rides, the pre-inline behavior).
     *
     * @param attachment the context attachment (a File attachment with the
     *                   path in its detail)
     * @return the inline text, or null
     */
    private static String inlineContextText(AcpAttachment attachment) {
        if (attachment.getDetail() == null || attachment.getDetail().isBlank()) {
            return null;
        }
        try {
            java.nio.file.Path file = java.nio.file.Path.of(attachment.getDetail());
            if (!java.nio.file.Files.isRegularFile(file)) {
                return null;
            }
            String content = java.nio.file.Files.readString(file);
            if (content.length() > 8192) {
                content = content.substring(0, 8192) + "\n(... truncated)";
            }
            if (content.isBlank()) {
                return null;
            }
            return "[Session context (also at " + attachment.getDetail() + ")]\n" + content.strip();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * @param attachment the attachment
     * @return its protocol block: a resource link for path-bearing kinds,
     *         an inline text block for the rest
     */
    private static AcpSchema.ContentBlock blockOf(AcpAttachment attachment) {
        if (isPathBearing(attachment)) {
            return resourceLink(attachment);
        }
        // Inline kinds (Selection, Error, Notification, ...):
        // the payload is content the agent could not look up, so
        // it travels as text.
        StringBuilder inline = new StringBuilder("[").append(attachment.getKind().getLabel())
                .append(": ").append(attachment.getLabel()).append("]");
        if (attachment.getDetail() != null && !attachment.getDetail().isBlank()) {
            inline.append(" (").append(attachment.getDetail()).append(")");
        }
        if (attachment.getPayload() != null && !attachment.getPayload().isBlank()) {
            inline.append("\n").append(attachment.getPayload().strip());
        }
        return textBlock(inline.toString());
    }

    /**
     * The human-readable transcript line of a sent prompt: the user's text
     * plus a note when attachments ride along. The context block is NOT part
     * of the transcript (it is auto-generated noise); the attachments are,
     * so a restored session shows what was sent.
     *
     * @param userText    the user's message, may be null
     * @param attachments the sent attachments, may be null
     * @return the transcript text (never null)
     */
    public static String transcriptText(String userText, List<AcpAttachment> attachments) {
        StringBuilder result = new StringBuilder();
        if (userText != null && !userText.isBlank()) {
            result.append(userText.strip());
        }
        if (attachments != null && !attachments.isEmpty()) {
            if (!result.isEmpty()) {
                result.append("\n");
            }
            result.append("(").append(attachments.size())
                    .append(attachments.size() == 1 ? " attachment: " : " attachments: ")
                    .append(String.join(", ", attachments.stream().map(AcpAttachment::getLabel).toList()))
                    .append(")");
        }
        return result.toString();
    }

    /**
     * @param attachment the attachment
     * @return whether the attachment references a real readable path (files,
     *         directories, and log attachments - the agent follows the
     *         resource link and reads it itself, the IntelliJ pattern)
     */
    private static boolean isPathBearing(AcpAttachment attachment) {
        if (attachment.getKind() == AcpAttachment.Kind.File
                || attachment.getKind() == AcpAttachment.Kind.Directory) {
            return true;
        }
        if (attachment.getKind() != AcpAttachment.Kind.Log
                || attachment.getDetail() == null
                || attachment.getDetail().isBlank()) {
            return false;
        }
        try {
            return java.nio.file.Files.isRegularFile(java.nio.file.Path.of(attachment.getDetail()));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * @param text the text
     * @return a text content block
     */
    private static AcpSchema.TextContent textBlock(String text) {
        return new AcpSchema.TextContent("text", text, null, null);
    }

    /**
     * @param attachment the file or directory attachment
     * @return a protocol-native resource link block (the URI points at the
     *         absolute path)
     */
    private static AcpSchema.ResourceLink resourceLink(AcpAttachment attachment) {
        URI uri = java.nio.file.Path.of(attachment.getDetail()).toUri();
        return new AcpSchema.ResourceLink("resource_link", attachment.getLabel(), uri.toString(),
                attachment.getLabel(), null, null, null, null, null);
    }
}
