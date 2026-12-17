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

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.fife.ui.rtextarea.SearchContext;
import org.fife.ui.rtextarea.SearchEngine;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;

import javax.swing.*;
import java.awt.*;
import java.util.Optional;

/**
 * The search-and-replace dialog of the large code editors (#1124): opened
 * from the editor toolbar's dedicated button, driven by RSTA's
 * {@link SearchEngine} (with wrap-around, mark-all, match-case and regular
 * expressions). The simple search lives in the toolbar; the dialog adds the
 * replace operations.
 */
public final class JIPipeDesktopCodeEditorFindReplaceDialog {

    private JIPipeDesktopCodeEditorFindReplaceDialog() {
    }

    /**
     * Shows the dialog for the editor.
     */
    public static void showDialog(RSyntaxTextArea area) {
        JTextField searchField = new JTextField(20);
        JTextField replaceField = new JTextField(20);
        JToggleButton matchCaseToggle = new JToggleButton("Match case");
        JToggleButton regexToggle = new JToggleButton("Regular expression");
        matchCaseToggle.setToolTipText("Only matches with equal character case");
        regexToggle.setToolTipText("The search text is a regular expression");

        JPanel content = new JPanel(new GridBagLayout());
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.insets = new Insets(2, 4, 2, 4);
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.gridx = 0;
        constraints.gridy = 0;
        content.add(new JLabel("Search:"), constraints);
        constraints.gridx = 1;
        constraints.weightx = 1;
        content.add(searchField, constraints);
        constraints.gridx = 2;
        constraints.weightx = 0;
        content.add(matchCaseToggle, constraints);
        constraints.gridx = 3;
        content.add(regexToggle, constraints);

        constraints.gridx = 0;
        constraints.gridy = 1;
        constraints.weightx = 0;
        content.add(new JLabel("Replace with:"), constraints);
        constraints.gridx = 1;
        constraints.gridwidth = 3;
        constraints.weightx = 1;
        content.add(replaceField, constraints);

        Button findButton = Button.custom("Find", JIPipe.RESOURCES.getIcon16("actions/edit-find.png")).asDefault();
        Button replaceButton = Button.custom("Replace");
        Button replaceAllButton = Button.custom("Replace all");

        Optional<Button> chosen = JIPipeDesktopDialogs.builder(area, "Search and replace")
                .content(content)
                .buttons(findButton, replaceButton, replaceAllButton)
                .show();
        if (chosen.isEmpty()) {
            return;
        }
        if (chosen.get() == findButton) {
            find(area, searchField.getText(), true, matchCaseToggle.isSelected(), regexToggle.isSelected());
        } else if (chosen.get() == replaceButton) {
            replace(area, searchField.getText(), replaceField.getText(), matchCaseToggle.isSelected(), regexToggle.isSelected(), false);
        } else if (chosen.get() == replaceAllButton) {
            replace(area, searchField.getText(), replaceField.getText(), matchCaseToggle.isSelected(), regexToggle.isSelected(), true);
        }
    }

    /**
     * The simple search of the toolbar: a case-insensitive literal search
     * with wrap-around and mark-all.
     */
    static void findSimple(RSyntaxTextArea area, String searchFor, boolean forward) {
        if (searchFor == null || searchFor.isEmpty()) {
            return;
        }
        find(area, searchFor, forward, false, false);
    }

    private static void find(RSyntaxTextArea area, String searchFor, boolean forward, boolean matchCase, boolean regex) {
        if (searchFor == null || searchFor.isEmpty()) {
            return;
        }
        SearchEngine.find(area, buildContext(searchFor, forward, matchCase, regex));
    }

    private static void replace(RSyntaxTextArea area, String searchFor, String replaceWith,
                                boolean matchCase, boolean regex, boolean all) {
        if (searchFor == null || searchFor.isEmpty()) {
            return;
        }
        SearchContext context = buildContext(searchFor, true, matchCase, regex);
        context.setReplaceWith(replaceWith == null ? "" : replaceWith);
        if (all) {
            SearchEngine.replaceAll(area, context);
        } else {
            SearchEngine.replace(area, context);
        }
    }

    private static SearchContext buildContext(String searchFor, boolean forward,
                                              boolean matchCase, boolean regex) {
        SearchContext context = new SearchContext();
        context.setSearchFor(searchFor);
        context.setMatchCase(matchCase);
        context.setRegularExpression(regex);
        context.setSearchForward(forward);
        context.setSearchWrap(true);
        context.setMarkAll(true);
        return context;
    }
}
