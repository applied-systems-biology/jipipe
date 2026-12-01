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

package org.hkijena.jipipe.api.history;

import javax.swing.*;
import java.time.LocalDateTime;
import java.util.UUID;

public interface JIPipeHistoryJournalSnapshot {
    LocalDateTime getCreationTime();

    String getName();

    String getDescription();

    Icon getIcon();

    /**
     * Gets the editing context the entry is attributed to: the compartment tab (or the
     * compartments editor's session-scope sentinel) where the action was initiated. The context
     * decides which undo/redo stack walk finds the entry. May be null for entries without an
     * attribution (for example the single-graph entries of a dedicated graph journal); such
     * entries are skipped by every context-scoped undo/redo.
     *
     * @return the context attribution, or null
     */
    UUID getCompartment();

    boolean restore();
}
