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

package org.hkijena.jipipe.desktop.commons.components.icons;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.service.components.JIPipeApplicationSettingsServiceComponent;
import org.hkijena.jipipe.utils.ColorUtils;
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.HierarchyEvent;
import java.awt.geom.Line2D;
import java.util.Arrays;

public class SpinnerIcon implements Icon, JIPipeApplicationSettingsServiceComponent.ChangedEventListener {

    public static final int ANIMATION_DELAY = 80;
    private final Timer timer;
    private final int numLines = 14;
    private final double[] x1Locations = new double[numLines];
    private final double[] y1Locations = new double[numLines];
    private final double[] x2Locations = new double[numLines];
    private final double[] y2Locations = new double[numLines];
    private final Color[] colors;
    private final Color baseColor;
    private final int size;
    private boolean reducedMotion;
    private boolean shouldAnimate = false;
    private Component parent;
    private int colorShift = 0;

    public SpinnerIcon(Component parent) {
        this(parent, 16);
    }

    public SpinnerIcon(Component parent, int size) {
        this.parent = parent;
        this.size = size;
        this.timer = new Timer(ANIMATION_DELAY, e -> updateIcon());
        this.timer.setRepeats(true);
        this.timer.setCoalesce(false);
        // Track the parent's hierarchy state: when the parent leaves the component hierarchy,
        // the timer stops immediately. A running timer keeps the parent reachable from the EDT's
        // TimerQueue (the Timer holds this icon, the icon holds the parent), so a discarded
        // panel would stay pinned until the next tick observed the change (#1421)
        if (parent != null) {
            parent.addHierarchyListener(e -> {
                long changeFlags = e.getChangeFlags();
                if ((changeFlags & (HierarchyEvent.PARENT_CHANGED | HierarchyEvent.DISPLAYABILITY_CHANGED)) != 0) {
                    updateAnimationState();
                }
            });
        }

        final double rInner = getIconWidth() / 2.0 * 0.6;
        final double rOuter = getIconWidth() / 2.0 - 1.0;
        for (int i = 0; i < numLines; i++) {
            double angle = i * (2.0 * Math.PI / numLines);
            x1Locations[i] = (Math.cos(angle) * rInner) + getIconWidth() / 2.0;
            y1Locations[i] = (Math.sin(angle) * rInner) + getIconHeight() / 2.0;
            x2Locations[i] = (Math.cos(angle) * rOuter) + getIconWidth() / 2.0;
            y2Locations[i] = (Math.sin(angle) * rOuter) + getIconHeight() / 2.0;
        }
        baseColor = ThemeUtils.getCurrentStyle().getButtonToggled();
        colors = ColorUtils.renderGradient(Arrays.asList(
                new ColorUtils.GradientStop(0.0f, baseColor),
                new ColorUtils.GradientStop(0.75f, ThemeUtils.getCurrentStyle().getPrimaryColor()),
                new ColorUtils.GradientStop(1.0f, ThemeUtils.getCurrentStyle().getSecondaryColor())), numLines);

        setReducedMotion(ThemeUtils.isReducedMotion());
        try {
            JIPipe.getSettings().getChangedEventEmitter().subscribeWeak(this);
        } catch (Throwable ignored) {
            // JIPipe not initialized (e.g. headless/test) - no live re-apply needed.
        }
    }

    public static void main(String[] args) {
        JFrame frame = new JFrame();
        JPanel panel = new JPanel(new BorderLayout());
        frame.setContentPane(panel);
        SpinnerIcon icon = new SpinnerIcon(panel);
        icon.start();
        JLabel label = new JLabel(icon);
        panel.add(label, BorderLayout.CENTER);
        frame.setSize(400, 400);
        frame.revalidate();
        frame.repaint();
        frame.setVisible(true);
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D graphics2D = (Graphics2D) g;
        graphics2D.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics2D.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        if (reducedMotion) {
            ImageIcon hourglass;
            if (getIconWidth() > 22 || getIconHeight() > 22) {
                hourglass = JIPipe.RESOURCES.getIcon32("actions/hourglass-half.png");
            } else {
                hourglass = JIPipe.RESOURCES.getIcon16("actions/hourglass-half.png");
            }
            graphics2D.drawImage(hourglass.getImage(), x, y, getIconWidth(), getIconHeight(), null);
        } else if (timer.isRunning()) {
            for (int i = 0; i < numLines; i++) {
                graphics2D.setColor(colors[(numLines - i - 1 + colorShift) % numLines]);
                graphics2D.draw(new Line2D.Double(x + x1Locations[i], y + y1Locations[i], x + x2Locations[i], y + y2Locations[i]));
            }
        } else {
            graphics2D.setColor(baseColor);
            graphics2D.drawOval(1, 1, getIconWidth() - 2, getIconHeight() - 2);
        }
    }

    private void updateIcon() {
        colorShift = (colorShift + 1) % numLines;
        if (parent != null && parent.isDisplayable()) {
            parent.repaint();
            parent.getToolkit().sync();
        } else {
            timer.stop();
        }
    }

    /**
     * Runs or stops the timer so it runs exactly when animation is wanted and the parent is
     * displayable. Called by the hierarchy listener when the parent enters or leaves the
     * component hierarchy; a stopped timer cannot retain the parent via the EDT's TimerQueue.
     */
    private void updateAnimationState() {
        boolean shouldRun = shouldAnimate && !reducedMotion && parent != null && parent.isDisplayable();
        if (shouldRun && !timer.isRunning()) {
            timer.start();
        } else if (!shouldRun && timer.isRunning()) {
            timer.stop();
        }
    }

    public void start() {
        shouldAnimate = true;
        if (!reducedMotion) {
            timer.start();
        }
        if (parent != null) {
            parent.repaint();
        }
    }

    public void stop() {
        shouldAnimate = false;
        timer.stop();

        // Ensure status change
        if (parent != null) {
            parent.repaint();
        }
    }

    public boolean isReducedMotion() {
        return reducedMotion;
    }

    public void setReducedMotion(boolean reducedMotion) {
        this.reducedMotion = reducedMotion;
        if (reducedMotion) {
            if (timer.isRunning()) {
                timer.stop();
            }
        } else if (shouldAnimate) {
            // Setting turned off while a run is in flight: resume immediately.
            timer.start();
        }
        if (parent != null) {
            parent.repaint();
        }
    }

    @Override
    public void onApplicationSettingsChanged() {
        setReducedMotion(ThemeUtils.isReducedMotion());
    }

    public Timer getTimer() {
        return timer;
    }

    public Component getParent() {
        return parent;
    }

    public void setParent(Component parent) {
        this.parent = parent;
    }

    @Override
    public int getIconWidth() {
        return size;
    }

    @Override
    public int getIconHeight() {
        return size;
    }


}
