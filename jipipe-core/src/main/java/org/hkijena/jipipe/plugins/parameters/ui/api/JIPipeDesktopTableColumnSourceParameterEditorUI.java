/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichweite-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.plugins.parameters.ui.api;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.parameters.JIPipeParameterAccess;
import org.hkijena.jipipe.desktop.api.JIPipeDesktopParameterEditorUI;
import org.hkijena.jipipe.desktop.commons.components.textfield.JIPipeDesktopDocumentChangeListener;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameter;
import org.hkijena.jipipe.plugins.expressions.TableColumnSourceExpressionParameter;
import org.hkijena.jipipe.plugins.expressions.ui.JIPipeExpressionDesktopParameterEditorUI;
import org.hkijena.jipipe.plugins.parameters.api.pairs.JIPipePairParameterValueAccess;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import java.awt.*;
import java.util.Objects;

/**
 * Editor for {@link TableColumnSourceExpressionParameter} (#1455): a summary
 * button (mode icon + one-line summary) that opens a popup with the three
 * modes and the editor for the active one. Replaces the generic pair editor
 * for this parameter.
 * <p>
 * Every interaction writes immediately (no OK button); a mode switch keeps
 * the raw value string untouched. Legacy values (ExistingColumn/Generate)
 * render as the expression mode and only change when the user picks a mode.
 */
public class JIPipeDesktopTableColumnSourceParameterEditorUI extends JIPipeDesktopParameterEditorUI<TableColumnSourceExpressionParameter> {

    private static final String PLACEHOLDER = "Column name";

    private final JButton summaryButton;
    private final JPopupMenu popup = new JPopupMenu();
    private final JPanel popupContent = new JPanel();
    private final JRadioButton[] modeItems = new JRadioButton[TableColumnSourceExpressionParameter.TableSourceType.values().length];
    private final JPanel editorHost = new JPanel(new BorderLayout());
    private final JTextField plainNameField = new JTextField();
    /**
     * The embedded expression editor for the value; null in plain mode.
     */
    private JIPipeExpressionDesktopParameterEditorUI expressionEditor;
    private TableColumnSourceExpressionParameter.TableSourceType expressionEditorMode;
    private boolean suppressReload = false;

    public JIPipeDesktopTableColumnSourceParameterEditorUI(InitializationParameters parameters) {
        super(TableColumnSourceExpressionParameter.class, parameters);
        setLayout(new BorderLayout());
        summaryButton = UIUtils.createParameterButton(PLACEHOLDER, null, e -> showPopup());
        summaryButton.setHorizontalAlignment(SwingConstants.LEFT);
        add(summaryButton, BorderLayout.CENTER);
        initializePopup();
        reload();
    }

    @Override
    public boolean isUILabelEnabled() {
        return true;
    }

    private void initializePopup() {
        popupContent.setLayout(new BoxLayout(popupContent, BoxLayout.Y_AXIS));
        popupContent.setBorder(new EmptyBorder(8, 8, 8, 8));

        JLabel modeLabel = new JLabel("Mode");
        modeLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        modeLabel.setFont(modeLabel.getFont().deriveFont(Font.BOLD));
        popupContent.add(modeLabel);

        ButtonGroup modeGroup = new ButtonGroup();
        TableColumnSourceExpressionParameter.TableSourceType[] modes = TableColumnSourceExpressionParameter.TableSourceType.values();
        for (TableColumnSourceExpressionParameter.TableSourceType mode : modes) {
            // Plain JRadioButton rows (not nested menu items): regular
            // components inside the popup panel, per review finding F3.
            JRadioButton item = new JRadioButton(mode.toString(), modeIcon(mode));
            item.setOpaque(false);
            item.addActionListener(e -> setMode(mode));
            modeItems[mode.ordinal()] = item;
            modeGroup.add(item);
            item.setAlignmentX(Component.LEFT_ALIGNMENT);
            popupContent.add(item);
        }

        popupContent.add(Box.createVerticalStrut(6));
        JSeparator separator = new JSeparator();
        separator.setAlignmentX(Component.LEFT_ALIGNMENT);
        popupContent.add(separator);
        popupContent.add(Box.createVerticalStrut(6));

        JLabel valueLabel = new JLabel("Value");
        valueLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        valueLabel.setFont(valueLabel.getFont().deriveFont(Font.BOLD));
        popupContent.add(valueLabel);
        popupContent.add(Box.createVerticalStrut(4));

        plainNameField.getDocument().addDocumentListener(new JIPipeDesktopDocumentChangeListener() {
            @Override
            public void changed(DocumentEvent documentEvent) {
                if (suppressReload) {
                    return;
                }
                TableColumnSourceExpressionParameter parameter = getParameter();
                if (!Objects.equals(parameter.getValue().getExpression(), plainNameField.getText())) {
                    parameter.getValue().setExpression(plainNameField.getText());
                    setParameter(parameter, false);
                    refreshSummaryButton();
                }
            }
        });

        editorHost.setAlignmentX(Component.LEFT_ALIGNMENT);
        popupContent.add(editorHost);
    }

    private static Icon modeIcon(TableColumnSourceExpressionParameter.TableSourceType mode) {
        switch (mode) {
            case ColumnName:
                return JIPipe.RESOURCES.getIcon16("actions/eye-dropper.png");
            case ExistingColumn:
                return JIPipe.RESOURCES.getIcon16("actions/insert-math-expression.png");
            case Generate:
            default:
                return JIPipe.RESOURCES.getIcon16("actions/gnumeric-column-add.png");
        }
    }

