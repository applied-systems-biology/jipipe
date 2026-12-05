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

package org.hkijena.jipipe;

import net.imagej.ImageJ;
import org.hkijena.jipipe.api.JIPipeApplicationIdentity;
import org.hkijena.jipipe.api.notifications.JIPipeNotification;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.service.JIPipeService;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.api.validation.contexts.UnspecifiedValidationReportContext;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopDummyWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow;
import org.hkijena.jipipe.desktop.commons.components.app.JIPipeDesktopSplashScreen;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.desktop.commons.notifications.JIPipeDesktopWorkbenchNotificationInboxUI;
import org.hkijena.jipipe.plugins.settings.application.JIPipeExtensionApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeNotificationUIApplicationSettings;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.scijava.Context;
import org.scijava.command.Command;
import org.scijava.plugin.Parameter;
import org.scijava.plugin.Plugin;
import org.scijava.plugin.PluginService;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;
import java.util.List;

/**
 * Command that runs the GUI
 */
@Plugin(type = Command.class, menuPath = "Plugins>JIPipe>JIPipe GUI")
public class JIPipeGUICommand implements Command {

    @Parameter
    private PluginService pluginService;

    @Parameter
    private Context context;

    /**
     * The display mode (work item #1372): stable, volvox or explicit.
     * Jaunch passes {@code --display-mode=...}. When missing, a stamped
     * build defaults to stable and an unstamped build to dev.
     */
    @Parameter(label = "Display mode", choices = {"stable", "volvox", "explicit"}, required = false)
    private String displayMode;

    /**
     * @param args ignored
     */
    public static void main(final String... args) {
        final ImageJ ij = new ImageJ();
//        ij.ui().showUI();
        SwingUtilities.invokeLater(() -> ij.command().run(JIPipeGUICommand.class, true));
    }

    @Override
    public void run() {
        // The display mode must be applied before anything accesses the
        // profile directory (work item #1372).
        if (!org.hkijena.jipipe.utils.StringUtils.isNullOrEmpty(displayMode)) {
            JIPipeApplicationIdentity.apply(
                    JIPipeApplicationIdentity.parseMode(displayMode));
        }

        // Update look & feel
        ThemeUtils.applyThemeFromSettings();
        if (!JIPipe.isInstantiated()) {
            SwingUtilities.invokeLater(() -> JIPipeDesktopSplashScreen.getInstance().showSplash(context));
        }

        // Check java dependencies
        if (!checkJavaDependencies()) {
            SwingUtilities.invokeLater(() -> JIPipeDesktopSplashScreen.getInstance().hideSplash());
            if (!JIPipeDesktopDialogs.confirm(null,
                    "Missing dependencies",
                    "JIPipe has detected that you might miss some essential files. Please " +
                            "ensure that you installed following dependencies:\nGuava\nFlexMark\nJackson\nJGraphT\nOpenHTMLToPDF\nMSLinks\nApache Commons\nFontBox\nPDFBox\nAutoLink \n\n" +
                            "Do you want to continue anyway?")) {
                return;
            }
            SwingUtilities.invokeLater(() -> JIPipeDesktopSplashScreen.getInstance().showSplash(context));
        }

        // Run registration
        JIPipeExtensionApplicationSettings extensionSettings = JIPipeExtensionApplicationSettings.getInstanceFromRaw();
        JIPipeInitializationReport initializationReport;
        try {
            if (JIPipe.getInstance() == null) {
                JIPipeService service = JIPipe.createInstance(context);
                JIPipeDesktopSplashScreen.getInstance().setService(service);
                service.ensureInitialized(); // Trigger manual initialization
                initializationReport = service.getInitializationReport();
            } else {
                initializationReport = JIPipe.getInstance().getInitializationReport();
            }
        } catch (Exception e) {
            e.printStackTrace();
            if (!extensionSettings.isSilent()) {
                UIUtils.showErrorDialog(new JIPipeDesktopDummyWorkbench(), null, e);
            }
            return;
        }

        // Resolve missing ImageJ dependencies
        if (!extensionSettings.isSilent()) {
            SwingUtilities.invokeLater(() -> {
                JIPipeValidationReport report = new JIPipeValidationReport();
                initializationReport.reportValidity(new UnspecifiedValidationReportContext(), JIPipeValidationReportSettings.DEFAULT, report, JIPipe.getInstance().getProgressInfo());
                if (!report.isValid()) {
                    UIUtils.showValidityReportDialog(new JIPipeDesktopDummyWorkbench(), null, report, "JIPipe plugins registry", "Issues were detected during the initialization of certain extensions. " +
                            "Please review the following items. Close the window to ignore the messages and load JIPipe. " +
                            "Some issues may also be caused by missing/broken ImageJ plugins. You can repair issues related to ImageJ by starting the ImageJ updater (ImageJ: Help > Update, JIPipe: Plugins > ImageJ plugins)", false);
                }
            });
        }

        // Run application
        SwingUtilities.invokeLater(() -> {
            ToolTipManager.sharedInstance().setDismissDelay(Integer.MAX_VALUE);
            ToolTipManager.sharedInstance().setInitialDelay(1000);
            JIPipeDesktopProjectWindow window = JIPipeDesktopProjectWindow.newWindow(getContext(),
                    JIPipeDesktopProjectWindow.getDefaultTemplateProject(),
                    true,
                    true);

            // Open any projects that were scheduled to be opened
            JIPipeDesktop.doOpenProjectOnLoad(window);

            // Show notifications
            if (JIPipeNotificationUIApplicationSettings.getInstance().isShowNotificationsAfterFirstStart()) {
                if (!JIPipeNotificationInbox.getInstance().hasNotifications()) {
                    SwingUtilities.invokeLater(() -> {
                        for (JIPipeNotification notification : JIPipeNotificationInbox.getInstance().getNotifications()) {
                            JIPipe.getInstance().getProgressInfo().log("Notification was triggered: " + notification.toString());
                        }

                        JIPipeDesktopWorkbenchNotificationInboxUI inboxUI = new JIPipeDesktopWorkbenchNotificationInboxUI(window.getProjectWorkbench());

                        if (!inboxUI.isHasNotifications()) {
                            return;
                        }

                        JFrame frame = new JFrame();
                        frame.setTitle(UIUtils.getWindowTitle("Notifications"));
                        frame.setIconImage(UIUtils.getJIPipeIcon128());


                        JPanel panel = new JPanel(new BorderLayout());
                        panel.add(inboxUI, BorderLayout.CENTER);

                        JCheckBox showMessageCheckbox = new JCheckBox("Show notifications on JIPipe startup");
                        showMessageCheckbox.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
                        showMessageCheckbox.setSelected(true);
                        showMessageCheckbox.addActionListener(e -> JIPipeNotificationUIApplicationSettings.getInstance().setShowNotificationsAfterFirstStart(showMessageCheckbox.isSelected()));
                        panel.add(showMessageCheckbox, BorderLayout.SOUTH);

                        JIPipeNotificationInbox.getInstance().getUpdatedEventEmitter().subscribeLambda((emitter, event) -> {
                            if (JIPipeNotificationInbox.getInstance().isEmpty()) {
                                frame.setVisible(false);
                            }
                        });

                        frame.setContentPane(panel);

                        frame.pack();
                        frame.setSize(new Dimension(1024, 768));
                        frame.setLocationRelativeTo(null);
                        frame.setVisible(true);
                    });
                }
            }
        });
    }

