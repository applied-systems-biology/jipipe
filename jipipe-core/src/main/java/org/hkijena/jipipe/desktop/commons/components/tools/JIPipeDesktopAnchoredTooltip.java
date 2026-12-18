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

package org.hkijena.jipipe.desktop.commons.components.tools;

import javax.swing.JComponent;
import javax.swing.JToolTip;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * Shows the tooltip of a control as its own native window anchored below the
 * control (#1124 user report: the toolbar tooltips appeared far above the
 * hovered control).
 * <p>
 * The standard {@link ToolTipManager} clamps every tooltip into the "usable"
 * screen area that it computes from {@link Toolkit#getScreenInsets}. On
 * multi-monitor Linux setups (the app runs via XWayland) the compositor
 * reports a desktop-global work area that AWT applies to each monitor, which
 * invents a phantom inset of hundreds of pixels on the larger monitor: the
 * tooltip is then pulled far up instead of appearing at the control. No
 * placement callback ({@code getToolTipLocation}) or popup type can escape
 * that clamp, so this class bypasses the tool tip manager entirely: the tip
 * is shown in a plain window whose position is clamped against the screen
 * bounds only (never against the screen insets).
 * <p>
 * Install with {@link #install(JComponent)} after the tooltip text is set
 * (and again after changing it): the install takes over the text and
 * disables the native tooltip management for the control. Installing again
 * is safe and picks up the current text. Must be used on the EDT.
 */
public class JIPipeDesktopAnchoredTooltip {

    private static final String INSTALL_KEY = "jipipe.anchored-tooltip";
    private static final int GAP = 4;

    private final JComponent control;
    private final Timer showTimer;
    private String text;
    private Window tipWindow;

    /**
     * Takes over the tooltip of the control: the tooltip is shown below the
     * control and the native tool tip manager no longer manages the control.
     *
     * @param control the control whose tooltip is anchored below it
     */
    public static void install(JComponent control) {
        if (control.getClientProperty(INSTALL_KEY) instanceof JIPipeDesktopAnchoredTooltip anchoredTooltip) {
            anchoredTooltip.takeOverText();
            return;
        }
        new JIPipeDesktopAnchoredTooltip(control);
    }

    /**
     * @param control the control
     * @return the text the anchored tooltip shows for the control, or null
     * if the control is not installed
     */
    public static String tooltipTextOf(JComponent control) {
        if (control.getClientProperty(INSTALL_KEY) instanceof JIPipeDesktopAnchoredTooltip anchoredTooltip) {
            return anchoredTooltip.text;
        }
        return null;
    }

    private JIPipeDesktopAnchoredTooltip(JComponent control) {
        this.control = control;
        this.showTimer = new Timer(ToolTipManager.sharedInstance().getInitialDelay(), e -> showTip());
        this.showTimer.setRepeats(false);
        control.putClientProperty(INSTALL_KEY, this);
        takeOverText();
        control.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent event) {
                if (text != null) {
                    showTimer.restart();
                }
            }

            @Override
            public void mouseExited(MouseEvent event) {
                showTimer.stop();
                hideTip();
            }
        });
        control.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !control.isShowing()) {
                showTimer.stop();
                hideTip();
            }
        });
    }

    private void takeOverText() {
        text = control.getToolTipText();
        if (text != null) {
            // Also unregisters the control from the tool tip manager
            control.setToolTipText(null);
        }
    }

    private void showTip() {
        if (text == null || !control.isShowing()) {
            return;
        }
        hideTip();
        Window owner = SwingUtilities.getWindowAncestor(control);
        if (owner == null) {
            return;
        }
        JToolTip tip = new JToolTip();
        tip.setTipText(text);
        tip.setComponent(control);
        Dimension tipSize = tip.getPreferredSize();
        Rectangle controlOnScreen = control.getBounds();
        controlOnScreen.setLocation(control.getLocationOnScreen());
        Point location = place(controlOnScreen, tipSize, screenBounds());
        JWindow window = new JWindow(owner);
        window.setType(Window.Type.POPUP);
        window.setFocusableWindowState(false);
        window.getContentPane().add(tip);
        window.getContentPane().setBackground(tip.getBackground());
        window.pack();
        window.setLocation(location);
        window.setVisible(true);
        tipWindow = window;
    }

    private Rectangle screenBounds() {
        GraphicsConfiguration configuration = control.getGraphicsConfiguration();
        if (configuration != null) {
            return configuration.getBounds();
        }
        Dimension screenSize = Toolkit.getDefaultToolkit().getScreenSize();
        return new Rectangle(0, 0, screenSize.width, screenSize.height);
    }

    private void hideTip() {
        if (tipWindow != null) {
            tipWindow.dispose();
            tipWindow = null;
        }
    }

    /**
     * Places the tip below the control, clamped against the screen bounds.
     * Deliberately does NOT use the screen insets: they are wrong on the
     * affected systems (see the class documentation). Flips above the
     * control when the tip does not fit below it.
     *
     * @param controlOnScreen the control bounds in screen coordinates
     * @param tipSize         the tooltip size
     * @param screenBounds    the bounds of the screen (a graphics configuration)
     * @return the tooltip location in screen coordinates
     */
    static Point place(Rectangle controlOnScreen, Dimension tipSize, Rectangle screenBounds) {
        int x = controlOnScreen.x;
        int y = controlOnScreen.y + controlOnScreen.height + GAP;
        if (y + tipSize.height > screenBounds.y + screenBounds.height) {
            y = controlOnScreen.y - GAP - tipSize.height;
        }
        x = Math.max(screenBounds.x, Math.min(x, screenBounds.x + screenBounds.width - tipSize.width));
        y = Math.max(screenBounds.y, Math.min(y, screenBounds.y + screenBounds.height - tipSize.height));
        return new Point(x, y);
    }
}
