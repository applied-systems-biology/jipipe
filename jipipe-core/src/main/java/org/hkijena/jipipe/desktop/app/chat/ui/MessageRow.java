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
import org.hkijena.jipipe.desktop.commons.components.markup.JIPipeDesktopMarkdownHtml;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;

/**
 * One {@code USER} or {@code AGENT} message: a header line (the entry's icon
 * plus the "You" / "Agent" title) above the message content rendered as
 * themed markdown.
 * <p>
 * The markdown is the shared {@link JIPipeDesktopMarkdownHtml} pipeline: the
 * entry's content goes through flexmark to HTML and is set on a
 * {@link JIPipeDesktopMarkdownHtml#createThemedPane() themed pane}. A
 * streaming merge re-sets the pane's HTML from the entry's CURRENT full
 * content (the entry's content already accumulates the streamed chunks, so
 * this converges even when intermediate updates were coalesced away).
 * <p>
 * The class is both the stateless renderer the registry holds (its no-arg
 * instance) and the row it produces: {@link #render} returns a fresh row per
 * entry, and {@link #update} re-sets an existing row's body.
 * <p>
 * <b>Measurement (no assumed text sizes).</b> An HTML pane reports its
 * document's NATURAL (un-wrapped) width as its preferred width, which would
 * inflate the transcript's horizontal scroll range to the longest text run.
 * So the pane's preferred size is pinned to (width, height): the width is
 * the pane's current layout width and the height is the wrapped height at
 * that width, measured by a SEPARATE probe pane (a fresh themed pane with
 * the same HTML and CSS, detached from the row) that is sized at the target
 * width and asked for its preferred height. The live pane is never sized
 * for measurement (sizing it to measure is how the old thought block leaked
 * a stale preferred size and left a blank band); the probe's width is a
 * layout input, not a size assumption. The pin is refreshed on every content
 * set and on every pane resize whose width changed (a
 * {@link ComponentAdapter}); the re-measure converges, because a height-only
 * change does not re-wrap the text (the width is unchanged) and fires no
 * further resize. The re-measure ends with a {@code revalidate()} of the
 * row: the resize event lands after the layout pass that changed the width,
 * so the row's stale preferred-size cache must be invalidated for the new
 * height to reach the layout (a narrowed row would otherwise clip its last
 * lines, a widened row would keep a blank band).
 */
public class MessageRow extends JPanel implements ChatRowRenderer {

    /**
     * The preferred width the markdown pane reports until its first layout
     * (before that there is no layout width to pin to): a small stub, so the
     * row's width is driven by the header line and the pane grows when the
     * container first sizes it.
     */
    private static final int PANE_INITIAL_PREF_WIDTH = 200;

    /**
     * The nominal seed height of the measurement probe: a realistic layout
     * hint, not a maximum (the measured height is the wrapped content's
     * height at the width, whatever it is).
     */
    private static final int SEED_HEIGHT = 100;

    private final JTextPane body = JIPipeDesktopMarkdownHtml.createThemedPane();

    /**
     * The width the pane's preferred size was last pinned at (0 until the
     * first pin): the resize listener skips the re-measure when the pane is
     * resized to the same width, so a height-only change (a streamed chunk)
     * does not re-run the wrap layout.
     */
    private int measuredWidth;

