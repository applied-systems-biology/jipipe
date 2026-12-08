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

import java.util.Objects;

/**
 * One file produced by a run, described by an opaque id and its relative name inside the
 * run's output directory. The server classifies {@link #getKind()} itself so clients do not
 * parse extensions.
 * <p>
 * Artifact ids are opaque handles; they must not be assumed to be paths. Resolution from id
 * to file happens only inside the server-owned output directory, which is what keeps the
 * model safe under a remote deployment.
 */
public final class JIPipeRunOutputArtifact {

    private final String id;
    private final String name;
    private final String kind;
    private final long size;
    private final String sha256;

    public JIPipeRunOutputArtifact(String id, String name, String kind, long size, String sha256) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.kind = kind == null ? "other" : kind;
        this.size = size;
        this.sha256 = sha256;
    }

    public String getId() {
        return id;
    }

    /**
     * @return path relative to the run's output directory, with {@code /} separators
     */
    public String getName() {
        return name;
    }

    /**
     * @return coarse classification: {@code image}, {@code table}, {@code text}, or {@code other}
     */
    public String getKind() {
        return kind;
    }

    public long getSize() {
        return size;
    }

    public String getSha256() {
        return sha256;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof JIPipeRunOutputArtifact that)) {
            return false;
        }
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }
}