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

import java.nio.file.Path;
import java.util.Objects;

/**
 * The source of the project a {@link JIPipeRunJob} executes.
 * <p>
 * Two shapes, both present from the first version so a later remote deployment is a client
 * configuration change rather than a protocol change:
 * <ul>
 *     <li>{@link #forPath(Path)}: the server reads the project directly (shared filesystem)</li>
 *     <li>{@link #forUpload(String)}: the project was uploaded beforehand (see the artifact model)</li>
 * </ul>
 * The server always copies the project into the job directory at submission time, so the
 * client's file is never modified and later edits do not affect an accepted job.
 */
public final class JIPipeRunProjectSource {

    private final JIPipeRunProjectSourceKind kind;
    private final Path path;
    private final String uploadId;

    private JIPipeRunProjectSource(JIPipeRunProjectSourceKind kind, Path path, String uploadId) {
        this.kind = kind;
        this.path = path;
        this.uploadId = uploadId;
    }

    /**
     * @param path absolute or relative project file on the server filesystem
     * @return the source
     */
    public static JIPipeRunProjectSource forPath(Path path) {
        Objects.requireNonNull(path, "path");
        return new JIPipeRunProjectSource(JIPipeRunProjectSourceKind.PATH, path, null);
    }

    /**
     * @param uploadId id of a completed upload session that carries the project
     * @return the source
     */
    public static JIPipeRunProjectSource forUpload(String uploadId) {
        if (uploadId == null || uploadId.isBlank()) {
            throw new IllegalArgumentException("uploadId must not be blank");
        }
        return new JIPipeRunProjectSource(JIPipeRunProjectSourceKind.UPLOAD, null, uploadId);
    }

    public JIPipeRunProjectSourceKind getKind() {
        return kind;
    }

    /**
     * @return the project path for {@link JIPipeRunProjectSourceKind#PATH}, otherwise null
     */
    public Path getPath() {
        return path;
    }

    /**
     * @return the upload id for {@link JIPipeRunProjectSourceKind#UPLOAD}, otherwise null
     */
    public String getUploadId() {
        return uploadId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof JIPipeRunProjectSource that)) {
            return false;
        }
        return kind == that.kind && Objects.equals(path, that.path) && Objects.equals(uploadId, that.uploadId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, path, uploadId);
    }

    @Override
    public String toString() {
        return kind == JIPipeRunProjectSourceKind.PATH ? "path:" + path : "upload:" + uploadId;
    }
}