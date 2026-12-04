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

package org.hkijena.jipipe.desktop.app.history;

import org.hkijena.jipipe.api.history.JIPipeHistoryEntry;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;
import org.hkijena.jipipe.utils.StringUtils;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.Function;

/**
 * Renderer for {@link JIPipeHistoryJournalSnapshot}: the entry's date, name, and description,
 * plus the per-action delta summary lines the owner supplies. A pending entry has no delta
 * yet and renders a pending marker instead.
 * <p>
 * Summary convention: the rows render the entry's delta in its FORWARD (redo) direction -
 * the direction a redo re-applies, which matches the dock's listing of undone entries. For a
 * "Restore to ..." row the stored delta is the jump's inverse, so its forward direction is
 * the jump BACK to the pre-restore state: the lines describe what a redo of the restore
 * would do, not what the user just watched the restore do.
 */
public class JIPipeDesktopHistorySnapshotListCellRenderer extends JPanel implements ListCellRenderer<JIPipeHistoryJournalSnapshot> {

    /**
     * The maximum number of summary lines rendered in a row; a longer summary ends with an
     * "and N more changes" line and travels in full with the row tooltip.
     */
    private static final int MAX_SUMMARY_LINES = 4;

    private final Function<JIPipeHistoryJournalSnapshot, List<String>> summaryProvider;
    private JLabel snapshotIcon;
    private JLabel dateLabel;
    private JLabel nameLabel;
    private JLabel descriptionLabel;
    private JPanel summaryPanel;

    /**
     * Creates a new renderer.
     *
     * @param summaryProvider provides the delta summary lines of an entry, or null to render
     *                        no summaries
     */
    public JIPipeDesktopHistorySnapshotListCellRenderer(Function<JIPipeHistoryJournalSnapshot, List<String>> summaryProvider) {
        this.summaryProvider = summaryProvider;
        setOpaque(true);
        setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        initialize();
    }

    private void initialize() {
        setLayout(new GridBagLayout());
        snapshotIcon = new JLabel();
        nameLabel = new JLabel();
        dateLabel = new JLabel();
        descriptionLabel = new JLabel();
        descriptionLabel.setForeground(Color.GRAY);
        summaryPanel = new JPanel();
        summaryPanel.setLayout(new BoxLayout(summaryPanel, BoxLayout.Y_AXIS));
        summaryPanel.setOpaque(false);

        add(snapshotIcon, new GridBagConstraints() {
            {
                gridx = 0;
                gridy = 0;
                insets = new Insets(0, 4, 0, 4);
            }
        });
        add(dateLabel, new GridBagConstraints() {
            {
                gridx = 1;
                gridy = 0;
                fill = HORIZONTAL;
                weightx = 1;
            }
        });
        add(nameLabel, new GridBagConstraints() {
            {
                gridx = 1;
                gridy = 1;
                fill = HORIZONTAL;
                weightx = 1;
            }
        });
        add(descriptionLabel, new GridBagConstraints() {
            {
                gridx = 1;
                gridy = 2;
                fill = HORIZONTAL;
                weightx = 1;
            }
        });
        add(summaryPanel, new GridBagConstraints() {
            {
                gridx = 1;
                gridy = 3;
                fill = HORIZONTAL;
                weightx = 1;
            }
        });
    }

    @Override
    public Component getListCellRendererComponent(JList<? extends JIPipeHistoryJournalSnapshot> list, JIPipeHistoryJournalSnapshot snapshot, int index, boolean isSelected, boolean cellHasFocus) {

        setFont(list.getFont());
        summaryPanel.removeAll();
        setToolTipText(null);

        if (snapshot != null) {
            dateLabel.setText(StringUtils.formatDateTime(snapshot.getCreationTime()));
            nameLabel.setText(snapshot.getName());
            snapshotIcon.setIcon(snapshot.getIcon());
            if (snapshot instanceof JIPipeHistoryEntry entry && entry.isPending()) {
                // A pending entry has no delta yet: the row shows the name only, marked pending
                descriptionLabel.setText("pending");
                descriptionLabel.setFont(descriptionLabel.getFont().deriveFont(Font.ITALIC));
            } else {
                descriptionLabel.setText(snapshot.getDescription());
                descriptionLabel.setFont(descriptionLabel.getFont().deriveFont(Font.PLAIN));
                addSummaryLines(snapshot);
            }
        } else {
            dateLabel.setText("<Null>");
            nameLabel.setText("<Null>");
            descriptionLabel.setText("<Null>");
        }

        if (isSelected) {
            setBackground(UIManager.getColor("List.selectionBackground"));
        } else {
            setBackground(UIManager.getColor("List.background"));
        }
        // Force a synchronous re-layout with freshly measured sizes: JLabel.setText only
        // queues an async revalidate, and CellRendererPane's validate() no-ops on a
        // still-valid container, so the row would render the PREVIOUS row's bounds
        invalidate();
        validate();
        return this;
    }

    /**
     * Renders the entry's delta summary lines: up to {@link #MAX_SUMMARY_LINES} of them,
     * then a count line, with the full summary in the row tooltip.
     */
    private void addSummaryLines(JIPipeHistoryJournalSnapshot snapshot) {
        List<String> lines = summaryProvider != null ? summaryProvider.apply(snapshot) : List.of();
        if (lines.isEmpty()) {
            return;
        }
        int shown = Math.min(lines.size(), MAX_SUMMARY_LINES);
        for (int i = 0; i < shown; i++) {
            summaryPanel.add(summaryLineLabel(lines.get(i), false));
        }
        if (lines.size() > shown) {
            summaryPanel.add(summaryLineLabel("and " + (lines.size() - shown) + " more changes", true));
        }
        setToolTipText(String.join("\n", lines));
    }

    private JLabel summaryLineLabel(String text, boolean italic) {
        JLabel label = new JLabel(text);
        label.setForeground(Color.GRAY);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (italic) {
            label.setFont(label.getFont().deriveFont(Font.ITALIC));
        }
        return label;
    }
}
