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

package org.hkijena.jipipe.desktop.app.chat.ui;

import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;

/**
 * The "agent is working" row shown as the last row of the transcript while
 * the agent works on a turn (or the session is still opening): a
 * self-painted spinning arc plus a label with the elapsed time.
 * <p>
 * <b>Render-only.</b> This row is a UI artifact of the busy state: it never
 * enters the chat log ({@code JIPipeDesktopAcpChatLog} entries), is never
 * persisted with a session, and does not take part in the log UI's row
 * accounting ({@code renderedRowComponents}). It is owned and placed by
 * {@link JIPipeDesktopAcpChatLogUI}, which appends it last, removes it
 * before every streamed batch applies (so streamed rows land before it),
 * and removes it when the busy state ends.
 * <p>
 * The arc is painted (no animated GIF, no glyph): an antialiased arc of the
 * theme accent color whose start angle a {@link javax.swing.Timer} advances.
 * The same timer refreshes the label's elapsed suffix (m:ss since
 * construction). The timer runs only while the row is attached
 * ({@link #addNotify()}/{@link #removeNotify()}), so a detached row never
 * ticks. No text sizes are assumed: the arc is a fixed icon-size constant
 * and the row's width comes from the layout (the label's size is measured
 * by its own preferred size).
 */
public class JIPipeDesktopAcpWorkingRow extends JPanel {

    /** The spinner's side length (an icon-size constant, not text-derived). */
    private static final int SPINNER_SIZE_PX = 16;

    /** The spinner's stroke width. */
    private static final int SPINNER_STROKE_PX = 2;

    /** The timer interval (the brief pins 50 ms). */
    private static final int TICK_MS = 50;

    /** How far the arc's start angle advances per tick. */
    private static final int DEGREES_PER_TICK = 12;

    /** The arc's sweep (a gap makes the rotation readable). */
    private static final int ARC_SWEEP_DEGREES = 270;

    /** The label without the elapsed suffix (set by the log UI). */
    private String labelText;

    /** The current start angle of the arc (degrees, wraps at 360). */
    private int startAngle;

    private final SpinnerArc arc = new SpinnerArc();
    private final JLabel label = new JLabel();
    private final long createdNanos = System.nanoTime();

    /**
     * Drives the animation and the elapsed suffix: advances the arc's start
     * angle and refreshes the label. One-shot control is unnecessary; the
     * timer is started in {@link #addNotify()} and stopped in
     * {@link #removeNotify()}.
     */
    private final Timer timer = new Timer(TICK_MS, e -> tick());

    /**
     * Creates the row.
     *
     * @param label the label (e.g. {@code "OpenCode is working..."}); the
     *              elapsed m:ss suffix is appended by the timer
     */
    public JIPipeDesktopAcpWorkingRow(String label) {
        super(new FlowLayout(FlowLayout.LEFT, 6, 0));
        setOpaque(false);
        this.labelText = label != null ? label : "";
        this.label.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
        this.label.setFont(this.label.getFont().deriveFont(Font.ITALIC));
        add(arc);
        add(this.label);
        refreshLabelText();
        // The timer is NOT started here: it runs only while the row is
        // attached to a displayable hierarchy (addNotify/removeNotify), so
        // a constructed-but-never-added row never ticks.
    }

    /**
     * Sets the label (without the elapsed suffix). The elapsed clock keeps
     * running from the row's construction.
     *
     * @param label the new label
     */
    public void setLabel(String label) {
        this.labelText = label != null ? label : "";
        refreshLabelText();
    }

    /**
     * Advances the arc and refreshes the elapsed suffix.
     */
    private void tick() {
        startAngle = (startAngle + DEGREES_PER_TICK) % 360;
        refreshLabelText();
        arc.repaint();
    }

    /**
     * Refreshes the label's text: the label plus the elapsed m:ss since
     * construction (measured, never assumed - the label lays itself out).
     */
    private void refreshLabelText() {
        long seconds = (System.nanoTime() - createdNanos) / 1_000_000_000L;
        long elapsedMinutes = seconds / 60;
        long elapsedSeconds = seconds % 60;
        this.label.setText(labelText + " (" + elapsedMinutes + ":"
                + (elapsedSeconds < 10 ? "0" : "") + elapsedSeconds + ")");
    }

    @Override
    public void addNotify() {
        super.addNotify();
        // start() on a running timer does not restart its delay, so a
        // re-attach (every streamed batch detaches and re-adds the row)
        // cannot stutter the animation.
        timer.start();
    }

    @Override
    public void removeNotify() {
        timer.stop();
        super.removeNotify();
    }

    /**
     * The spinner itself: a 16x16 component whose {@code paintComponent}
     * draws the rotating arc. Its size is the fixed {@link #SPINNER_SIZE_PX}
     * icon-size constant (not a text-derived size).
     */
    private class SpinnerArc extends JComponent {

        private SpinnerArc() {
            setOpaque(false);
            setPreferredSize(new Dimension(SPINNER_SIZE_PX, SPINNER_SIZE_PX));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // The same accent color the context-usage ring uses.
            g2.setColor(ThemeUtils.getCurrentStyle().getPrimaryColor());
            g2.setStroke(new BasicStroke(SPINNER_STROKE_PX, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            // The 2 px stroke is centered on the path, so the path is inset
            // by 1 px to keep the painted arc inside the 16x16 box (the same
            // geometry CircularProgressIcon uses).
            g2.drawArc(1, 1, getWidth() - 3, getHeight() - 3, startAngle, ARC_SWEEP_DEGREES);
            g2.dispose();
        }
    }
}
