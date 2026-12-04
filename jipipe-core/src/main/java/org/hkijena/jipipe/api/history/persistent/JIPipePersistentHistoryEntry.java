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

package org.hkijena.jipipe.api.history.persistent;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * One snapshot entry of the persistent document history (wave D, #1419). The id is a fresh
 * UUID string, generated at append time and stable across reopen (the container manifest is
 * the source of truth). The entry is serialized to the manifest as
 * {@code {"id", "timestamp" (ISO-8601 string), "label", "description", "tree"}} (see
 * {@link JIPipePersistentHistory#getManifestDocument()}).
 * <p>
 * The entry references the snapshot's content by its tree hash; the materialized object
 * bytes live in the owning {@link JIPipePersistentHistory} (in memory) and in the
 * container's {@code history/} slot (on disk).
 * <p>
 * Immutable.
 */
public final class JIPipePersistentHistoryEntry {

    private final String id;
    private final LocalDateTime timestamp;
    private final String label;
    private final String description;
    private final String treeHash;

    public JIPipePersistentHistoryEntry(String id, LocalDateTime timestamp, String label, String description, String treeHash) {
        this.id = Objects.requireNonNull(id, "id");
        this.timestamp = Objects.requireNonNull(timestamp, "timestamp");
        this.label = label;
        this.description = description;
        this.treeHash = Objects.requireNonNull(treeHash, "treeHash");
    }

    /**
     * The entry's unique id (UUID string).
     */
    public String getId() {
        return id;
    }

    /**
     * The point in time the snapshot was taken.
     */
    public LocalDateTime getTimestamp() {
        return timestamp;
    }

    /**
     * The human-readable label (e.g. "Saved", "Manual snapshot", or the pre-restore label).
     */
    public String getLabel() {
        return label;
    }

    /**
     * The human-readable description (e.g. the file name for saves).
     */
    public String getDescription() {
        return description;
    }

    /**
     * The SHA-256 hex of the snapshot's tree document (path to object hash).
     */
    public String getTreeHash() {
        return treeHash;
    }

    @Override
    public String toString() {
        return "JIPipePersistentHistoryEntry{id=" + id + ", label=" + label + ", tree=" + treeHash + "}";
    }
}
