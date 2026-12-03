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

package org.hkijena.jipipe.desktop.commons.components;

/**
 * The display mode of the progress tree panel (work item 1432): how the pinned progress
 * zone combines with the log.
 * <ul>
 * <li>{@link #Combined} (the default): the pinned progress zone shows above the log
 * whenever progress items are active.</li>
 * <li>{@link #ProgressOnly}: while a run is active, only the pinned progress zone is
 * shown; the log returns when the run ends.</li>
 * <li>{@link #LogOnly}: the pinned progress zone is never shown.</li>
 * </ul>
 */
public enum JIPipeProgressDisplayMode {
    Combined,
    ProgressOnly,
    LogOnly
}
