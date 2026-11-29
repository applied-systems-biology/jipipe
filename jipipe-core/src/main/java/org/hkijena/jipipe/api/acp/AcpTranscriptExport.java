package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Renders a session's normalized transcript to Markdown, for the
 * transcript-re-injection rung of the restore ladder: when the agent cannot
 * load the session natively, JIPipe writes the transcript to a file and primes
 * a fresh session with it, so the conversation's continuity survives.
 * <p>
 * This is a pure, stateless renderer: it reads the {@link AcpSessionRecord}
 * and produces a string. It has no I/O and no dependency on the ACP SDK.
 * <p>
 * The class serves two audiences that must not interfere: {@link #toMarkdown}
 * renders the RESTORE PRIMER (a compact agent-facing document, pinned by
 * {@code AcpTranscriptRestoreTest}), while {@link #toUserMarkdown} renders the
 * USER-FACING EXPORT document (the chat toolbar's export action). The two
 * renderers are separate methods; changing one must never change the other.
 */
public final class AcpTranscriptExport {
    /** The line separating the head and tail of a truncated export. */
    public static final String TRUNCATION_MARKER = "--- transcript truncated ---";

    /**
     * The version of the user-facing JSON export document. Bump when the
     * envelope changes shape.
     */
    private static final int EXPORT_FORMAT_VERSION = 1;

    /**
     * The mapper of the JSON export. A plain {@link ObjectMapper}, the same
     * style the {@code ai-sessions} project part uses for the transcript
     * types: the global {@code JsonUtils} mapper disables property
     * auto-detection, which would serialize the annotation-free parts of
     * {@link AcpTranscriptEntry} to an empty object and drop the transcript.
     */
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    /** The maximum length of a file name slug derived from the title. */
    private static final int MAX_SLUG_LENGTH = 60;

    private AcpTranscriptExport() {
        // Utility class - no instantiation.
    }

    /**
     * Renders the record's transcript to Markdown. Each entry becomes its own
     * block, separated by a blank line, so the Markdown renders with distinct
     * paragraphs. Entries with no text to show are skipped (a blank transcript
     * renders to an empty string).
     * <p>
     * When the rendered Markdown exceeds {@code maxBytes}, the middle is
     * dropped and the first half is kept with the last half around the
     * {@link #TRUNCATION_MARKER} line. The limit is measured in UTF-16
     * characters (Java {@code String.length()}), not bytes, despite the name:
     * the brief's signature is kept, and a byte count would require encoding
     * and would mislead about what is measured.
     *
     * @param record   the session record whose transcript to render
     * @param maxBytes the maximum length of the returned Markdown, measured
     *                 in UTF-16 characters (not bytes); a value of zero or
     *                 less disables truncation
     * @return the Markdown, never null
     */
    public static String toMarkdown(AcpSessionRecord record, int maxBytes) {
        StringBuilder full = new StringBuilder();
        if (record != null) {
            for (AcpTranscriptEntry entry : record.getTranscript()) {
                String block = renderEntry(entry);
                if (block == null) {
                    continue;
                }
                if (full.length() > 0) {
                    full.append("\n\n");
                }
                full.append(block);
            }
        }
        String md = full.toString();
        if (maxBytes <= 0 || md.length() <= maxBytes) {
            return md;
        }
        int keep = (maxBytes - TRUNCATION_MARKER.length()) / 2;
        if (keep < 0) {
            keep = 0;
        }
        return md.substring(0, keep) + "\n" + TRUNCATION_MARKER + "\n" + md.substring(md.length() - keep);
    }

    /**
     * Renders one entry to a Markdown block, or null when the entry carries
     * nothing to show.
     */
    private static String renderEntry(AcpTranscriptEntry entry) {
        if (entry == null || entry.type() == null) {
            return null;
        }
        String text = entry.text();
        boolean hasText = text != null && !text.isBlank();
        switch (entry.type()) {
            case USER_MESSAGE:
                return hasText ? "**User:** " + text : null;
            case AGENT_MESSAGE:
                return hasText ? "**Agent:** " + text : null;
            case AGENT_THOUGHT:
                return hasText ? "**Agent (thinking):** " + text : null;
            case TOOL_CALL:
            case TOOL_CALL_UPDATE:
                if (!hasText) {
                    return null;
                }
                String name = entry.toolName() == null ? "?" : entry.toolName();
                String status = entry.toolCallStatus() == null ? "" : entry.toolCallStatus();
                String toolHeader = status.isEmpty() ? "**Tool " + name + ":**" : "**Tool " + name + " (" + status + "):**";
                return toolHeader + " " + text;
            case MCP_CALL:
                if (!hasText) {
                    return null;
                }
                String mcpName = entry.toolName() == null ? "?" : entry.toolName();
                return "**MCP " + mcpName + ":** " + text;
            case PLAN:
                return hasText ? "**Plan:** " + text : null;
            case NOTICE:
                return hasText ? "**Notice:** " + text : null;
            case USAGE:
                return renderUsage(entry);
            default:
                // COMPACTION and any future type: no dedicated renderer yet.
                return null;
        }
    }

    /**
     * Renders a USAGE entry compactly. A usage entry carries no prose, only
     * the context-window numbers and the running cost; render those when
     * present and skip the entry when it has none of them.
     */
    private static String renderUsage(AcpTranscriptEntry entry) {
        String used = entry.usageUsed();
        String size = entry.usageSize();
        String costAmount = entry.costAmount();
        String costCurrency = entry.costCurrency();
        boolean anyUsage = notBlank(used) || notBlank(size);
        boolean anyCost = notBlank(costAmount) && notBlank(costCurrency);
        if (!anyUsage && !anyCost) {
            return null;
        }
        StringBuilder sb = new StringBuilder("_(");
        boolean appended = false;
        if (anyUsage) {
            sb.append("usage: ");
            sb.append(used == null ? "?" : used).append('/').append(size == null ? "?" : size);
            appended = true;
        }
        if (anyCost) {
            if (appended) {
                sb.append(", ");
            }
            sb.append("cost: ").append(costAmount).append(' ').append(costCurrency);
        }
        sb.append(")_");
        return sb.toString();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /**
     * Renders the record's transcript to the USER-FACING Markdown export: a
     * document with a title header (session id, agent config, working
     * directory, timestamps), the conversation as headed paragraphs, and a
     * trailing usage footer.
     * <p>
     * Unlike {@link #toMarkdown} (the restore primer), consecutive streamed
     * chunks that share a message id are merged into one paragraph, so a
     * token-streamed message reads as the sentence it was, not as one block
     * per chunk. Tool calls stay one line per entry; plans collect into a
     * {@code ### Plan} block with one bullet per entry; the latest usage
     * entry becomes the trailing footer line. Blank entries are pruned.
     * <p>
     * The layout is measured in characters, never in pixels; the document
     * carries no hardcoded text widths.
     *
     * @param record the session record whose transcript to render
     * @return the Markdown document, never null (a null record renders to an
     *         empty string, a blank transcript to a header-only document)
     */
    public static String toUserMarkdown(AcpSessionRecord record) {
        if (record == null) {
            return "";
        }
        List<String> blocks = new ArrayList<>();
        blocks.add(userDocumentHeader(record));
        blocks.addAll(userBodyBlocks(record.getTranscript()));
        String usageFooter = lastUsageFooter(record.getTranscript());
        if (usageFooter != null) {
            blocks.add(usageFooter);
        }
        return String.join("\n\n", blocks);
    }

    /**
     * Builds the export document's header block: the session title as a
     * top-level heading over a bullet list of the session's metadata.
     */
    private static String userDocumentHeader(AcpSessionRecord record) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(notBlank(record.getTitle()) ? record.getTitle().strip() : "Session").append('\n');
        sb.append('\n');
        if (notBlank(record.getId())) {
            sb.append("- Session: ").append(record.getId()).append('\n');
        }
        if (notBlank(record.getLaunchConfigId())) {
            sb.append("- Agent config: ").append(record.getLaunchConfigId()).append('\n');
        }
        if (notBlank(record.getCwd())) {
            sb.append("- Working directory: ").append(record.getCwd()).append('\n');
        }
        sb.append("- Created: ").append(formatTimestamp(record.getCreatedAtEpochMs())).append('\n');
        sb.append("- Updated: ").append(formatTimestamp(record.getUpdatedAtEpochMs()));
        return sb.toString();
    }

    /**
     * @return the epoch millisecond value as a readable local timestamp
     */
    private static String formatTimestamp(long epochMs) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }

    /**
     * Walks the transcript in order and renders the document's body blocks.
     * Chunk-typed entries ({@code USER_MESSAGE}, {@code AGENT_MESSAGE},
     * {@code AGENT_THOUGHT}) that are adjacent and share a non-null message
     * id merge into one headed paragraph (the same merge the chat log
     * applies while streaming); tool calls render one line per entry; plans
     * collect into one {@code ### Plan} block per consecutive run; notices
     * render as block quotes. Compaction entries and anything without a
     * renderer are skipped.
     *
     * @return the non-empty body blocks, in order
     */
    private static List<String> userBodyBlocks(List<AcpTranscriptEntry> transcript) {
        List<String> blocks = new ArrayList<>();
        int count = transcript == null ? 0 : transcript.size();
        int index = 0;
        while (index < count) {
            AcpTranscriptEntry entry = transcript.get(index);
            if (entry == null || entry.type() == null) {
                index++;
                continue;
            }
            switch (entry.type()) {
                case USER_MESSAGE:
                case AGENT_MESSAGE:
                case AGENT_THOUGHT: {
                    StringBuilder text = new StringBuilder();
                    if (entry.text() != null) {
                        text.append(entry.text());
                    }
                    // The streaming merge: subsequent chunks of the same
                    // type sharing the same NON-NULL message id continue
                    // the paragraph (a null message id never merges,
                    // exactly like the chat log's live merge).
                    int runEnd = index + 1;
                    if (entry.messageId() != null) {
                        while (runEnd < count) {
                            AcpTranscriptEntry chunk = transcript.get(runEnd);
                            if (chunk == null || chunk.type() != entry.type()
                                    || !entry.messageId().equals(chunk.messageId())) {
                                break;
                            }
                            if (chunk.text() != null) {
                                text.append(chunk.text());
                            }
                            runEnd++;
                        }
                    }
                    index = runEnd;
                    if (!text.toString().isBlank()) {
                        blocks.add(chunkBlockHeader(entry.type()) + "\n\n" + text);
                    }
                    break;
                }
                case TOOL_CALL:
                case TOOL_CALL_UPDATE:
                case MCP_CALL: {
                    String line = toolCallLine(entry);
                    if (line != null) {
                        blocks.add(line);
                    }
                    index++;
                    break;
                }
                case PLAN: {
                    List<String> lines = new ArrayList<>();
                    int runEnd = index;
                    while (runEnd < count && transcript.get(runEnd) != null
                            && transcript.get(runEnd).type() == AcpTranscriptEntryType.PLAN) {
                        String text = transcript.get(runEnd).text();
                        if (notBlank(text)) {
                            // One bullet per entry; continuation lines keep
                            // the bullet's indentation.
                            lines.add("- " + text.strip().replace("\n", "\n  "));
                        }
                        runEnd++;
                    }
                    index = runEnd;
                    if (!lines.isEmpty()) {
                        blocks.add("### Plan\n\n" + String.join("\n", lines));
                    }
                    break;
                }
                case NOTICE: {
                    if (notBlank(entry.text())) {
                        blocks.add("> " + entry.text().strip().replace("\n", "\n> "));
                    }
                    index++;
                    break;
                }
                default:
                    // COMPACTION and any future type: no dedicated renderer.
                    index++;
                    break;
            }
        }
        return blocks;
    }

    /**
     * @return the heading of a merged chunk block
     */
    private static String chunkBlockHeader(AcpTranscriptEntryType type) {
        return switch (type) {
            case USER_MESSAGE -> "### User";
            case AGENT_MESSAGE -> "### Agent";
            case AGENT_THOUGHT -> "### Agent (thinking)";
            default -> "### Agent";
        };
    }

    /**
     * Renders one tool-call entry as a single Markdown bullet line
     * {@code - (<status>) <toolName>: <text>} (parts dropped when absent).
     * An entry with neither a tool name nor text renders to null.
     */
    private static String toolCallLine(AcpTranscriptEntry entry) {
        boolean hasText = notBlank(entry.text());
        boolean hasName = notBlank(entry.toolName());
        if (!hasText && !hasName) {
            return null;
        }
        StringBuilder sb = new StringBuilder("- ");
        if (notBlank(entry.toolCallStatus())) {
            sb.append('(').append(entry.toolCallStatus()).append(") ");
        }
        sb.append(hasName ? entry.toolName() : "?");
        if (hasText) {
            sb.append(": ").append(entry.text());
        }
        return sb.toString();
    }

    /**
     * @return the usage footer line of the LAST usable usage entry of the
     *         transcript (usage updates are state, not rows: the document
     *         carries the latest numbers once), or null when the transcript
     *         holds no usage at all
     */
    private static String lastUsageFooter(List<AcpTranscriptEntry> transcript) {
        AcpTranscriptEntry last = null;
        if (transcript != null) {
            for (AcpTranscriptEntry entry : transcript) {
                if (entry != null && entry.type() == AcpTranscriptEntryType.USAGE && hasUsageContent(entry)) {
                    last = entry;
                }
            }
        }
        return last == null ? null : usageFooter(last);
    }

    /**
     * @return whether the usage entry carries any number to show
     */
    private static boolean hasUsageContent(AcpTranscriptEntry entry) {
        return notBlank(entry.usageUsed()) || notBlank(entry.usageSize())
                || (notBlank(entry.costAmount()) && notBlank(entry.costCurrency()));
    }

    /**
     * Renders a usage entry as the trailing footer line
     * {@code _usage: used / size (cost)_}, with the cost part (and the whole
     * line) dropped when absent.
     */
    private static String usageFooter(AcpTranscriptEntry entry) {
        boolean anyUsage = notBlank(entry.usageUsed()) || notBlank(entry.usageSize());
        boolean anyCost = notBlank(entry.costAmount()) && notBlank(entry.costCurrency());
        if (!anyUsage && !anyCost) {
            return null;
        }
        StringBuilder sb = new StringBuilder("_usage: ");
        if (anyUsage) {
            sb.append(notBlank(entry.usageUsed()) ? entry.usageUsed() : "?")
                    .append(" / ")
                    .append(notBlank(entry.usageSize()) ? entry.usageSize() : "?");
        }
        if (anyCost) {
            if (anyUsage) {
                sb.append(' ');
            }
            sb.append('(').append(entry.costAmount()).append(' ').append(entry.costCurrency()).append(')');
        }
        sb.append('_');
        return sb.toString();
    }

    /**
     * Serializes the record to the user-facing JSON export document:
     * {@code {formatVersion, exportedAt, session:{...}, transcript:[...]}}.
     * The transcript entries serialize exactly like the project's
     * {@code ai-sessions} part (a plain Jackson mapper, so the document
     * round-trips through the same stack that reads the records back).
     *
     * @param record the session record to export
     * @return the JSON document, pretty-printed
     * @throws JsonProcessingException when serialization fails
     */
    public static String toJson(AcpSessionRecord record) throws JsonProcessingException {
        ObjectNode root = JSON_MAPPER.createObjectNode();
        root.put("formatVersion", EXPORT_FORMAT_VERSION);
        root.put("exportedAt", Instant.now().toString());
        ObjectNode session = root.putObject("session");
        if (record != null) {
            session.put("id", record.getId());
            session.put("title", record.getTitle());
            session.put("launchConfigId", record.getLaunchConfigId());
            session.put("agentSideSessionId", record.getAgentSideSessionId());
            session.put("cwd", record.getCwd());
            session.put("createdAtEpochMs", record.getCreatedAtEpochMs());
            session.put("updatedAtEpochMs", record.getUpdatedAtEpochMs());
            root.set("transcript", JSON_MAPPER.valueToTree(record.getTranscript()));
        } else {
            root.putArray("transcript");
        }
        return JSON_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
    }

    /**
     * Suggests an export file name for the record:
     * {@code <title-slug>-<yyyyMMdd-HHmm>.<extension>}. The slug is the
     * title lowercased with every non-alphanumeric run collapsed to one
     * dash, trimmed to 60 characters; a title without a usable slug falls
     * back to {@code session-<id>}. The stamp is the session's last-update
     * time (deterministic per session state, so re-exporting the same state
     * suggests the same name).
     *
     * @param record    the session record to name
     * @param extension the file extension, without the leading dot
     * @return the suggested file name
     */
    public static String suggestFileName(AcpSessionRecord record, String extension) {
        String slug = slugify(record == null ? null : record.getTitle());
        if (slug.isEmpty()) {
            String idSlug = slugify(record == null ? null : record.getId());
            slug = idSlug.isEmpty() ? "session" : "session-" + idSlug;
        }
        long stampMs = record == null ? System.currentTimeMillis() : record.getUpdatedAtEpochMs();
        String stamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(stampMs), ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        StringBuilder sb = new StringBuilder(slug).append('-').append(stamp);
        if (notBlank(extension)) {
            sb.append('.').append(extension.strip());
        }
        return sb.toString();
    }

    /**
     * Slugifies a text for use in a file name: lowercased, every run of
     * non-alphanumeric characters becomes one dash, trimmed to 60
     * characters and stripped of leading and trailing dashes.
     */
    private static String slugify(String text) {
        if (text == null) {
            return "";
        }
        String slug = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        if (slug.length() > MAX_SLUG_LENGTH) {
            slug = slug.substring(0, MAX_SLUG_LENGTH);
        }
        return slug.replaceAll("^-+", "").replaceAll("-+$", "");
    }
}