    public MessageRow() {
        super(new BorderLayout());
        setOpaque(false);
        body.setMargin(new Insets(0, 0, 0, 0));
        body.setPreferredSize(new Dimension(PANE_INITIAL_PREF_WIDTH, 0));
        add(body, BorderLayout.CENTER);
        // A width change re-wraps the text, so the pinned height is
        // re-derived at the new width (see the class Javadoc).
        body.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (body.getWidth() != measuredWidth) {
                    remeasureAtWidth(body.getWidth());
                }
            }
        });
        // Autolinked URLs render as <a> but do nothing on click unless an
        // ACTIVATED hyperlink listener opens them (the deleted
        // JIPipeDesktopAcpMarkdownContentUI owned this). It is installed here
        // on the message pane, NOT in createThemedPane: the markdown reader
        // builds its own pane and installs its own listener (with #-reference
        // handling), and a shared one would fire twice.
        body.addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                if (e.getURL() != null) {
                    UIUtils.desktopOpenURL(e.getURL().toString(), true);
                }
            }
        });
    }

    /**
     * Creates a rendered row for one message entry.
     *
     * @param entry the USER/AGENT entry to render
     * @param live  whether the entry entered the log through the live
     *              streaming path
     */
    public MessageRow(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        this();
        setHeader(entry);
        setBody(entry);
    }

    @Override
    public JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        // A fresh row per entry (the registry instance is a stateless
        // factory; per-row state lives in the returned row).
        return new MessageRow(entry, live);
    }

    @Override
    public void update(JComponent row, JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        // A streamed chunk re-sets the body in place (no new header).
        ((MessageRow) row).setBody(entry);
    }

    /**
     * Adds the header line (icon + "You" / "Agent" title). Called once, on a
     * fresh row.
     */
    private void setHeader(JIPipeDesktopAcpChatLogEntry entry) {
        JLabel header = new JLabel(entry.getTitle() != null && !entry.getTitle().isEmpty()
                ? entry.getTitle()
                : entry.getType().getTitle(),
                JIPipe.RESOURCES.getIcon16(iconName(entry)), JLabel.LEFT);
        header.setOpaque(false);
        header.setForeground(ThemeUtils.getCurrentStyle().getIconBaseColor());
        header.setFont(header.getFont().deriveFont(Font.BOLD));
        header.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));
        add(header, BorderLayout.NORTH);
    }

    /**
     * Re-sets the pane's HTML from the entry's full content and re-pins the
     * pane's preferred size at its current width, so a streamed chunk that
     * adds lines grows the row (the host revalidates after the update).
     */
    private void setBody(JIPipeDesktopAcpChatLogEntry entry) {
        String content = entry.getContent();
        // The inline <style> block is DEFENSIVE redundancy, not load-bearing
        // on current JDKs: on JDK 21 and 25, setContentType("text/html") after
        // setEditorKit keeps the SAME kit instance (the themed rules survive),
        // so the pane is styled by createThemedPane's kit alone. Carrying the
        // CSS in the document too keeps the theme rules with the content even
        // if a future content-type reset ever swapped in a fresh kit.
        body.setText("<html><head><style>" + JIPipeDesktopMarkdownHtml.themeCss() + "</style></head><body>"
                + (content == null ? "" : JIPipeDesktopMarkdownHtml.toHtml(content)) + "</body></html>");
        remeasureAtWidth(body.getWidth());
        revalidate();
        repaint();
    }

    /**
     * Pins the pane's preferred size at the given width: the height is the
     * wrapped height measured at that width by a probe pane (see the class
     * Javadoc). A width below 2 means "not laid out yet": the stub stays and
     * the first layout (which fires the pane's resize listener) re-measures
     * at the real width.
     * <p>
     * The method ends with a layout pass mark of the row (see
     * {@link JIPipeDesktopAcpChatLogUI#markRowForLayout}): the resize event
     * that triggered this re-measure lands AFTER the layout pass that changed
     * the width, so the row's own preferred-size cache is stale until
     * invalidated (without it, a narrowed row clips its last lines and a
     * widened row keeps a blank band). The row itself is invalidated, not
     * only revalidated: revalidation propagates upwards only through VALID
     * ancestors, so a pending add or remove would stop it and the row would
     * never be laid out again (#1423).
     */
    private void remeasureAtWidth(int width) {
        if (width < 2) {
            measuredWidth = 0;
            body.setPreferredSize(new Dimension(PANE_INITIAL_PREF_WIDTH, 0));
        } else {
            int height = measureHeightInProbe(width);
            body.setPreferredSize(new Dimension(width, height));
            measuredWidth = width;
        }
        JIPipeDesktopAcpChatLogUI.markRowForLayout(this);
    }

    /**
     * Measures the height of the body's current HTML at the given width in a
     * detached probe pane: a fresh themed pane loads the same string and CSS
     * and is sized at the width (with a nominal seed height), and its
     * preferred height is the wrapped height at that width. The probe is
     * discarded after the measurement, so nothing leaks into the live pane.
     *
     * @param width the width to measure at, at least 2
     * @return the content height in pixels
     */
    private int measureHeightInProbe(int width) {
        JTextPane probe = JIPipeDesktopMarkdownHtml.createThemedPane();
        probe.setMargin(new Insets(0, 0, 0, 0));
        probe.setText(body.getText());
        probe.setSize(width, SEED_HEIGHT);
        return probe.getPreferredSize().height;
    }

    private static String iconName(JIPipeDesktopAcpChatLogEntry entry) {
        return entry.getIcon() != null && !entry.getIcon().isEmpty()
                ? entry.getIcon()
                : entry.getType().getIconName();
    }
}
