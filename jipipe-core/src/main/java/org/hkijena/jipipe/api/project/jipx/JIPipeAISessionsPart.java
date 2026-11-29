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

package org.hkijena.jipipe.api.project.jipx;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The {@code ai-sessions} part of a JIPX container: the project's AI
 * session records ({@link AcpSessionRecord}) as a JSON array document.
 * <p>
 * The part is a container-level part, not a slice of the monolith: the
 * legacy project JSON has no {@code ai-sessions} field, so it cannot be
 * derived by {@link JIPipeProjectParts#sliceParts} and must be read and
 * written as a standalone part. It is emitted only when the project holds
 * at least one session (an empty list is the same as no part), so a
 * project without AI sessions keeps the v1 part set byte-for-byte.
 * <p>
 * <b>Own mapper:</b> unlike the other parts (which slice the global
 * {@link org.hkijena.jipipe.utils.json.JsonUtils} monolith), this part
 * serializes its own type graph through a plain {@link ObjectMapper}. The
 * global mapper disables property auto-detection
 * ({@code PropertyAccessor.ALL -> NONE}), which would serialize the
 * annotation-free {@link org.hkijena.jipipe.api.acp.AcpTranscriptEntry}
 * record to an empty object and drop every transcript. A plain mapper
 * detects the record's canonical constructor and the record's explicit
 * Jackson annotations, and reproduces the round-trip the ACP tests already
 * pin.
 */
public final class JIPipeAISessionsPart {

    /**
     * The part key of the AI sessions part, as registered in the manifest
     * parts table. This is the LEGACY single-file key: current writers emit
     * one part per session instead (keys {@link #SESSION_KEY_PREFIX} + the
     * sanitized record id), and the reader keeps tolerating this key for
     * containers written before the split.
     */
    public static final String PART_KEY = "ai-sessions";

    /**
     * The prefix of a per-session part key. A frozen string literal (the
     * key is persisted in manifests): do not derive it from other
     * constants, or a rename would silently change every saved container.
     */
    public static final String SESSION_KEY_PREFIX = "ai-sessions:";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JIPipeAISessionsPart() {
    }

    /**
     * Sanitizes a record id into a file-safe name: every character outside
     * {@code [A-Za-z0-9._-]} becomes an underscore, and a null or blank id
     * falls back to {@code session} (production ids are UUIDs, so this only
     * ever fires for malformed records).
     *
     * @param recordId the record id, may be null or blank
     * @return the sanitized id, never null or blank
     */
    public static String sanitizedId(String recordId) {
        if (recordId == null || recordId.isBlank()) {
            return "session";
        }
        StringBuilder sb = new StringBuilder(recordId.length());
        for (int i = 0; i < recordId.length(); i++) {
            char c = recordId.charAt(i);
            boolean safe = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            sb.append(safe ? c : '_');
        }
        return sb.toString();
    }

    /**
     * The manifest parts-table key of one session's part:
     * {@link #SESSION_KEY_PREFIX} + the sanitized record id.
     *
     * @param recordId the record id
     * @return the per-session part key
     */
    public static String sessionPartKey(String recordId) {
        return SESSION_KEY_PREFIX + sanitizedId(recordId);
    }

    /**
     * The default container entry path of one session's part file:
     * {@code project/ai-sessions/<sanitized id>.json}.
     *
     * @param recordId the record id
     * @return the per-session part path
     */
    public static String sessionPartPath(String recordId) {
        return "project/ai-sessions/" + sanitizedId(recordId) + ".json";
    }

    /**
     * Extracts the record id part of a manifest parts-table key.
     *
     * @param partKey the parts-table key, may be null
     * @return the sanitized record id the key carries, or null when the key
     *         is not a per-session key (including the exact legacy key
     *         {@link #PART_KEY}, which is the single-file part)
     */
    public static String recordIdFromSessionKey(String partKey) {
        if (partKey == null || !partKey.startsWith(SESSION_KEY_PREFIX)) {
            return null;
        }
        return partKey.substring(SESSION_KEY_PREFIX.length());
    }

    /**
     * Serializes the session records to the part document (a JSON array).
     * A {@code null} list is written as an empty array.
     *
     * @param sessions the records to persist, may be null
     * @return the part document bytes
     */
    public static byte[] write(List<AcpSessionRecord> sessions) {
        List<AcpSessionRecord> safe = sessions == null ? new ArrayList<>() : sessions;
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(safe);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Serializes ONE session record to its part document (a JSON object).
     * This is the per-session write path: one file per record, written by
     * {@code JIPipeLocalProjectWorkspace}.
     *
     * @param record the record to persist
     * @return the part document bytes
     */
    public static byte[] writeRecord(AcpSessionRecord record) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(record);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Parses ONE session record from its part document. Malformed input is
     * corruption: the caller (the reader) turns the exception into the
     * user-facing container-corruption error.
     *
     * @param bytes the part document bytes
     * @return the record
     * @throws UncheckedIOException when the document cannot be read as one record
     */
    public static AcpSessionRecord readRecord(byte[] bytes) {
        try {
            return MAPPER.readValue(bytes, AcpSessionRecord.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Parses ONE session record from an already-parsed part document. The
     * reader path uses this to avoid re-serializing the parsed node back to
     * bytes.
     *
     * @param node the part document tree
     * @return the record
     * @throws UncheckedIOException when the document cannot be read as one record
     */
    public static AcpSessionRecord readRecordFromNode(JsonNode node) {
        try {
            return MAPPER.treeToValue(node, AcpSessionRecord.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Reads the session records from a part document. {@code null} and
     * empty input read as an empty list (a container without the part, or
     * with an empty part, holds no sessions).
     *
     * @param bytes the part document bytes, may be null or empty
     * @return the session records, never null
     */
    public static List<AcpSessionRecord> read(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return new ArrayList<>();
        }
        try {
            return readFromNode(MAPPER.readTree(bytes));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Reads the session records from an already-parsed part document
     * (a JSON array). The reader path uses this to avoid re-serializing
     * the parsed node back to bytes. A {@code null} or {@code null}-JSON
     * node reads as an empty list.
     *
     * @param node the part document tree, may be null
     * @return the session records, never null
     */
    static List<AcpSessionRecord> readFromNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return new ArrayList<>();
        }
        try {
            List<AcpSessionRecord> records = MAPPER.readerForListOf(AcpSessionRecord.class).readValue(node);
            return records == null ? new ArrayList<>() : records;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
