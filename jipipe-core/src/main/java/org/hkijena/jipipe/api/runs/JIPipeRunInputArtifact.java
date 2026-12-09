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

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * An immutable input artifact of a {@link JIPipeRunJob}: one file is materialized under
 * {@code <jobDir>/input/<name>} before the project runs.
 * <p>
 * The source is either a {@link #sourcePath() path} on the server filesystem (shared-filesystem
 * deployment) or an {@link #sourceUploadId() uploaded artifact id} (remote deployment). Exactly
 * one of them is set.
 */
public final class JIPipeRunInputArtifact {

    private final String name;
    private final String sourcePath;
    private final String sourceUploadId;
    private final Map<String, String> metadata;

    private JIPipeRunInputArtifact(String name, String sourcePath, String sourceUploadId, Map<String, String> metadata) {
        validateRelativeName(name);
        if ((sourcePath == null) == (sourceUploadId == null)) {
            throw new IllegalArgumentException("Exactly one of sourcePath and sourceUploadId must be set for input '" + name + "'");
        }
        this.name = name;
        this.sourcePath = sourcePath;
        this.sourceUploadId = sourceUploadId;
        this.metadata = metadata == null ? Map.of() : Map.copyOf(new TreeMap<>(metadata));
    }

    /**
     * @param name       relative destination name inside the job's input directory
     * @param sourcePath readable file on the server filesystem
     * @return the input artifact
     */
    public static JIPipeRunInputArtifact fromPath(String name, String sourcePath) {
        Objects.requireNonNull(sourcePath, "sourcePath");
        return new JIPipeRunInputArtifact(name, sourcePath, null, null);
    }

    /**
     * @param name           relative destination name inside the job's input directory
     * @param sourceUploadId id of an uploaded artifact
     * @return the input artifact
     */
    public static JIPipeRunInputArtifact fromUpload(String name, String sourceUploadId) {
        Objects.requireNonNull(sourceUploadId, "sourceUploadId");
        return new JIPipeRunInputArtifact(name, null, sourceUploadId, null);
    }

    /**
     * Validates a relative name inside a server-owned directory (input artifacts and upload
     * files share this contract). Rejects blank names, backslash separators, empty, dot, and
     * dot-dot segments, and absolute paths. Public: the upload store applies the same rules.
     */
    public static void validateRelativeName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Input artifact name must not be blank");
        }
        if (name.contains("\\")) {
            throw new IllegalArgumentException("Input artifact name must use '/' as separator: " + name);
        }
        String[] segments = name.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty()) {
                throw new IllegalArgumentException("Input artifact name must not contain empty path segments: " + name);
            }
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("Input artifact name must not contain '.' or '..' segments: " + name);
            }
        }
        if (name.startsWith("/")) {
            throw new IllegalArgumentException("Input artifact name must be relative: " + name);
        }
    }

    public String getName() {
        return name;
    }

    public String getSourcePath() {
        return sourcePath;
    }

    public String getSourceUploadId() {
        return sourceUploadId;
    }

    public Map<String, String> getMetadata() {
        return metadata;
    }

    public boolean isUploaded() {
        return sourceUploadId != null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof JIPipeRunInputArtifact that)) {
            return false;
        }
        return Objects.equals(name, that.name)
                && Objects.equals(sourcePath, that.sourcePath)
                && Objects.equals(sourceUploadId, that.sourceUploadId)
                && Objects.equals(metadata, that.metadata);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, sourcePath, sourceUploadId, metadata);
    }
}