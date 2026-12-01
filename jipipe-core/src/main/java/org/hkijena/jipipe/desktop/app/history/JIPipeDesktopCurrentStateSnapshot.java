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

package org.hkijena.jipipe.desktop.app.history;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;

import javax.swing.*;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A snapshot that indicates the current state. It is used inside UI classes.
 */
public class JIPipeDesktopCurrentStateSnapshot implements JIPipeHistoryJournalSnapshot {
    @Override
    public LocalDateTime getCreationTime() {
        return LocalDateTime.now();
    }

    @Override
    public String getName() {
        return "Current state";
    }

    @Override
    public String getDescription() {
        return "The current state of the pipeline";
    }

    @Override
    public Icon getIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/help-info.png");
    }

    @Override
    public UUID getCompartment() {
        // The marker has no journal entry behind it and no context attribution
        return null;
    }

    @Override
    public boolean restore() {
        return false;
    }
}
