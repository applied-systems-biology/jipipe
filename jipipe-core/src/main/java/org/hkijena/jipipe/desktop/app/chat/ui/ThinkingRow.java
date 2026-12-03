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

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.utils.CustomStateLessToggleButton;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.function.Consumer;

/**
 * One {@code AGENT_THOUGHT} (or {@code PLAN}, the same grammar) entry: a
 * collapsible one-liner that expands in place to the accumulated thought
 * text.
 * <p>
 * <b>Collapsed</b> the row is a single line: a caret toggle (the theme's
 * secondary color, the violet accent the prototype validated) plus an
 * italic label. A row rendered live labels the phase "Thought (x s)" (the
 * whole seconds measured from the row's creation to its last update, so a
 * single-chunk phase reads "Thought (0 s)"); a row restored from history
 * labels it "Thought" without a duration, because no live observation can
 * back one up.
 * <p>
 * <b>Expanded</b> the row shows the accumulated text in a borderless,
 * non-scrolling text area (the thought is bounded, so no inner scroll
 * pane). The body's preferred size is pinned to (width, height): the width
 * is the body's current layout width and the height is the wrapped height at
 * that width, measured by a SEPARATE probe area (a fresh area with the same
 * text, font, and border, detached from the row) that is sized at the target
 * width and asked for its preferred height. The live body is never sized for
 * measurement (sizing it to measure is how the old log UI's inner class
 * leaked a stale preferred size into the scroll layout and left a blank
 * band); the probe's width is a layout input, not a size assumption, and the
 * seed height ({@link #SEED_HEIGHT}) is a nominal layout hint, not a bound
 * on the result. The pin is refreshed on every row resize whose width
 * changed (a {@link ComponentAdapter}); the re-measure converges, because a
 * height-only change does not re-wrap the text (the width is unchanged) and
 * fires no further resize.
 * <p>
 * The class is both the stateless renderer the registry holds (its no-arg
 * instance) and the row it produces: {@link #render} returns a fresh row
 * per entry, and {@link #update} converges an existing row's body. The
 * expanded state is per-row; a window rebuild renders a fresh row collapsed,
 * and the host re-expands it when the entry's expansion survives the rebuild
 * (see {@link #setExpansionListener} and {@link #setExpanded}).
 */
public class ThinkingRow extends JPanel implements ChatRowRenderer {

    /**
     * The reference width the body is measured at before the first layout
     * (there is no current width yet): only used so the first expand
     * already reports a sensible height; the next resize re-measures at the
     * real width.
     */
    private static final int MEASURE_FALLBACK_WIDTH = 460;

    /**
     * The nominal seed height for a width-aware height measurement: a
     * realistic layout hint, not a maximum (the measured height is the
     * wrapped text's height at the width, whatever it is).
     */
    private static final int SEED_HEIGHT = 100;

    private final CustomStateLessToggleButton toggle = new CustomStateLessToggleButton("",
            JIPipe.RESOURCES.getIcon16("actions/caret-right.png"),
            "",
            JIPipe.RESOURCES.getIcon16("actions/caret-down.png"),
            false);
    private final JLabel headerLabel = new JLabel();
    private final JTextArea body = new JTextArea();
    private final long createdNanos = System.nanoTime();
    private final boolean live;
    /**
     * The base label of the collapsed line: the entry type's title ("Thought"
     * for an AGENT_THOUGHT, "Plan" for a PLAN), set once at render. The
     * no-arg shell defaults to "Thought".
     */
    private String typeTitle = "Thought";
    private boolean expanded;
    /** The width the body's preferred size was last measured at (0 until the first measure). */
    private int measuredWidth;
    /**
     * The host's expansion-change callback (null unless the host set one).
     * Invoked ONLY when the user toggles the row (from the toggle's action
     * listener), NOT when {@link #setExpanded} is called programmatically,
     * so the host's restore path does not echo back a redundant change.
     */
    private Consumer<Boolean> expansionListener;

    public ThinkingRow() {
        super(new BorderLayout());
        setOpaque(false);
        this.live = false;
        init();
    }

    /**
     * Creates a rendered row for one thought entry.
     *
     * @param entry the AGENT_THOUGHT entry (its content is the accumulated
     *              text of the thinking phase so far)
     * @param live  whether the entry entered the log through the live
     *              streaming path
     */
    public ThinkingRow(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        super(new BorderLayout());
        setOpaque(false);
        this.live = live;
        init();
        if (entry.getType() != null) {
            this.typeTitle = entry.getType().getTitle();
        }
        applyThought(entry);
    }

