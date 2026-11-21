package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The restore ladder's transcript side: writing a session's transcript to a
 * file and building the prompt primers that re-inject it into a fresh session.
 * <p>
 * The ladder itself (which rung to take) is decided by the session manager
 * (task 7): native load when the agent keeps the session and the working
 * directory still exists, otherwise transcript re-injection, otherwise a
 * fresh start. This class supplies the re-injection building blocks. Rung
 * selection is intentionally not here: it needs the live agent's negotiated
 * capabilities, which only the session manager holds.
 */
public final class AcpTranscriptRestore {
    /** The directory under the project root that holds the transcripts. */
    private static final String TRANSCRIPT_DIR = ".jipipe-acp";
    private static final String TRANSCRIPT_SUBDIR = "transcripts";

    /**
     * Cap on the Markdown inlined into an embedded-context resource. The
     * transcript is embedded in the prompt itself, so an unbounded one would
     * consume the agent's context window; this keeps the inline rung bounded.
     * The file-backed fallback rung is not subject to this cap.
     */
    private static final int INLINE_MAX_UNITS = 200_000;

    private AcpTranscriptRestore() {
        // Utility class - no instantiation.
    }

    /**
     * Writes the record's transcript to a Markdown file under
     * {@code <rootDir>/.jipipe-acp/transcripts/<session>.md} and returns the
     * absolute path. Directories are created as needed. The file name is
     * derived from the session id; because a session id may contain characters
     * that are illegal in file names, it is sanitized (see
     * {@link #transcriptFileName}), with a short hash of the raw id appended
     * so distinct ids cannot collide on the same file.
     *
     * @param record  the session record whose transcript to write
     * @param rootDir the directory the transcript is written under, usually
     *                the session's working directory
     * @return the absolute path of the written file
     * @throws java.io.UncheckedIOException if the file cannot be written
     */
    public static Path writeTranscript(AcpSessionRecord record, Path rootDir) {
        String markdown = AcpTranscriptExport.toMarkdown(record, 0);
        Path dir = rootDir.resolve(TRANSCRIPT_DIR).resolve(TRANSCRIPT_SUBDIR);
        Path file = dir.resolve(transcriptFileName(record.getId()));
        try {
            Files.createDirectories(dir);
            Files.writeString(file, markdown, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write the ACP transcript to " + file.toAbsolutePath(), e);
        }
        return file.toAbsolutePath();
    }

    /**
     * Builds a prompt primer that re-injects the record's transcript into the
     * first prompt of a re-opened session.
     * <p>
     * When the agent supports embedded context ({@code embeddedContextSupported}
     * true), the primer prepends a single {@link AcpSchema.Resource} carrying
     * the transcript Markdown inline, addressed by a {@code file:} URI derived
     * from {@code transcriptFile} when that is given, or a synthetic
     * {@code jipipe-acp://transcript/<sessionId>} URI otherwise (the resource
     * must always carry a URI). When the agent does not support embedded
     * context, the primer prepends a {@link AcpSchema.TextContent} that
     * instructs the agent to read the transcript from {@code transcriptFile};
     * a null {@code transcriptFile} on that rung is a programmer error and
     * throws {@link IllegalArgumentException}, because a fresh session with no
     * transcript and no inline context would silently start amnesiac.
     *
     * @param record                  the session being restored
     * @param embeddedContextSupported whether the agent accepts embedded
     *                                 context content blocks
     * @param transcriptFile          the transcript file written by
     *                                 {@link #writeTranscript}; required on the
     *                                 fallback rung, optional on the inline rung
     * @return a primer that prepends the restore context to a prompt's blocks
     * @throws IllegalArgumentException if the fallback rung gets a null file
     */
    public static AcpPromptPrimer primer(AcpSessionRecord record, boolean embeddedContextSupported, Path transcriptFile) {
        if (!embeddedContextSupported && transcriptFile == null) {
            throw new IllegalArgumentException("The fallback primer requires a transcript file");
        }
        if (embeddedContextSupported) {
            String markdown = AcpTranscriptExport.toMarkdown(record, INLINE_MAX_UNITS);
            // The URI must be well-formed: a workspace path with spaces or other
            // URI-unsafe characters is encoded by Path.toUri(), and the synthetic
            // id segment is percent-encoded the same way, so neither can break it.
            String uri = transcriptFile != null
                    ? transcriptFile.toAbsolutePath().toUri().toString()
                    : "jipipe-acp://transcript/" + URLEncoder.encode(
                            record.getId() == null ? "session" : record.getId(), StandardCharsets.UTF_8);
            AcpSchema.Resource resource = new AcpSchema.Resource("resource",
                    new AcpSchema.TextResourceContents(markdown, uri, "text/markdown"), null, null);
            return blocks -> blocks.add(0, resource);
        }
        String path = transcriptFile.toAbsolutePath().toString();
        String instruction = "Read this file; it is the transcript of our previous conversation. "
                + "Treat it as the conversation history up to this point, then continue:\n" + path;
        AcpSchema.TextContent content = new AcpSchema.TextContent("text", instruction, null, null);
        return blocks -> blocks.add(0, content);
    }

    /**
     * Sanitizes a session id into a file name, keeping it stable for the same
     * id. Characters outside {@code [A-Za-z0-9._-]} are replaced with {@code _},
     * and a short hash of the raw id is appended so two distinct ids that
     * sanitize to the same base cannot collide on one file.
     */
    static String transcriptFileName(String sessionId) {
        String raw = sessionId == null ? "session" : sessionId;
        StringBuilder base = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            base.append(ok ? c : '_');
        }
        String hash = Integer.toHexString(raw.hashCode());
        return base + "-" + hash + ".md";
    }
}
