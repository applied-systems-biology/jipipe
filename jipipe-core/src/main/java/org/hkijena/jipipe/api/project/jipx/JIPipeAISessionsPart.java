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
     * parts table.
     */
    public static final String PART_KEY = "ai-sessions";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JIPipeAISessionsPart() {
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
