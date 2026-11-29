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

package org.hkijena.jipipe.desktop.app.datatable;

import org.hkijena.jipipe.api.annotation.JIPipeTextAnnotation;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.data.browser.JIPipeLocalDataTableBrowser;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.desktop.api.dataviewer.JIPipeDesktopDataViewerWindow;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.FlowLayout;
import java.util.List;

/**
 * The row jumper of the data viewer window (work item #1400): fills the popup menu of the
 * Row button with jump links into the currently displayed data table.
 * <p>
 * The menu is rebuilt whenever it is about to become visible (the ROI manager's
 * {@code reloadEditRoiMenu} pattern), so it always mirrors the current table. Its top section
 * holds the viewing controls: a "Show text annotations" check box (rows are labeled with their
 * text annotations) and a "Rows per page" text field that bounds the number of listed rows.
 * The remaining entries are the row links.
 * <p>
 * The two viewing choices are session-wide (static) so they survive the toolbar rebuilds of
 * the host window, which re-installs the jumper with a fresh button.
 */
public class JIPipeDesktopDataTableRowJumper {

    /**
     * The default value of the "Rows per page" control.
     */
    public static final int DEFAULT_PAGE_SIZE = 50;

    /**
     * The number of components that precede the row links in the menu: the check box, the
     * page size panel, and the separator in front of the links.
     */
    private static final int CONTROLS_COUNT = 3;

    /**
     * Whether the row links are labeled with the rows' text annotations. Session-wide by design;
     * see the class Javadoc.
     */
    private static boolean showTextAnnotations = true;

    /**
     * How many rows the menu lists at most. Session-wide by design; see the class Javadoc.
     */
    private static int pageSize = DEFAULT_PAGE_SIZE;

    private JIPipeDesktopDataViewerWindow window;