    private void setMode(TableColumnSourceExpressionParameter.TableSourceType mode) {
        TableColumnSourceExpressionParameter parameter = getParameter();
        if (parameter.getKey() == mode) {
            return;
        }
        parameter.setKey(mode);
        setParameter(parameter, true);
        refreshModeItems();
        rebuildEditorHost();
        refreshSummaryButton();
    }

    private TableColumnSourceExpressionParameter.TableSourceType currentMode() {
        TableColumnSourceExpressionParameter parameter = getParameter();
        return parameter != null ? parameter.getKey() : TableColumnSourceExpressionParameter.TableSourceType.ColumnName;
    }

    private void showPopup() {
        rebuildEditorHost();
        refreshModeItems();
        refreshSummaryButton();
        int popupWidth = Math.max(320, getWidth());
        popupContent.setPreferredSize(new Dimension(popupWidth, popupContent.getPreferredSize().height));
        popup.removeAll();
        popup.add(popupContent);
        popup.pack();
        popup.show(summaryButton, 0, summaryButton.getHeight());
    }

    private void refreshModeItems() {
        TableColumnSourceExpressionParameter.TableSourceType mode = currentMode();
        for (TableColumnSourceExpressionParameter.TableSourceType sourceType : TableColumnSourceExpressionParameter.TableSourceType.values()) {
            modeItems[sourceType.ordinal()].setSelected(sourceType == mode);
        }
    }

    /**
     * Rebuilds the editor area for the current mode: a plain text field for
     * ColumnName, or the embedded expression editor for the other modes.
     * The embedded editor is created once per mode (not per popup open);
     * an explicit rebuild disposes the previous instance.
     */
    private void rebuildEditorHost() {
        TableColumnSourceExpressionParameter.TableSourceType mode = currentMode();
        if (expressionEditor != null && expressionEditorMode == mode) {
            return;
        }
        suppressReload = true;
        try {
            if (expressionEditor != null) {
                expressionEditor.dispose();
                expressionEditor = null;
            }
            editorHost.removeAll();
            if (mode == TableColumnSourceExpressionParameter.TableSourceType.ColumnName) {
                plainNameField.setText(getParameter().getValue().getExpression());
                editorHost.add(plainNameField, BorderLayout.CENTER);
                expressionEditorMode = null;
            } else {
                JIPipePairParameterValueAccess<TableColumnSourceExpressionParameter.TableSourceType, JIPipeExpressionParameter> valueAccess =
                        new SummaryRefreshingValueAccess(getParameterAccess(), getParameter());
                expressionEditor = (JIPipeExpressionDesktopParameterEditorUI) JIPipe.getParameterTypes().createEditorInstance(
                        valueAccess, getDesktopWorkbench(), getParameterTree(), null);
                expressionEditorMode = mode;
                editorHost.add(expressionEditor, BorderLayout.CENTER);
            }
            editorHost.revalidate();
            editorHost.repaint();
        } finally {
            suppressReload = false;
        }
        refreshSummaryButton();
    }

    /**
     * Pair value access that refreshes the summary button after every write,
     * so the collapsed display tracks expression edits live (the pair access
     * fires no parameter event, per review finding F4).
     */
    private class SummaryRefreshingValueAccess extends JIPipePairParameterValueAccess<TableColumnSourceExpressionParameter.TableSourceType, JIPipeExpressionParameter> {
        public SummaryRefreshingValueAccess(JIPipeParameterAccess parent, TableColumnSourceExpressionParameter pair) {
            super(parent, pair);
        }

        @Override
        public <T> boolean set(T value) {
            boolean result = super.set(value);
            if (!suppressReload) {
                refreshSummaryButton();
            }
            return result;
        }
    }

    private void refreshSummaryButton() {
        TableColumnSourceExpressionParameter parameter = getParameter();
        TableColumnSourceExpressionParameter.TableSourceType mode = parameter.getKey();
        String raw = parameter.getValue().getExpression();
        String summary;
        if (mode == TableColumnSourceExpressionParameter.TableSourceType.ColumnName) {
            summary = raw == null || raw.isEmpty() ? PLACEHOLDER : truncate(raw);
        } else {
            summary = raw == null || raw.isEmpty() ? "(empty expression)" : truncate(raw);
        }
        summaryButton.setText(summary);
        summaryButton.setIcon(modeIcon(mode));
        summaryButton.setToolTipText(mode.toString() + ": " + (raw == null ? "" : raw));
    }

    /**
     * Truncates the summary to the button's available width, measured with
     * the button's actual font metrics (AGENTS.md: never assume text sizes).
     */
    private String truncate(String text) {
        FontMetrics metrics = summaryButton.getFontMetrics(summaryButton.getFont());
        int available = summaryButton.getWidth() - 24;
        if (available <= 0) {
            available = metrics.stringWidth(PLACEHOLDER) * 2;
        }
        if (metrics.stringWidth(text) <= available) {
            return text;
        }
        String ellipsis = "…";
        int ellipsisWidth = metrics.stringWidth(ellipsis);
        String candidate = text;
        while (candidate.length() > 0 && metrics.stringWidth(candidate) + ellipsisWidth > available) {
            candidate = candidate.substring(0, candidate.length() - 1);
        }
        return candidate + ellipsis;
    }

    @Override
    public void reload() {
        if (suppressReload) {
            return;
        }
        refreshSummaryButton();
        refreshModeItems();
        if (currentMode() == TableColumnSourceExpressionParameter.TableSourceType.ColumnName) {
            String expression = getParameter().getValue().getExpression();
            if (!Objects.equals(plainNameField.getText(), expression)) {
                plainNameField.setText(expression);
            }
        } else if (expressionEditor != null) {
            expressionEditor.reload();
        }
    }
}
