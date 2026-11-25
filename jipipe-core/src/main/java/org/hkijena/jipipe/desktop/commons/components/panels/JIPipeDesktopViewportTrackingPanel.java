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

import org.jdesktop.swingx.JXPanel;
import org.jdesktop.swingx.ScrollableSizeHint;

import javax.swing.JScrollPane;

/**
 * A panel that tracks its enclosing {@link JScrollPane} viewport's width:
 * the scroll content for pages whose width must follow the pane (the same
 * contract {@link JIPipeDesktopFormPanel}'s content panel uses).
 * <p>
 * A plain panel as the scroll view does NOT track the viewport: the viewport
 * keeps the view at {@code max(preferred width, viewport width)}, and the
 * preferred width of a page with wrapping text areas is dominated by their
 * self-referential widths (a line-wrapping {@link javax.swing.JTextArea}
 * reports its CURRENT width as its preferred width, which is one layout pass
 * stale). The view therefore grew with the pane and never shrank back - the
 * AI store page's agents search row was the visible symptom.
 */
public class JIPipeDesktopViewportTrackingPanel extends JXPanel {

    /**
     * Creates the panel: the width hint FIT makes the view as wide as the
     * viewport (shrinking and growing with it), the height hint NONE keeps
     * vertical scrolling driven by the content's preferred height.
     */
    public JIPipeDesktopViewportTrackingPanel() {
        setScrollableWidthHint(ScrollableSizeHint.FIT);
        setScrollableHeightHint(ScrollableSizeHint.NONE);
    }
}
