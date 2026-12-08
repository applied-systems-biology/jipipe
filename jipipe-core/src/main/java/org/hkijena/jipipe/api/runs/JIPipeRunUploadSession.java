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

package org.hkijena.jipipe.api.runs;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * One upload session: a staging area under the server's storage root that a client fills
 * with files (single files or a zip bundle) and then completes, after which the session is
 * referenceable from a {@link JIPipeRunRequest} as a project source or input artifact
 * (spec 5.5). Immutable; the store publishes snapshots like the job store does.
 * <p>
 * Files are addressed by relative name inside the session; the names follow the same rules
 * as input artifact names (validated, no traversal). Zip uploads are unpacked verbatim into
 * this layout - the server does not interpret the content beyond unpacking.
 */
public final class JIPipeRunUploadSession {

    /**
     * Lifecycle: {@code OPEN} accepts files; {@code COMPLETED} is referenceable from run
     * requests and rejects further uploads. Expiry/sweeping is lifecycle work (#1448).
     */
    public enum State {
        OPEN,
        COMPLETED
    }

    /**
     * One stored file: its relative name in the session, its size in bytes, and its sha256
     * (so clients can verify what arrived).
     */
    public record StoredFile(String name, long size, String sha256) {
    }

    private final String id;
    private final State state;
    private final Instant createdAt;
    private final List<StoredFile> files;

    public JIPipeRunUploadSession(String id, State state, Instant createdAt, List<StoredFile> files) {
        this.id = Objects.requireNonNull(id, "id");
        this.state = Objects.requireNonNull(state, "state");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.files = files == null ? List.of() : List.copyOf(files);
    }

    public String getId() {
        return id;
    }

    public State getState() {
        return state;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public List<StoredFile> getFiles() {
        return files;
    }

    public JIPipeRunUploadSession withState(State newState) {
        return new JIPipeRunUploadSession(id, newState, createdAt, files);
    }

    public JIPipeRunUploadSession withFiles(List<StoredFile> newFiles) {
        return new JIPipeRunUploadSession(id, state, createdAt, newFiles);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof JIPipeRunUploadSession that)) {
            return false;
        }
        return Objects.equals(id, that.id) && state == that.state
                && Objects.equals(createdAt, that.createdAt) && Objects.equals(files, that.files);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, state, createdAt, files);
    }

    @Override
    public String toString() {
        return "JIPipeRunUploadSession{" + id + ", " + state + ", " + files.size() + " file(s)}";
    }
}
