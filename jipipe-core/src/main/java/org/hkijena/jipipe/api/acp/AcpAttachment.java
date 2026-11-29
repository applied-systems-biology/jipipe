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

import java.nio.file.Path;
import java.util.Objects;

/**
 * One item attached to an AI chat prompt: a file, a directory, the current
 * selection, a log, an error, or a notification. The attachment tells the
 * agent where to look (paths) or carries the payload directly (selections,
 * log excerpts), so the agent needs fewer turns to find the information.
 * <p>
 * Attachments are prompts-only: they are serialized into the next prompt's
 * text (the ACP prompt is text) and are not stored in the transcript.
 */
public final class AcpAttachment {

    /**
     * The kind of the attachment: drives the chip's icon and the serialized
     * block's header.
     */
    public enum Kind {
        File("File"),
        Directory("Directory"),
        Selection("Selection"),
        Log("Log"),
        Error("Error"),
        Notification("Notification"),
        Text("Note");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        /**
         * @return the display label of the kind
         */
        public String getLabel() {
            return label;
        }
    }

    private final Kind kind;
    private final String label;
    private final String detail;
    private final String payload;

    /**
     * Creates an attachment. For files and directories, {@code label} is the
     * file name and {@code detail} the absolute path; the payload stays
     * empty (the agent reads the path itself). For inline kinds, the payload
     * carries the content the agent could not look up.
     *
     * @param kind    the kind (never null)
     * @param label   the display label (never null)
     * @param detail  the secondary line (path, run id, ...), may be null
     * @param payload the inline content, may be null
     */
    public AcpAttachment(Kind kind, String label, String detail, String payload) {
        this.kind = Objects.requireNonNull(kind);
        this.label = Objects.requireNonNull(label);
        this.detail = detail;
        this.payload = payload;
    }

    /**
     * @param path the file path
     * @return a file attachment
     */
    public static AcpAttachment file(Path path) {
        Path absolute = path.toAbsolutePath();
        return new AcpAttachment(Kind.File, absolute.getFileName().toString(), absolute.toString(), null);
    }

    /**
     * @param path the directory path
     * @return a directory attachment
     */
    public static AcpAttachment directory(Path path) {
        Path absolute = path.toAbsolutePath();
        return new AcpAttachment(Kind.Directory, absolute.getFileName().toString(), absolute.toString(), null);
    }

    /**
     * @param kind    the inline kind (Selection, Log, Error, Notification, Text)
     * @param label   the display label
     * @param detail  the secondary line, may be null
     * @param payload the content the agent could not look up itself
     * @return an inline attachment
     */
    public static AcpAttachment of(Kind kind, String label, String detail, String payload) {
        return new AcpAttachment(kind, label, detail, payload);
    }

    /**
     * @return the kind (never null)
     */
    public Kind getKind() {
        return kind;
    }

    /**
     * @return the display label (never null)
     */
    public String getLabel() {
        return label;
    }

    /**
     * @return the secondary line (path, run id, ...), or null
     */
    public String getDetail() {
        return detail;
    }

    /**
     * @return the inline content, or null
     */
    public String getPayload() {
        return payload;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AcpAttachment that)) {
            return false;
        }
        return kind == that.kind && label.equals(that.label)
                && Objects.equals(detail, that.detail)
                && Objects.equals(payload, that.payload);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, label, detail, payload);
    }

    @Override
    public String toString() {
        return kind.getLabel() + ": " + label;
    }
}
