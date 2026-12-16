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

package org.hkijena.jipipe.plugins.parameters.ui.library;

import org.fife.ui.rsyntaxtextarea.AbstractTokenMaker;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.parameters.JIPipeDummyParameterCollection;
import org.hkijena.jipipe.api.parameters.JIPipeManualParameterAccess;
import org.hkijena.jipipe.desktop.api.JIPipeDesktopParameterEditorUI;
import org.hkijena.jipipe.desktop.commons.components.textfield.JIPipeDesktopDocumentChangeListener;
import org.hkijena.jipipe.plugins.expressions.*;
import org.hkijena.jipipe.plugins.parameters.library.primitives.ranges.IntegerRange;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import java.awt.*;
import java.lang.annotation.Annotation;

/**
 * Editor for {@link IntegerRange} (#1455): a compact summary button showing
 * the current range string (or the expression); clicking it opens a popup
 * holding the previous always-visible controls (expression toggle plus the
 * range/expression editor).
 */
public class JIPipeDesktopIntegerRangeParameterEditorUI extends JIPipeDesktopParameterEditorUI<IntegerRange> {

    private final JButton summaryButton;
    private final JPopupMenu popup = new JPopupMenu();
    private final JPanel popupContent = new JPanel(new BorderLayout(4, 0));
    private JToggleButton expressionModeToggle;
    private JTextField rangeStringEditor;
    private boolean isUpdating = false;

    public JIPipeDesktopIntegerRangeParameterEditorUI(InitializationParameters parameters) {
        super(IntegerRange.class, parameters);
        setLayout(new BorderLayout());
        summaryButton = UIUtils.createParameterButton("", null, e -> showPopup());
        summaryButton.setHorizontalAlignment(SwingConstants.LEFT);
        add(summaryButton, BorderLayout.CENTER);
        initialize();
        reload();
    }

    @Override
    public boolean isUILabelEnabled() {
        return true;
    }

    private void showPopup() {
        refreshSummaryButton();
        popupContent.setBorder(new EmptyBorder(8, 8, 8, 8));
        Dimension preferred = popupContent.getPreferredSize();
        popupContent.setPreferredSize(new Dimension(360, Math.max(44, preferred.height)));
        popup.removeAll();
        popup.add(popupContent);
        popup.pack();
        popup.show(summaryButton, 0, summaryButton.getHeight());
    }

    private void refreshSummaryButton() {
        IntegerRange rangeString = getParameter();
        String text = rangeString.isUseExpression() ? rangeString.getExpression().getExpression() : rangeString.getValue();
        summaryButton.setText(text == null || text.isEmpty() ? "Range" : text);
        summaryButton.setIcon(JIPipe.RESOURCES.getIcon16(rangeString.isUseExpression() ? "actions/insert-math-expression.png" : "actions/adjustlevels.png"));
        summaryButton.setToolTipText(rangeString.isUseExpression() ? "Range via expression: " + text : "Range: " + text);
    }

    private void initialize() {
        popupContent.setBorder(new EmptyBorder(8, 8, 8, 8));

        expressionModeToggle = new JToggleButton(JIPipe.RESOURCES.getIcon16("actions/insert-math-expression.png"));
        expressionModeToggle.setToolTipText("If enabled, use a math expression instead of a range string.");
        expressionModeToggle.addActionListener(e -> {
            IntegerRange rangeString = getParameter();
            rangeString.setUseExpression(expressionModeToggle.isSelected());
            setParameter(rangeString, true);
            refreshSummaryButton();
        });
//        UIUtils.makeFlat25x25(expressionModeToggle);
//        expressionModeToggle.setBorder(BorderFactory.createMatteBorder(1, 1, 1, 0, UIManager.getColor("Button.borderColor")));

        rangeStringEditor = new JTextField();
        rangeStringEditor.setFont(new Font(Font.MONOSPACED, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
        rangeStringEditor.getDocument().addDocumentListener(new JIPipeDesktopDocumentChangeListener() {
            @Override
            public void changed(DocumentEvent documentEvent) {
                if (!isUpdating) {
                    IntegerRange rangeString = getParameter();
                    if (!rangeString.isUseExpression()) {
                        rangeString.setValue(rangeStringEditor.getText());
                        checkParameter();
                        setParameter(rangeString, false);
                        refreshSummaryButton();
                    }
                }
            }
        });
    }

    @Override
    public void reload() {
        try {
            isUpdating = true;
            IntegerRange rangeString = getParameter();

            popupContent.removeAll();
            popupContent.add(expressionModeToggle, BorderLayout.WEST);
            expressionModeToggle.setSelected(rangeString.isUseExpression());
            if (rangeString.isUseExpression()) {
                JIPipeManualParameterAccess.Builder accessBuilder = JIPipeManualParameterAccess.builder()
                        .setSource(new JIPipeDummyParameterCollection())
                        .setFieldClass(JIPipeExpressionParameter.class)
                        .setGetter(rangeString::getExpression)
                        .addAnnotation(new IntegerRangeExpressionVariablesAnnotationImpl())
                        .setSetter(expression -> {
                            rangeString.setExpression((JIPipeExpressionParameter) expression);
                            setParameter(rangeString, false);
                            checkParameter();
                            refreshSummaryButton();
                        });
                // Forward variable declarations (e.g. annotations) from the surrounding parameter
                for (AddJIPipeExpressionParameterVariable variable : getParameterAccess().getAnnotationsOfType(AddJIPipeExpressionParameterVariable.class)) {
                    accessBuilder.addAnnotation(variable);
                }
                // Reuse the surrounding parameter tree, so the expression editor can find the node
                // and its variables (custom variables, project directories, annotations, ...)
                popupContent.add(JIPipe.getParameterTypes().createEditorInstance(accessBuilder.build(), getDesktopWorkbench(), getParameterTree(), null), BorderLayout.CENTER);
            } else {
                rangeStringEditor.setText(rangeString.getValue());
                popupContent.add(rangeStringEditor, BorderLayout.CENTER);
            }

            refreshSummaryButton();
            popupContent.revalidate();
            popupContent.repaint();
            revalidate();
            repaint();
            checkParameter();
        } finally {
            isUpdating = false;
        }
    }

    private void checkParameter() {
        IntegerRange rangeString = getParameter();
        try {
            if (!rangeString.isUseExpression()) {
                rangeString.getIntegers(0, 0, new JIPipeExpressionVariablesMap());
            }
            rangeStringEditor.setBorder(UIUtils.createControlBorder());
            rangeStringEditor.setToolTipText("Valid!");
        } catch (Exception e) {
            rangeStringEditor.setBorder(UIUtils.createControlErrorBorder());
            rangeStringEditor.setToolTipText("Invalid: " + e.getMessage());
        }
    }

    private static class IntegerRangeExpressionVariablesAnnotationImpl implements JIPipeExpressionParameterSettings {
        @Override
        public Class<? extends JIPipeExpressionVariablesInfo> variableSource() {
            return IntegerRange.VariablesInfo.class;
        }

        @Override
        public String hint() {
            return "";
        }

        @Override
        public boolean withoutEditorButton() {
            return false;
        }

        @Override
        public Class<? extends AbstractTokenMaker> tokenMaker() {
            return JIPipeExpressionEvaluatorSyntaxTokenMaker.class;
        }

        @Override
        public Class<? extends Annotation> annotationType() {
            return JIPipeExpressionParameterSettings.class;
        }
    }
}
