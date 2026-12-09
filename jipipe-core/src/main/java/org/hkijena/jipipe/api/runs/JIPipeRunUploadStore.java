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

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;

/**
 * Persistence of {@link JIPipeRunUploadSession} records and their staged files.
 * <p>
 * The store owns the session directory layout ({@code <storageRoot>/uploads/<uploadId>/});
 * the run manager reads files from there when materializing a job's project and inputs, so
 * transport and job model agree on the location without sharing code paths. Implementations
 * must reject any name that is not a validated relative name and must keep a rejected upload
 * from leaving partial content behind.
 */
public interface JIPipeRunUploadStore {

    /**
     * Creates a new session in state {@code OPEN} with a server-assigned id.
     */
    JIPipeRunUploadSession create() throws IOException;

    /**
     * Stores one file at its relative name. Files named {@code *.zip} are unpacked verbatim
     * into the session (their entries become the stored files; the archive itself is not
     * kept). Re-uploading a name replaces the previous file.
     *
     * @throws IllegalArgumentException if the name is not a valid relative name, or a zip
     *                                  entry would escape the session directory
     * @throws IllegalStateException    if the session is not {@code OPEN}
     */
    JIPipeRunUploadSession addFile(String uploadId, String name, InputStream content) throws IOException;

    /**
     * Marks the session {@code COMPLETED}, making it referenceable from run requests.
     * Completing a completed session is a no-op that returns the session.
     */
    JIPipeRunUploadSession complete(String uploadId) throws IOException;

    /**
     * @param uploadId the session id
     * @return the session, or empty if unknown
     */
    Optional<JIPipeRunUploadSession> find(String uploadId) throws IOException;

    /**
     * @return all sessions (any state), oldest first
     */
    List<JIPipeRunUploadSession> list() throws IOException;

    /**
     * Removes a session and its staged files. Missing sessions are not an error.
     */
    void delete(String uploadId) throws IOException;
}
