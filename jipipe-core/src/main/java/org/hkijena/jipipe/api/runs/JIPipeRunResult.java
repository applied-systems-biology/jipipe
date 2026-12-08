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

import java.util.List;
import java.util.Objects;

/**
 * Terminal outcome of a {@link JIPipeRunJob}: the run UUID (whose progress log lives next to
 * the storage), the collected output artifacts, and, on failure, a reason.
 * <p>
 * A result exists for every terminal state, including {@link JIPipeRunJobState#CANCELED}
 * (with whatever artifacts were produced up to cancellation) so clients always find a
 * consistent record.
 */
public final class JIPipeRunResult {

    private final String runUuid;
    private final List<JIPipeRunOutputArtifact> artifacts;
    private final String failure;

    public JIPipeRunResult(String runUuid, List<JIPipeRunOutputArtifact> artifacts, String failure) {
        this.runUuid = runUuid;
        this.artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        this.failure = failure;
    }

    /**
     * @return the JIPipe run UUID; the progress store file is {@code logs/<runUuid>.ndjson}
     */
    public String getRunUuid() {
        return runUuid;
    }

    public List<JIPipeRunOutputArtifact> getArtifacts() {
        return artifacts;
    }

    /**
     * @return human-readable failure reason, null when the run did not fail
     */
    public String getFailure() {
        return failure;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof JIPipeRunResult that)) {
            return false;
        }
        return Objects.equals(runUuid, that.runUuid)
                && Objects.equals(artifacts, that.artifacts)
                && Objects.equals(failure, that.failure);
    }

    @Override
    public int hashCode() {
        return Objects.hash(runUuid, artifacts, failure);
    }
}