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

/**
 * Terminal outcome produced by a {@link JIPipeRunJobExecutor}.
 *
 * @param runUuid   the JIPipe run UUID (progress store file name), null if the run never started
 * @param succeeded true when the run completed without error
 * @param failure   human-readable failure reason, null on success
 */
public record JIPipeRunJobOutcome(String runUuid, boolean succeeded, String failure) {

    public static JIPipeRunJobOutcome success(String runUuid) {
        return new JIPipeRunJobOutcome(runUuid, true, null);
    }

    public static JIPipeRunJobOutcome failed(String runUuid, String failure) {
        return new JIPipeRunJobOutcome(runUuid, false, failure);
    }
}