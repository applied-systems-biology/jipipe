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

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.fife.ui.rtextarea.SearchContext;
import org.fife.ui.rtextarea.SearchEngine;
import org.fife.ui.rtextarea.SearchResult;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;

/**
 * The find and replace bar of the large code editors (#1124): a compact
 * non-modal bar above the editor, driven by RSTA's {@link SearchEngine}
 * (with wrap-around and mark-all). Opened with Ctrl+F or the editor popup.
 */
public class JIPipeDesktopCodeEditorFindBar extends JPanel {

    private final RSyntaxTextArea textArea;
    private final JTextField searchField = new JTextField(16);
    private final JTextField replaceField = new JTextField(16);
    private final JToggleButton matchCaseToggle = new JToggleButton("Aa");
    private final JToggleButton regexToggle = new JToggleButton(".*");
    private final JLabel statusLabel = new JLabel(" ");

    public JIPipeDesktopCodeEditorFindBar(RSyntaxTextArea textArea) {
        this.textArea = textArea;
        setLayout(new GridBagLayout());
        setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, UIManager.getColor("Component.borderColor")));

        GridBagConstraints constraints = new GridBagConstraints();
        constraints.insets = new Insets(2, 4, 2, 2);
        constraints.gridy = 0;

        constraints.gridx = 0;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        add(searchField, constraints);

        constraints.weightx = 0;
        constraints.fill = GridBagConstraints.NONE;
        constraints.gridx = 1;
        add(createNavigationButton("<", () -> find(true)), constraints);

        constraints.gridx = 2;
        add(createNavigationButton(">", () -> find(false)), constraints);

        matchCaseToggle.setToolTipText("Match case");
        matchCaseToggle.setMargin(new Insets(1, 4, 1, 4));
        constraints.gridx = 3;
        add(matchCaseToggle, constraints);

        regexToggle.setToolTipText("Regular expression");
        regexToggle.setMargin(new Insets(1, 4, 1, 4));
        constraints.gridx = 4;
        add(regexToggle, constraints);

        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.ITALIC, (float) (statusLabel.getFont().getSize() - 1)));
        constraints.gridx = 5;
        add(statusLabel, constraints);

        JButton closeButton = createNavigationButton("x", this::close);
        constraints.gridx = 6;
        add(closeButton, constraints);

        constraints.gridy = 1;
        constraints.gridx = 0;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        add(replaceField, constraints);

        constraints.weightx = 0;
        constraints.fill = GridBagConstraints.NONE;
        constraints.gridx = 1;
        constraints.gridwidth = 2;
        add(createNavigationButton("Replace", this::replace), constraints);

        constraints.gridx = 3;
        constraints.gridwidth = 2;
        add(createNavigationButton("Replace all", this::replaceAll), constraints);
        constraints.gridwidth = 1;
    }

    private JButton createNavigationButton(String label, Runnable action) {
        JButton button = new JButton(label);
        button.setMargin(new Insets(1, 4, 1, 4));
        button.addActionListener(e -> action.run());
        return button;
    }

    /**
     * Opens the bar: shows it, selects the search text, focuses the field.
     */
    public void open() {
        setVisible(true);
        revalidate();
        searchField.selectAll();
        searchField.requestFocusInWindow();
    }

    private void close() {
        setVisible(false);
        revalidate();
        textArea.requestFocusInWindow();
    }

    private SearchContext buildContext(String searchFor) {
        SearchContext context = new SearchContext();
        context.setSearchFor(searchFor);
        context.setMatchCase(matchCaseToggle.isSelected());
        context.setRegularExpression(regexToggle.isSelected());
        context.setSearchWrap(true);
        context.setMarkAll(true);
        return context;
    }

    private void find(boolean forward) {
        String searchFor = searchField.getText();
        if (searchFor.isEmpty()) {
            statusLabel.setText(" ");
            return;
        }
        SearchContext context = buildContext(searchFor);
        context.setSearchForward(forward);
        SearchResult result = SearchEngine.find(textArea, context);
        statusLabel.setText(result.getMarkedCount() + " match" + (result.getMarkedCount() == 1 ? "" : "es"));
    }

    private void replace() {
        if (searchField.getText().isEmpty()) {
            return;
        }
        SearchContext context = buildContext(searchField.getText());
        context.setReplaceWith(replaceField.getText());
        context.setSearchForward(true);
        SearchResult result = SearchEngine.replace(textArea, context);
        statusLabel.setText(result.getMarkedCount() + " match" + (result.getMarkedCount() == 1 ? "" : "es"));
    }

    private void replaceAll() {
        if (searchField.getText().isEmpty()) {
            return;
        }
        SearchContext context = buildContext(searchField.getText());
        context.setReplaceWith(replaceField.getText());
        SearchResult result = SearchEngine.replaceAll(textArea, context);
        statusLabel.setText(result.getMarkedCount() + " replaced");
    }

    /**
     * Installs the Ctrl+F binding on the editor that toggles the bar (the
     * bar must be attached to a layout for the toggle to be visible).
     */
    public void installToggle(RSyntaxTextArea area) {
        area.getInputMap().put(KeyStroke.getKeyStroke("control pressed F"), "jipipe.find");
        area.getActionMap().put("jipipe.find", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent actionEvent) {
                if (isVisible()) {
                    close();
                } else {
                    open();
                }
            }
        });
    }
}
