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

package org.hkijena.jipipe.api.parameters;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.JIPipeWorkbench;
import org.hkijena.jipipe.api.validation.JIPipeValidatable;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.api.validation.contexts.UnspecifiedValidationReportContext;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.commons.components.parameters.JIPipeDesktopParameterFormPanel;
import org.hkijena.jipipe.plugins.parameters.library.markup.MarkdownText;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * A default implementation of {@link JIPipeParameterGenerator} that shows all parameters of this {@link JIPipeParameterCollection}
 * in a dialog before generating the data. The dialog input is checked by the validation function.
 */
public abstract class DefaultJIPipeParameterGenerator extends AbstractJIPipeParameterCollection implements JIPipeParameterGenerator, JIPipeValidatable {

    @Override
    public <T> List<T> generate(JIPipeDesktopWorkbench workbench, Component parent, Class<T> klass) {
        Dialog dialog = new Dialog(SwingUtilities.getWindowAncestor(parent), workbench, this);
        dialog.setTitle("");
        dialog.setModal(true);
        dialog.pack();
        dialog.setSize(new Dimension(500, 400));
        dialog.setLocationRelativeTo(parent);
        // Deferred dispose on close (#1399): the JDialog default
        // (DISPOSE_ON_CLOSE) would dispose re-entrantly from the dialog's own
        // modal pump and corrupt the parent modal dialog's stacking.
        UIUtils.installDeferredDisposeOnClose(dialog);
        UIUtils.addEscapeListener(dialog);
        dialog.setVisible(true);

        if (dialog.cancelled)
            return null;
        else
            return generateAfterDialog(workbench, parent, klass);
    }

    @Override
    public void reportValidity(JIPipeValidationReportContext reportContext, JIPipeValidationReportSettings reportSettings, JIPipeValidationReport report, JIPipeProgressInfo progressInfo) {
    }

    /**
     * This function generates the values after the dialog was confirmed
     *
     * @param <T>    the generated class
     * @param parent the parent
     * @return the list of generated objects
     */
    public abstract <T> List<T> generateAfterDialog(JIPipeWorkbench workbench, Component parent, Class<T> klass);

    /**
     * Dialog around an {@link DefaultJIPipeParameterGenerator}
     */
    private static class Dialog extends JDialog {

        private final JIPipeDesktopWorkbench workbench;
        private final DefaultJIPipeParameterGenerator generator;
        private boolean cancelled = true;

        public Dialog(Window windowAncestor, JIPipeDesktopWorkbench workbench, DefaultJIPipeParameterGenerator generator) {
            super(windowAncestor);
            this.workbench = workbench;
            this.generator = generator;
            initialize();
        }

        private void initialize() {
            getContentPane().setLayout(new BorderLayout());
            getContentPane().add(new JIPipeDesktopParameterFormPanel(workbench, generator,
                    new MarkdownText("# " + generator.getName() + "\n\n" + generator.getDescription()),
                    JIPipeDesktopParameterFormPanel.WITH_SEARCH_BAR | JIPipeDesktopParameterFormPanel.WITH_SCROLLING), BorderLayout.CENTER);

            JPanel buttonPanel = new JPanel();
            buttonPanel.setLayout(new BoxLayout(buttonPanel, BoxLayout.X_AXIS));
            buttonPanel.add(Box.createHorizontalGlue());

            JButton cancelButton = new JButton("Cancel", JIPipe.RESOURCES.getIcon16("actions/cancel.png"));
            cancelButton.addActionListener(e -> {
                this.cancelled = true;
                this.setVisible(false);
            });
            buttonPanel.add(cancelButton);

            JButton confirmButton = new JButton("Generate", JIPipe.RESOURCES.getIcon16("actions/run-build.png"));
            confirmButton.addActionListener(e -> {
                JIPipeValidationReport report = new JIPipeValidationReport();
                generator.reportValidity(new UnspecifiedValidationReportContext(), JIPipeValidationReportSettings.DEFAULT, report, new JIPipeProgressInfo());
                if (!report.isEmpty()) {
                    UIUtils.showValidityReportDialog(workbench, this, report, "Invalid settings detected", "Please resolve the following issues:", true);
                    return;
                }
                this.cancelled = false;
                this.setVisible(false);
            });
            buttonPanel.add(confirmButton);

            getContentPane().add(buttonPanel, BorderLayout.SOUTH);
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }
}