    private boolean checkJavaDependencies() {
        List<String> classesToTest = Arrays.asList("com.google.common.base.Charsets",
                "com.google.common.io.Resources",
                "com.google.common.collect.BiMap",
                "com.google.common.collect.HashBiMap",
                "com.google.common.collect.ImmutableBiMap",
                "com.google.common.collect.ImmutableList",
                "com.google.common.collect.ImmutableSet",
                "com.google.common.eventbus.EventBus",
                "com.google.common.eventbus.Subscribe",
                "com.vladsch.flexmark.ext.autolink.AutolinkExtension",
                "com.vladsch.flexmark.ext.tables.TablesExtension",
                "com.vladsch.flexmark.ext.toc.TocExtension",
                "com.vladsch.flexmark.html.HtmlRenderer",
                "com.vladsch.flexmark.parser.Parser",
                "com.vladsch.flexmark.util.ast.Node",
                "com.vladsch.flexmark.util.data.MutableDataHolder",
                "com.vladsch.flexmark.util.data.MutableDataSet",
                "com.fasterxml.jackson.core.JsonGenerator",
                "com.fasterxml.jackson.core.JsonParser",
                "com.fasterxml.jackson.core.JsonProcessingException",
                "com.fasterxml.jackson.databind.DeserializationContext",
                "com.fasterxml.jackson.databind.JsonDeserializer",
                "com.fasterxml.jackson.databind.JsonNode",
                "com.fasterxml.jackson.databind.JsonSerializer",
                "com.fasterxml.jackson.databind.SerializerProvider",
                "com.fasterxml.jackson.databind.annotation.JsonDeserialize",
                "com.fasterxml.jackson.databind.annotation.JsonSerialize",
                "org.jgrapht.Graph",
                "org.jgrapht.alg.cycle.CycleDetector",
                "org.jgrapht.graph.DefaultDirectedGraph",
                "org.jgrapht.traverse.GraphIterator",
                "org.jgrapht.traverse.TopologicalOrderIterator",
                "com.openhtmltopdf.pdfboxout.PdfBoxImage",
                "com.openhtmltopdf.bidi.support.ICUBreakers",
                "mslinks.ShellLink",
                "org.apache.commons.io.FileUtils",
                "org.apache.commons.lang.SystemUtils",
                "org.apache.fontbox.FontBoxFont",
                "org.apache.pdfbox.rendering.PDFRenderer",
                "org.nibor.autolink.Autolink");
        boolean success = true;
        for (String klass : classesToTest) {
            try {
                Class.forName(klass);
            } catch (NoClassDefFoundError | ClassNotFoundException e) {
                e.printStackTrace();
                System.err.println("Failed to find class: " + klass + ". Are all dependencies installed?");
                success = false;
            }
        }
        return success;
    }

    /**
     * @return The context
     */
    public Context getContext() {
        return context;
    }
}
