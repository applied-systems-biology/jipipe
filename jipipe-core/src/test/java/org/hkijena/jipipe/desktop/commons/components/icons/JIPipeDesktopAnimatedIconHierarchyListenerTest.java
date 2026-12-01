package org.hkijena.jipipe.desktop.commons.components.icons;

import org.junit.jupiter.api.Test;

import javax.swing.*;
import java.awt.event.HierarchyEvent;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Headless: the hierarchy listener is exercised by dispatching synthetic hierarchy events to
// the parent component; no window peer is involved. The listener must re-evaluate the real
// displayability (not the event's claim), because a stopped timer is what keeps a discarded
// badge button from being pinned via the EDT's TimerQueue (#1421). The orange glyph itself
// is verified by the user by eye.
class JIPipeDesktopAnimatedIconHierarchyListenerTest {

    private static ImageIcon pixel() {
        return new ImageIcon(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB));
    }

    @Test
    void leavingTheHierarchyStopsTheTimer() {
        JPanel parent = new JPanel();
        JIPipeDesktopAnimatedIcon icon = new JIPipeDesktopAnimatedIcon(parent, pixel(), pixel(), 100, 0.05);
        icon.setReducedMotion(false);
        icon.start();
        assertTrue(icon.getTimer().isRunning());
        parent.getHierarchyListeners()[0].hierarchyChanged(new HierarchyEvent(
                parent, HierarchyEvent.PARENT_CHANGED, parent, null, HierarchyEvent.DISPLAYABILITY_CHANGED));
        assertFalse(icon.getTimer().isRunning(), "a parent that left the hierarchy must stop the timer immediately");
    }

    @Test
    void aDisplayabilityEventDoesNotStartTheTimerForANonDisplayableParent() {
        JPanel parent = new JPanel();
        JIPipeDesktopAnimatedIcon icon = new JIPipeDesktopAnimatedIcon(parent, pixel(), pixel(), 100, 0.05);
        icon.setReducedMotion(false);
        icon.stop();
        parent.getHierarchyListeners()[0].hierarchyChanged(new HierarchyEvent(
                parent, HierarchyEvent.DISPLAYABILITY_CHANGED, parent, null, HierarchyEvent.DISPLAYABILITY_CHANGED));
        assertFalse(icon.getTimer().isRunning(), "the real displayability decides, not the event's claim");
    }
}
