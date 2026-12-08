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
import java.util.List;

/**
 * Persistence of {@link JIPipeRunJob} records.
 * <p>
 * The store is the source of truth for job state across restarts; it does not own progress
 * (that is the per-run NDJSON progress store) and does not own artifacts (those live in the
 * job directory and are discovered from the output tree).
 * <p>
 * Implementations must be safe to call from the manager's threads and must write each record
 * atomically (a crash during a write must never leave a half-written job record).
 */
public interface JIPipeRunJobStore {

    /**
     * Persists a job, adding or replacing the record with the same id.
     */
    void save(JIPipeRunJob job) throws IOException;

    /**
     * @param jobId the job id
     * @return the record, or null if unknown
     */
    JIPipeRunJob load(String jobId) throws IOException;

    /**
     * @return all known jobs, in no particular order; unreadable records are skipped
     */
    List<JIPipeRunJob> loadAll() throws IOException;

    /**
     * Removes a job record and its associated job directory content that the store owns.
     * Missing records are not an error.
     */
    void delete(String jobId) throws IOException;
}