    /**
     * Returns the index of the slot within the node's output slots, or -1 when the node is null,
     * the slot is null, or the slot does not belong to the node. Used as the liveness guard for
     * the row jump menu: only slots that are still members of their node may be jumped to.
     *
     * @param node the node
     * @param slot the output slot
     * @return the zero-based index, or -1
     */
    public static int findOutputSlotIndex(JIPipeGraphNode node, JIPipeOutputDataSlot slot) {
        if (node == null || slot == null) {
            return -1;
        }
        for (int i = 0; i < node.getOutputSlots().size(); ++i) {
            if (node.getOutputSlots().get(i) == slot) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Returns how many rows the row jump menu lists.
     * <ul>
     *     <li>{@code rowCount <= 0} yields 0 (never a negative count).</li>
     *     <li>Ungrouped mode ({@code withGroupedRows == false}) yields at most
     *     {@code pageSize} rows.</li>
     *     <li>Grouped mode yields the number of groups, which is derived from the table's text
     *     annotation columns by the caller; this helper does not see the table, so it yields 0
     *     when there are no text annotations ({@code withTextAnnotations == false}) and ignores
     *     the page size.</li>
     * </ul>
     *
     * @param rowCount            the number of available rows
     * @param pageSize            the maximum number of listed rows (ungrouped mode)
     * @param withTextAnnotations whether text annotations are shown
     * @param withGroupedRows     whether the rows are grouped
     * @return the number of listed rows, never negative
     */
    public static int computeRowCount(int rowCount, int pageSize, boolean withTextAnnotations, boolean withGroupedRows) {
        if (rowCount <= 0) {
            return 0;
        }
        if (withGroupedRows) {
            // Grouped mode lists one entry per text-annotation group. The group count comes
            // from the table's annotation columns, which this helper does not receive, so a
            // table without text annotations has no groups to list. The page size does not
            // bound grouped entries.
            return 0;
        }
        return Math.max(0, Math.min(rowCount, pageSize));
    }

    /**
     * Installs the row jump menu on the window's Row button. The window does not expose its Row
     * button yet (work item #1400, task 5 adds {@code getRowButton()} and hosts the jumper at the
     * end of its toolbar rebuild), so this method currently finds no button and does nothing.
     *
     * @param window the data viewer window
     */
    public void install(JIPipeDesktopDataViewerWindow window) {
        // Task 5 provides JIPipeDesktopDataViewerWindow.getRowButton(); until then there is no
        // button to attach to. Task 5 calls install(window, rowButton) directly.
    }

    /**
     * Installs the row jump menu on the given Row button: attaches a popup menu that is refilled
     * every time it is shown. Must run on the EDT.
     *
     * @param window    the data viewer window
     * @param rowButton the Row button
     */
    public void install(JIPipeDesktopDataViewerWindow window, JButton rowButton) {
        this.window = window;
        JPopupMenu popupMenu = UIUtils.addPopupMenuToButton(rowButton);
        popupMenu.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                refillRowMenu(popupMenu);
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {

            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {

            }
        });
    }

    /**
     * Rebuilds the whole menu: the controls section, then the row links.
     *
     * @param menu the popup menu
     */
    private void refillRowMenu(JPopupMenu menu) {
        menu.removeAll();

        JCheckBox showAnnotationsCheckBox = new JCheckBox("Show text annotations");
        showAnnotationsCheckBox.setOpaque(false);
        showAnnotationsCheckBox.setSelected(showTextAnnotations);
        showAnnotationsCheckBox.addActionListener(e -> {
            showTextAnnotations = showAnnotationsCheckBox.isSelected();
            rebuildRowLinks(menu);
        });
        menu.add(showAnnotationsCheckBox);

        JTextField pageSizeTextField = new JTextField(String.valueOf(pageSize), 4);
        pageSizeTextField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                applyPageSize(menu, pageSizeTextField);
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                applyPageSize(menu, pageSizeTextField);
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                applyPageSize(menu, pageSizeTextField);
            }
        });
        JPanel pageSizePanel = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
        pageSizePanel.setOpaque(false);
        pageSizePanel.add(new JLabel("Rows per page"));
        pageSizePanel.add(pageSizeTextField);
        menu.add(pageSizePanel);

        menu.addSeparator();
        rebuildRowLinks(menu);
    }

    /**
     * Applies a valid page size from the text field and refreshes the row links. Invalid or
     * non-positive input keeps the current page size.
     *
     * @param menu              the popup menu
     * @param pageSizeTextField the text field
     */
    private void applyPageSize(JPopupMenu menu, JTextField pageSizeTextField) {
        try {
            int value = Integer.parseInt(pageSizeTextField.getText().trim());
            if (value > 0 && value != pageSize) {
                pageSize = value;
                rebuildRowLinks(menu);
            }
        } catch (NumberFormatException ignored) {
            // Incomplete input while typing keeps the current page size
        }
    }

    /**
     * Rebuilds only the row links section of the menu (everything after the controls). The
     * controls keep their state, so typing in the page size field does not lose focus.
     *
     * @param menu the popup menu
     */
    private void rebuildRowLinks(JPopupMenu menu) {
        while (menu.getComponentCount() > CONTROLS_COUNT) {
            menu.remove(CONTROLS_COUNT);
        }
        JIPipeDataTable table = getLocalDataTable();
        if (table == null || table.getRowCount() <= 0 || !isSlotAlive(table)) {
            JMenuItem noRowsItem = new JMenuItem("No rows");
            noRowsItem.setEnabled(false);
            menu.add(noRowsItem);
        } else {
            int rows = computeRowCount(table.getRowCount(), pageSize, showTextAnnotations, false);
            for (int i = 0; i < rows; ++i) {
                final int row = i;
                menu.add(UIUtils.createMenuItem(rowLabel(table, row), "Jumps to row " + (row + 1),
                        null, () -> jumpToRow(row)));
            }
        }
        menu.revalidate();
        menu.repaint();
    }

    /**
     * Returns the label of a row link: the row number, or the number followed by the row's text
     * annotations when they are shown and present.
     *
     * @param table the data table
     * @param row   the zero-based row index
     * @return the label
     */
    private String rowLabel(JIPipeDataTable table, int row) {
        StringBuilder label = new StringBuilder("Row ").append(row + 1);
        if (showTextAnnotations) {
            List<JIPipeTextAnnotation> annotations = table.getTextAnnotations(row);
            for (int i = 0; i < annotations.size(); ++i) {
                JIPipeTextAnnotation annotation = annotations.get(i);
                if (i == 0) {
                    label.append(": ");
                } else {
                    label.append(", ");
                }
                label.append(annotation.getName()).append("=").append(annotation.getValue());
            }
        }
        return label.toString();
    }

    /**
     * Returns the displayed local data table, or null if the window does not display one.
     *
     * @return the data table, or null
     */
    private JIPipeDataTable getLocalDataTable() {
        JIPipeLocalDataTableBrowser browser = window.getDataTableBrowser();
        if (browser == null) {
            return null;
        }
        return browser.getLocalDataTable();
    }

    /**
     * Returns whether the displayed table may be jumped to. An output slot must still belong to
     * its node's output slots. Tables that are no output slot carry no slot reference; the window
     * cannot reach their node from its public surface, so they are listed unguarded (task 5 wires
     * the full slot guard when it hosts the jumper).
     *
     * @param table the data table
     * @return true when the table is jumpable
     */
    private boolean isSlotAlive(JIPipeDataTable table) {
        if (table instanceof JIPipeOutputDataSlot) {
            JIPipeOutputDataSlot slot = (JIPipeOutputDataSlot) table;
            return findOutputSlotIndex(slot.getNode(), slot) >= 0;
        }
        return true;
    }

    /**
     * Jumps to the zero-based row. The window's public navigation entry point is 1-based; task 5
     * adds {@code goToDataRow(int)} and hosts the jumper, which then replaces this delegation.
     *
     * @param row the zero-based row index
     */
    private void jumpToRow(int row) {
        window.navigateToRow(row + 1);
    }
}
