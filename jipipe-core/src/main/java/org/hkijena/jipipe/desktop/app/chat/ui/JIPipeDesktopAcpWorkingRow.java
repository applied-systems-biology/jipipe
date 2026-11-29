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

import org.hkijena.jipipe.desktop.commons.components.icons.SpinnerIcon;
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;

/**
 * The "agent is working" row shown as the last row of the transcript while
 * the agent works on a turn (or the session is still opening): JIPipe's
 * standard {@link SpinnerIcon} plus a label with the elapsed time.
 * <p>
 * <b>Render-only.</b> This row is a UI artifact of the busy state: it never
 * enters the chat log ({@code JIPipeDesktopAcpChatLog} entries), is never
 * persisted with a session, and does not take part in the log UI's row
 * accounting ({@code renderedRowComponents}). It is owned and placed by
 * {@link JIPipeDesktopAcpChatLogUI}, which appends it last, removes it
 * before every streamed batch applies (so streamed rows land before it),
 * and removes it when the busy state ends.
 * <p>
 * The animation is the application-wide {@link SpinnerIcon}: theme colors,
 * reduced-motion handling (an hourglass instead of a spin) and its own
 * repaint timer come from there, so the row matches every other JIPipe busy
 * indicator. A timer refreshes only the label's elapsed suffix (m:ss since
 * construction). The spinner runs only while the row is attached
 * ({@link #addNotify()}/{@link #removeNotify()}), so a detached row never
 * animates. No text sizes are assumed: the icon is a fixed icon-size
 * constant and the row's width comes from the layout.
 */
public class JIPipeDesktopAcpWorkingRow extends JPanel {

    /** The elapsed-suffix refresh interval (the spinner animates itself). */
    private static final int TICK_MS = 500;

    /** The label without the elapsed suffix (set by the log UI). */
    private String labelText;

    private final SpinnerIcon spinner;
    private final JLabel label = new JLabel();
    private final long createdNanos = System.nanoTime();

    /**
     * Refreshes the label's elapsed suffix. The spinner animates on its own
     * timer, so this ticks coarsely.
     */
    private final Timer timer = new Timer(TICK_MS, e -> refreshLabelText());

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
        this.spinner = new SpinnerIcon(this);
        this.label.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
        this.label.setFont(this.label.getFont().deriveFont(Font.ITALIC));
        add(new JLabel(spinner));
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

    /**
     * The spinner itself is JIPipe's standard {@link SpinnerIcon} (theme
     * colors, reduced-motion hourglass, its own repaint timer). The row
     * starts it on attach and stops it on detach.
     */
    @Override
    public void addNotify() {
        super.addNotify();
        // start() on a running timer does not restart its delay, so a
        // re-attach (every streamed batch detaches and re-adds the row)
        // cannot stutter the animation.
        spinner.start();
        timer.start();
    }

    @Override
    public void removeNotify() {
        spinner.stop();
        timer.stop();
        super.removeNotify();
    }
}