    private void init() {
        Color accent = ThemeUtils.getCurrentStyle().getSecondaryColor();
        UIUtils.makeButtonFlat25x25(toggle);
        toggle.setOpaque(false);
        toggle.setFocusPainted(false);
        toggle.setForeground(accent);
        toggle.setToolTipText("Expand");
        // The button owns its state (its own listener flips it and renders
        // the icon): consume the toggled event instead of adding an action
        // listener that would fight the flip. This is a USER toggle, so it
        // is the only place the host's expansion-change callback fires (a
        // programmatic setExpanded does not echo back).
        toggle.getToggledEventEmitter().subscribe(e -> {
            setExpanded(toggle.getState());
            if (expansionListener != null) {
                expansionListener.accept(toggle.getState());
            }
        });

        headerLabel.setForeground(accent);
        headerLabel.setFont(headerLabel.getFont().deriveFont(Font.ITALIC));
        headerLabel.setText("Thought");

        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        header.setOpaque(false);
        header.add(toggle);
        header.add(headerLabel);

        body.setEditable(false);
        body.setOpaque(false);
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        body.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
        body.setFont(body.getFont().deriveFont(Font.ITALIC));
        // Aligned under the header label (the caret's column), the same
        // indent the old thinking block used; a pure gap, no text size.
        body.setBorder(BorderFactory.createEmptyBorder(4, 28, 2, 4));
        body.setVisible(false);

        add(header, BorderLayout.NORTH);
        add(body, BorderLayout.CENTER);
        // A width change re-wraps the text, so the body's measured height
        // is re-derived at the new width. The re-measure converges (a
        // height-only change fires no further resize).
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (expanded && getWidth() != measuredWidth) {
                    updateBodyPreferredSize();
                }
            }
        });
    }

    @Override
    public JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        // A fresh row per entry (the registry instance is a stateless
        // factory; per-row state lives in the returned row).
        return new ThinkingRow(entry, live);
    }

    @Override
    public void update(JComponent row, JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        // A streamed thought chunk converges the body to the entry's
        // accumulated text (the log model appends chunks to the same
        // entry, so a late chunk updates the body instead of being dropped).
        ((ThinkingRow) row).applyThought(entry);
    }

    /**
     * Sets the expanded state: the body shows (or hides) the accumulated
     * thought text, and the toggle icon is synced to the same state, so this
     * is the SINGLE source of expand state. Both the user's toggle
     * (the toggle listener calls this) and the host's window-rebuild
     * restore call it; a programmatic call does NOT fire
     * {@link #setExpansionListener} (only a user toggle does), so the host's
     * restore path does not echo back a redundant change.
     *
     * @param value true to expand, false to collapse
     */
    public void setExpanded(boolean value) {
        this.expanded = value;
        body.setVisible(value);
        // Keep the toggle's icon in lockstep with the expanded state (the
        // button's own listener normally does this on a user click; a
        // programmatic call must not leave the icon desynced). setState does
        // not emit the toggled event, so this does not re-enter.
        toggle.setState(value);
        toggle.setToolTipText(value ? "Collapse" : "Expand");
        if (value) {
            updateBodyPreferredSize();
        }
        JIPipeDesktopAcpChatLogUI.markRowForLayout(this);
        repaint();
        // The row only repaints its own (new) bounds; the area it vacated
        // (collapse) or grew into (expand) belongs to the parent row
        // container. Without the parent repaint a collapsed block leaves
        // the previous body's first line painted as a ghost.
        Container parent = getParent();
        if (parent != null) {
            parent.repaint();
        }
    }

    /**
     * Sets the host's expansion-change callback (or null). It is invoked only
     * when the USER toggles the row (not by a programmatic
     * {@link #setExpanded}), so the host can add or remove the entry from its
     * expansion set without being told about its own restore call.
     *
     * @param listener the callback (the new expanded state), or null
     */
    public void setExpansionListener(Consumer<Boolean> listener) {
        this.expansionListener = listener;
    }

    /**
     * Applies one streamed (or restored) thought entry to the row: the body
     * converges to the entry's ACCUMULATED content and the label's elapsed
     * suffix advances.
     */
    private void applyThought(JIPipeDesktopAcpChatLogEntry entry) {
        body.setText(entry.getContent() != null ? entry.getContent() : "");
        body.setCaretPosition(body.getDocument().getLength());
        headerLabel.setText(live
                ? typeTitle + " (" + (System.nanoTime() - createdNanos) / 1_000_000_000L + " s)"
                : typeTitle);
        if (expanded) {
            updateBodyPreferredSize();
        }
        JIPipeDesktopAcpChatLogUI.markRowForLayout(this);
        repaint();
    }

    /**
     * Re-pins the body's preferred size at the current width (see the class
     * Javadoc for the measurement). The body fills the row's width (it is
     * the BorderLayout.CENTER cell and the row has no border), so the target
     * width is the body's own width once laid out, or the row's width before
     * that, or the fallback width before either is known. The next resize
     * re-measures at the real width when it changes.
     */
    private void updateBodyPreferredSize() {
        int width = body.getWidth();
        if (width < 2) {
            width = getWidth() > 1 ? getWidth() : MEASURE_FALLBACK_WIDTH;
        }
        int height = measureBodyHeightInProbe(width);
        body.setPreferredSize(new Dimension(width, height));
        measuredWidth = width;
        JIPipeDesktopAcpChatLogUI.markRowForLayout(this);
    }

    /**
     * Measures the wrapped height of the thought text at the given width in
     * a detached probe area: a fresh area with the same text, wrap settings,
     * font, and border as the live body is sized at the width (with the
     * nominal seed height) and its preferred height is read. The probe is
     * discarded after the measurement, so nothing leaks into the live body.
     *
     * @param width the width to measure at, at least 1
     * @return the wrapped height in pixels
     */
    private int measureBodyHeightInProbe(int width) {
        JTextArea probe = new JTextArea(body.getText());
        probe.setLineWrap(true);
        probe.setWrapStyleWord(true);
        probe.setFont(body.getFont());
        probe.setBorder(body.getBorder());
        probe.setSize(width, SEED_HEIGHT);
        return probe.getPreferredSize().height;
    }
}
