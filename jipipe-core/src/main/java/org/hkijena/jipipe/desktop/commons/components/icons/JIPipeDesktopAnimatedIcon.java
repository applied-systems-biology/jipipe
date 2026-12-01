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
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;

public class JIPipeDesktopAnimatedIcon implements Icon, JIPipeApplicationSettingsServiceComponent.ChangedEventListener {

    private final ImageIcon topIcon;
    private final Timer timer;
    private Component parent;
    private ImageIcon bottomIcon;
    private double opacity;
    private double opacityStep;
    private boolean reducedMotion;
    private boolean shouldAnimate = false;

    /**
     * Re-evaluates the timer whenever the parent enters or leaves the component hierarchy: a
     * running timer keeps the parent reachable from the EDT's TimerQueue (the Timer holds this
     * icon, the icon holds the parent), so a discarded badge would stay pinned until a tick
     * happened to observe the change (#1421).
     */
    private final HierarchyListener parentWatcher = e -> {
        long changeFlags = e.getChangeFlags();
        if ((changeFlags & (HierarchyEvent.PARENT_CHANGED | HierarchyEvent.DISPLAYABILITY_CHANGED)) != 0) {
            updateAnimationState();
        }
    };

    public JIPipeDesktopAnimatedIcon(Component parent, ImageIcon bottomIcon, ImageIcon topIcon, int delay, double opacityStep) {
        this.parent = parent;
        this.bottomIcon = bottomIcon;
        this.topIcon = topIcon;
        this.timer = new Timer(delay, e -> updateIcon());
        this.opacityStep = opacityStep;
        this.timer.setRepeats(true);
        this.timer.setCoalesce(false);
        if (parent != null) {
            parent.addHierarchyListener(parentWatcher);
        }
        setReducedMotion(ThemeUtils.isReducedMotion());
        try {
            JIPipe.getSettings().getChangedEventEmitter().subscribeWeak(this);
        } catch (Throwable ignored) {
            // JIPipe not initialized (headless/test) - no live re-apply needed.
        }
    }

    public Component getParent() {
        return parent;
    }

    public void setParent(Component parent) {
        if (this.parent == parent) {
            return;
        }
        if (this.parent != null) {
            this.parent.removeHierarchyListener(parentWatcher);
        }
        this.parent = parent;
        if (parent != null) {
            parent.addHierarchyListener(parentWatcher);
        }
    }

    public ImageIcon getBottomIcon() {
        return bottomIcon;
    }

    public void setBottomIcon(ImageIcon bottomIcon) {
        this.bottomIcon = bottomIcon;
        updateIcon();
    }

    public double getOpacityStep() {
        return opacityStep;
    }

    public void setOpacityStep(double opacityStep) {
        this.opacityStep = opacityStep;
    }

    public Timer getTimer() {
        return timer;
    }

    private void updateIcon() {
        opacity = opacity + opacityStep;
        if (opacity >= 1) {
            opacity = 1;
            opacityStep = -opacityStep;
        } else if (opacity <= 0) {
            opacity = 0;
            opacityStep = -opacityStep;
        }
        if (parent == null || !parent.isDisplayable()) {
            // The parent left the hierarchy (or was never in one): stop ticking instead of
            // pinning the parent via the EDT's TimerQueue (the hierarchy listener restarts the
            // timer if the parent is re-added)
            timer.stop();
            return;
        }
        if (parent.isVisible()) {
            parent.repaint();
            parent.getToolkit().sync();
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
            opacity = 1.0; // static: show the top (orange) icon fully
        } else {
            opacity = 0.0; // restart the cross-fade from the bottom icon
            if (shouldAnimate && !timer.isRunning()) {
                // Setting turned off while a notification is still present: resume.
                timer.start();
            }
        }
        if (parent != null) {
            parent.repaint();
        }
    }

    public double getOpacity() {
        return opacity;
    }

    @Override
    public void onApplicationSettingsChanged() {
        setReducedMotion(ThemeUtils.isReducedMotion());
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D graphics2D = (Graphics2D) g;
        graphics2D.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics2D.drawImage(bottomIcon.getImage(), x, y, null);
        graphics2D.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) opacity));
        graphics2D.drawImage(topIcon.getImage(), x, y, null);
        graphics2D.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
    }

    @Override
    public int getIconWidth() {
        return bottomIcon.getIconWidth();
    }

    @Override
    public int getIconHeight() {
        return bottomIcon.getIconHeight();
    }
}
