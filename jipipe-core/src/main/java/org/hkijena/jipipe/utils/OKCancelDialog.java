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

package org.hkijena.jipipe.utils;

import org.hkijena.jipipe.JIPipe;

import javax.swing.*;
import java.awt.*;

public class OKCancelDialog extends JDialog {
    private final String title;
    private final Component editor;
    private final String okLabel;
    private boolean cancelled = true;

    public OKCancelDialog(Component parent, String title, Component editor, String okLabel) {
        super(SwingUtilities.getWindowAncestor(parent));
        this.title = title;
        this.editor = editor;
        this.okLabel = okLabel;
        initialize();
    }

    public static boolean showDialog(Component parent, String title, Component editor, String okLabel, Dimension size) {
        OKCancelDialog dialog = new OKCancelDialog(parent, title, editor, okLabel);
        dialog.pack();
        dialog.setSize(size);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        return !dialog.isCancelled();
    }

    private void initialize() {
        setTitle(title);
        setModal(true);
        setIconImage(UIUtils.getJIPipeIcon128());
        // Deferred dispose on close (#1399): the JDialog default
        // (DISPOSE_ON_CLOSE) would dispose re-entrantly from the dialog's own
        // modal pump and corrupt the parent modal dialog's stacking.
        UIUtils.installDeferredDisposeOnClose(this);
        UIUtils.addEscapeListener(this);

        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(editor, BorderLayout.CENTER);

        JButton cancelButton = new JButton("Cancel", JIPipe.RESOURCES.getIcon16("actions/cancel.png"));
        cancelButton.addActionListener(e -> {
            cancelled = true;
            setVisible(false);
        });

        JButton okButton = new JButton(okLabel, JIPipe.RESOURCES.getIcon16("actions/checkmark.png"));
        okButton.addActionListener(e -> {
            cancelled = false;
            setVisible(false);
        });

        JPanel buttonPanel = UIUtils.boxHorizontal(Box.createHorizontalGlue(), cancelButton, okButton);
        buttonPanel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        getContentPane().add(buttonPanel, BorderLayout.SOUTH);
    }

    public boolean isCancelled() {
        return cancelled;
    }
}
