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

package org.hkijena.jipipe.desktop.commons.components.panels;

import javax.swing.JPanel;

/**
 * The responsive card grid (the card toolkit's container). This skeleton
 * holds the view modes the cards render in; the layout manager and the grid
 * API are built in Task 3 of the card toolkit plan
 * (docs/superpowers/plans/2026-11-23-card-toolkit.md).
 */
public class JIPipeDesktopCardGrid extends JPanel {

    /**
     * The grid's view modes. The hosting section sets the default: CARD
     * renders the cards as a responsive grid (actions below the body), LIST
     * renders one row per card (actions flowing right). A CARD grid collapses
     * to LIST when too narrow for two columns (the grid's layout decides).
     */
    public enum Mode {
        CARD, LIST
    }
}
