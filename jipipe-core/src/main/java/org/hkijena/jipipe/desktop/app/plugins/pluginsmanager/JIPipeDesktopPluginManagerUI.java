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

package org.hkijena.jipipe.desktop.app.plugins.pluginsmanager;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeDependency;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.JIPipeImageJUpdateSiteDependency;
import org.hkijena.jipipe.JIPipePlugin;
import org.hkijena.jipipe.api.metadata.JIPipeAuthorMetadata;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.plugins.artifactsmanager.JIPipeDesktopApplyPluginManagerRun;
import org.hkijena.jipipe.desktop.app.running.JIPipeDesktopRunExecuteUI;
import org.hkijena.jipipe.desktop.app.running.queue.JIPipeDesktopRunnableQueueButton;
import org.hkijena.jipipe.desktop.commons.components.markup.JIPipeDesktopMarkdownReader;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.search.JIPipeDesktopSearchTextField;
import org.hkijena.jipipe.desktop.commons.components.validation.JIPipeDesktopMessagePanel;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.parameters.library.markup.MarkdownText;
import org.hkijena.jipipe.utils.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class JIPipeDesktopPluginManagerUI extends JIPipeDesktopWorkbenchPanel implements JIPipeRunnable.FinishedEventListener, JIPipeRunnable.InterruptedEventListener {

    private static final Logger logger = LoggerFactory.getLogger(JIPipeDesktopPluginManagerUI.class);

    /**
     * The bounded wait (ms) an orderly app-exit gives each project workbench's
     * ACP shutdown (off-EDT daemon thread) before continuing to the JVM halt.
     * Long enough for a mid-turn agent's SDK close to finish; short enough not
     * to hold the exit hostage to a wedged shutdown (the halt is the backstop).
     */
    private static final long EXIT_ACP_SHUTDOWN_JOIN_MILLIS = 2000L;

    private static JFrame CURRENT_WINDOW = null;
    private static boolean SHOW_RESTART_PROMPT;
    private final List<PluginEntry> pluginEntryList = new ArrayList<>();
    private final JList<PluginEntry> pluginEntryJList = new JList<>();
    private final JIPipeDesktopFormPanel propertyPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
    private final JCheckBox onlyNewToggle = new JCheckBox("Only new", false);
    private final JIPipeDesktopSearchTextField searchTextField = new JIPipeDesktopSearchTextField();
    private final JPanel managerPanel = new JPanel(new BorderLayout());
    private JScrollPane pluginsListScrollPane;

    public JIPipeDesktopPluginManagerUI(JIPipeDesktopWorkbench desktopWorkbench) {
        super(desktopWorkbench);
        initialize();
        loadAvailablePlugins();
        updatePluginsList();
        updateSelectionPanel();
        switchToManager();
        JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribe(this);
        JIPipeQueuedRunnableExecutor.getInstance().getInterruptedEventEmitter().subscribe(this);
    }

    public static void show(JIPipeDesktopWorkbench desktopWorkbench) {
        if (CURRENT_WINDOW != null) {
            CURRENT_WINDOW.toFront();
        } else {
            JFrame frame = new JFrame(UIUtils.getWindowTitle("Plugins"));
            frame.setIconImage(UIUtils.getJIPipeIcon128());
            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    super.windowClosing(e);
                    frame.setVisible(false);
                    frame.dispose();
                    CURRENT_WINDOW = null;
                }
            });
            frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
            frame.setContentPane(new JIPipeDesktopPluginManagerUI(desktopWorkbench));
            frame.pack();
            frame.setSize(1024, 768);
            frame.setLocationRelativeTo(desktopWorkbench.getWindow());
            frame.setVisible(true);
            CURRENT_WINDOW = frame;
        }

    }

    private void switchToManager() {
        removeAll();
        add(managerPanel, BorderLayout.CENTER);
        revalidate();
        repaint();
    }

    private void loadAvailablePlugins() {
        Set<String> newPlugins = new HashSet<>(JIPipe.getInstance().getPlugins().getNewPlugins());
        newPlugins.removeAll(JIPipe.getInstance().getPlugins().getSettings().getSilencedPlugins());
        if (!newPlugins.isEmpty()) {
            onlyNewToggle.setSelected(true);
        }
        for (JIPipePlugin plugin : JIPipe.getInstance().getPlugins().getKnownPluginsList()) {
            PluginEntry pluginEntry = new PluginEntry(plugin);
            pluginEntry.setNewPlugin(newPlugins.contains(plugin.getDependencyId()));
            pluginEntryList.add(pluginEntry);
        }
        pluginEntryList.sort(Comparator.comparing((PluginEntry entry) -> entry.getPlugin().isCorePlugin()).thenComparing((PluginEntry entry) -> entry.getPlugin().getMetadata().getName()));
        JIPipe.getInstance().getPlugins().dismissNewPlugins();
    }

    private void initialize() {
        setLayout(new BorderLayout());

        // Setup manager panel
        JToolBar toolbar = new JToolBar();
        toolbar.setFloatable(false);
        toolbar.add(searchTextField);
        searchTextField.addActionListener(e -> updatePluginsList());

        toolbar.add(Box.createHorizontalGlue());
        toolbar.add(onlyNewToggle);
        onlyNewToggle.setToolTipText("Only show newly available plugins");
        onlyNewToggle.addActionListener(e -> updatePluginsList());

        toolbar.add(new JIPipeDesktopRunnableQueueButton(getDesktopWorkbench()));
        managerPanel.add(toolbar, BorderLayout.NORTH);

        pluginsListScrollPane = new JScrollPane(pluginEntryJList);
        pluginsListScrollPane.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS);
        JIPipeDesktopSplitPane splitPane = new JIPipeDesktopSplitPane(JIPipeDesktopSplitPane.LEFT_RIGHT,
                pluginsListScrollPane,
                propertyPanel,
                new JIPipeDesktopSplitPane.DynamicSidebarRatio(350, false));
        managerPanel.add(splitPane, BorderLayout.CENTER);

        pluginEntryJList.setCellRenderer(new PluginEntryListCellRenderer());
        pluginEntryJList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                super.mouseClicked(e);
                if (e.getX() < 22) {
                    if (pluginEntryJList.getSelectedValue() != null) {
                        pluginEntryJList.getSelectedValue().setToggleInstallationStatus(!pluginEntryJList.getSelectedValue().isToggleInstallationStatus());
                        updatePluginsList();
                    }
                }

            }
        });
        pluginEntryJList.addListSelectionListener(e -> updateSelectionPanel());
    }

    private boolean hasChanges() {
        return pluginEntryList.stream().anyMatch(PluginEntry::isToggleInstallationStatus);
    }

    private void updateSelectionPanel() {
        propertyPanel.clear();

        // Look for the updater's update directory
        if (Files.exists(CoreImageJUtils.getImageJUpdaterRoot().resolve("update"))) {
            SHOW_RESTART_PROMPT = true;
        }

        if (SHOW_RESTART_PROMPT) {
            JIPipeDesktopMessagePanel messagePanel = new JIPipeDesktopMessagePanel();
            messagePanel.addMessage(JIPipeDesktopMessagePanel.MessageType.Warning,
                    "You need to restart ImageJ/JIPipe",
                    false,
                    false,
                    UIUtils.createButton("Close JIPipe", JIPipe.RESOURCES.getIcon16("actions/gtk-close.png"), this::closeImageJ));
            propertyPanel.addWideToForm(messagePanel);
            propertyPanel.addVerticalGlue();
            return;
        }

        if (hasChanges()) {
            JIPipeDesktopMessagePanel messagePanel = new JIPipeDesktopMessagePanel();
            messagePanel.addMessage(JIPipeDesktopMessagePanel.MessageType.Success,
                    "You have pending changes",
                    false,
                    false,
                    UIUtils.createButton("Revert", JIPipe.RESOURCES.getIcon16("actions/edit-undo.png"), this::revertChanges),
                    UIUtils.createButton("Apply", JIPipe.RESOURCES.getIcon16("actions/check.png"), this::applyChanges));
            propertyPanel.addWideToForm(messagePanel);
        }

        PluginEntry selectedValue = pluginEntryJList.getSelectedValue();
        if (selectedValue != null) {
            JIPipePlugin plugin = selectedValue.plugin;
            propertyPanel.addGroupHeader(plugin.getMetadata().getName(), plugin.getMetadata().getDescription().getHtml(), false, JIPipe.RESOURCES.getIcon16("actions/puzzle-piece.png"));
            if (plugin.isCorePlugin()) {
                propertyPanel.addToForm(new JLabel("Always active"), new JLabel("Status"));
            } else {
                if (!plugin.isActivated()) {
                    if (selectedValue.isToggleInstallationStatus()) {
                        propertyPanel.addToForm(UIUtils.createLeftAlignedButton("Mark for activation", JIPipe.RESOURCES.getIcon16("emblems/checkbox-checked.png"), () -> {
                            selectedValue.setToggleInstallationStatus(false);
                            updateSelectionPanel();
                            pluginEntryJList.repaint(50);
                        }), new JLabel("Status"));
                    } else {
                        propertyPanel.addToForm(UIUtils.createLeftAlignedButton("Mark for activation", JIPipe.RESOURCES.getIcon16("emblems/checkbox-unchecked.png"), () -> {
                            selectedValue.setToggleInstallationStatus(true);
                            updateSelectionPanel();
                            pluginEntryJList.repaint(50);
                        }), new JLabel("Status"));
                    }
                } else {
                    if (selectedValue.isToggleInstallationStatus()) {
                        propertyPanel.addToForm(UIUtils.createLeftAlignedButton("Keep activated", JIPipe.RESOURCES.getIcon16("emblems/checkbox-unchecked.png"), () -> {
                            selectedValue.setToggleInstallationStatus(false);
                            updateSelectionPanel();
                            pluginEntryJList.repaint(50);
                        }), new JLabel("Status"));
                    } else {
                        propertyPanel.addToForm(UIUtils.createLeftAlignedButton("Keep activated", JIPipe.RESOURCES.getIcon16("emblems/checkbox-checked.png"), () -> {
                            selectedValue.setToggleInstallationStatus(true);
                            updateSelectionPanel();
                            pluginEntryJList.repaint(50);
                        }), new JLabel("Status"));
                    }
                }
            }

            addAuthors(plugin.getMetadata().getAuthors(), "Plugin authors");
            addAuthors(plugin.getMetadata().getAcknowledgements(), "Acknowledgements");

            if (!StringUtils.isNullOrEmpty(plugin.getMetadata().getCitation())) {
                propertyPanel.addToForm(UIUtils.createBorderlessReadonlyTextPane(plugin.getMetadata().getCitation(), false),
                        new JLabel("Citation"));
            }
            for (String dependencyCitation : plugin.getMetadata().getDependencyCitations()) {
                propertyPanel.addToForm(UIUtils.createBorderlessReadonlyTextPane(dependencyCitation, false),
                        new JLabel("Also cite"));
            }
            propertyPanel.addToForm(UIUtils.createBorderlessReadonlyTextPane(plugin.getDependencyVersion(), false),
                    new JLabel("Version"));
            if (!StringUtils.isNullOrEmpty(plugin.getMetadata().getLicense())) {
                propertyPanel.addToForm(UIUtils.createBorderlessReadonlyTextPane(plugin.getMetadata().getLicense(), false),
                        new JLabel("License"));
            }
            for (JIPipeImageJUpdateSiteDependency updateSiteDependency : plugin.getAllImageJUpdateSiteDependencies()) {
                JButton button = UIUtils.createButton(updateSiteDependency.getName(), JIPipe.RESOURCES.getIcon16("apps/imagej.png"), () -> {

                });
                button.setHorizontalAlignment(SwingConstants.LEFT);
                JPopupMenu popupMenu = UIUtils.addPopupMenuToButton(button);
                popupMenu.add(UIUtils.createMenuItem("Show info", "Shows information about the update site", JIPipe.RESOURCES.getIcon16("actions/document-preview.png"), () -> {
                    showImageJUpdateSiteInfo(updateSiteDependency);
                }));
                propertyPanel.addToForm(button, new JLabel("ImageJ dependency"));
            }
        } else {
            propertyPanel.addGroupHeader("Plugins", "The JIPipe feature set can be extended with a variety of plugins. " +
                    "Select items on the left-hand side to show more information about a plugin.", false, JIPipe.RESOURCES.getIcon16("actions/help-info.png"));
        }

        propertyPanel.addVerticalGlue();
    }

    private void closeImageJ() {
        if (JIPipeDesktopDialogs.confirm(this, "Close ImageJ/JIPipe", "Do you really want to close ImageJ/JIPipe?\n" +
                "Please check if there are no running calculations and unsaved changes.")) {
            disposeProjectWindowsForExit();
            JIPipe.exitLater(0);
        }
    }

    /**
     * Disposes every open project workbench BEFORE the app exits, so the ACP
     * client's agent processes (owned per workbench, one per project window)
     * are shut down through the workbench dispose path and are not orphaned.
     * <p>
     * This runs on the EDT (the plugin manager's "Close JIPipe" is a button
     * action), so {@link JIPipeDesktopProjectWorkbench#dispose()} runs
     * synchronously. Its ACP shutdown is handed to a short-lived DAEMON thread
     * (off-EDT, so it cannot block the EDT), and this method then joins each
     * shutdown thread with a bounded wait so the agent processes are reaped
     * BEFORE {@link JIPipe#exitLater} schedules the JVM halt (the halt backstop
     * would otherwise cut a mid-turn agent's shutdown short, since the halt
     * timer is only 500 ms). The wait is bounded: a wedged shutdown gives up
     * after the bound and the halt is the backstop.
     */
    private void disposeProjectWindowsForExit() {
        for (JIPipeDesktopProjectWindow window : new ArrayList<>(JIPipeDesktopProjectWindow.getOpenWindows())) {
            JIPipeDesktopProjectWorkbench workbench = window.getProjectWorkbench();
            if (workbench == null) {
                continue;
            }
            try {
                workbench.dispose();
            } catch (RuntimeException e) {
                logger.warn("Disposing project workbench on exit failed: {}", e.toString(), e);
                continue;
            }
            // Join the workbench's ACP shutdown (off-EDT daemon thread) with a
            // bounded wait so the agent processes are reaped before the exit
            // halts the JVM. A mid-turn agent's SDK close can take a few
            // seconds; give it up to ~2 s, then continue (the halt is the
            // backstop).
            Thread shutdown = workbench.getAcpShutdownThread();
            if (shutdown != null) {
                try {
                    shutdown.join(EXIT_ACP_SHUTDOWN_JOIN_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void switchToRun(JIPipeRunnable run) {
        removeAll();
        add(new JIPipeDesktopRunExecuteUI(getDesktopWorkbench(), run));
        revalidate();
        repaint();
        SwingUtilities.invokeLater(() -> {
            JIPipeQueuedRunnableExecutor.getInstance().enqueue(run);
        });
    }

    private void showImageJUpdateSiteInfo(JIPipeImageJUpdateSiteDependency updateSiteDependency) {
        String message = "# " + updateSiteDependency.getName() + "\n\n" +
                "Description: " + updateSiteDependency.getDescription() + "\n\n" +
                "URL: " + updateSiteDependency.getUrl() + "\n\n" +
                "Maintainer: " + updateSiteDependency.getMaintainer();
        JIPipeDesktopMarkdownReader.showDialog(new MarkdownText(message), true, "Update site info", this, false);
    }

    private void addAuthors(JIPipeAuthorMetadata.List authors, String label) {
        if (!authors.isEmpty()) {
            JPanel authorsPanel = new JPanel(new GridLayout((int) Math.ceil(1.0 * authors.size() / 2), 2));
            authorsPanel.setLayout(new BoxLayout(authorsPanel, BoxLayout.Y_AXIS));
            for (JIPipeAuthorMetadata author : authors) {
                JButton button = UIUtils.createButton(author.toString(), JIPipe.RESOURCES.getIcon16("actions/im-user.png"), () -> {
                    JIPipeAuthorMetadata.openAuthorInfoWindow(getDesktopWorkbench().getWindow(), authors, author);
                });
                UIUtils.makeButtonFlat(button);
                authorsPanel.add(button);
            }
            propertyPanel.addToForm(authorsPanel, new JLabel(label));
        }
    }

    private void revertChanges() {
        for (PluginEntry pluginEntry : pluginEntryList) {
            pluginEntry.setToggleInstallationStatus(false);
        }
        repaint();
        updateSelectionPanel();
    }

    private void applyChanges() {
        // Collect plugins to install/uninstall
        Set<JIPipePlugin> pluginsToInstall = new HashSet<>();
        Set<JIPipePlugin> pluginsToUninstall = new HashSet<>();
        Set<String> pluginIdsNotFound = new HashSet<>();

        for (PluginEntry pluginEntry : pluginEntryList) {
            if (pluginEntry.isToggleInstallationStatus() && !pluginEntry.plugin.isCorePlugin()) {
                if (pluginEntry.plugin.isActivated()) {
                    pluginsToUninstall.add(pluginEntry.plugin);
                } else {
                    pluginsToInstall.add(pluginEntry.plugin);

                    // Get all dependencies and add them
                    for (JIPipeDependency dependency : pluginEntry.plugin.getAllDependencies()) {
                        JIPipePlugin pluginById = JIPipe.getInstance().getPlugins().getKnownPluginById(dependency.getDependencyId());
                        if (pluginById != null) {
                            if (!pluginById.isCorePlugin() && !pluginById.isActivated()) {
                                pluginsToInstall.add(pluginById);
                            }
                        } else {
                            pluginIdsNotFound.add(dependency.getDependencyId());
                        }
                    }

                }
            }
        }

        pluginsToInstall.removeAll(pluginsToUninstall);

        // Collect ImageJ update sites
        Map<String, JIPipeImageJUpdateSiteDependency> updateSiteDependencies = new HashMap<>();
        for (JIPipePlugin plugin : pluginsToInstall) {
            for (JIPipeImageJUpdateSiteDependency updateSiteDependency : plugin.getAllImageJUpdateSiteDependencies()) {
                updateSiteDependencies.put(updateSiteDependency.getName(), updateSiteDependency);
            }
        }

        // Create form
        Insets insets = new Insets(2, 2, 2, 2);
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
        if (!pluginsToInstall.isEmpty()) {
            formPanel.addGroupHeader("The following plugins will be activated", JIPipe.RESOURCES.getIcon16("status/package-install.png"));
            pluginsToInstall.stream().sorted(Comparator.comparing((JIPipePlugin plugin) -> plugin.getMetadata().getName())).forEach((JIPipePlugin plugin) -> {
                createPluginInfoEntry(plugin, insets, formPanel);
            });
        }
        if (!pluginsToUninstall.isEmpty()) {
            formPanel.addGroupHeader("The following plugins will be deactivated", JIPipe.RESOURCES.getIcon16("status/package-remove.png"));
            pluginsToUninstall.stream().sorted(Comparator.comparing((JIPipePlugin plugin) -> plugin.getMetadata().getName())).forEach((JIPipePlugin plugin) -> {
                createPluginInfoEntry(plugin, insets, formPanel);
            });
        }
        if (!pluginIdsNotFound.isEmpty()) {
            formPanel.addGroupHeader("The following plugins could not be found", JIPipe.RESOURCES.getIcon16("status/package-broken.png"));
        }
        if (!updateSiteDependencies.isEmpty()) {
            formPanel.addGroupHeader("Please ensure that the following ImageJ update sites (Plugins > ImageJ plugins) are activated", JIPipe.RESOURCES.getIcon16("emblems/warning.png"));
            for (String name : updateSiteDependencies.keySet()) {
                formPanel.addWideToForm(new JLabel(updateSiteDependencies.get(name).getName() + " (" + updateSiteDependencies.get(name).getUrl() + ")", JIPipe.RESOURCES.getIcon16("apps/imagej.png"), JLabel.LEFT));
            }
        }
        formPanel.addVerticalGlue();

        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this));

        // Create the title
        JLabel titleLabel = UIUtils.createJLabel("Please review the following changes", 22);
        titleLabel.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        formPanel.setBorder(BorderFactory.createEmptyBorder(20, 20, 20, 20));

        // Create the button bar
        AtomicBoolean userAccepted = new AtomicBoolean(false);
        JPanel buttonBar = UIUtils.boxHorizontal(Box.createHorizontalGlue(),
                UIUtils.createButton("Cancel", JIPipe.RESOURCES.getIcon16("actions/dialog-cancel.png"), () -> {
                    dialog.setVisible(false);
                }),
                UIUtils.createButton("Apply", JIPipe.RESOURCES.getIcon16("actions/dialog-ok.png"), () -> {
                    userAccepted.set(true);
                    dialog.setVisible(false);
                }));

        // Create the dialog
        dialog.setIconImage(UIUtils.getJIPipeIcon128());
        dialog.setTitle("Confirm changes");
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(titleLabel, BorderLayout.NORTH);
        dialog.getContentPane().add(formPanel, BorderLayout.CENTER);
        dialog.getContentPane().add(buttonBar, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setSize(800, 600);
        dialog.setLocationRelativeTo(SwingUtilities.getWindowAncestor(this));
        dialog.setModal(true);
        UIUtils.addEscapeListener(dialog);
        dialog.setVisible(true);

        if (userAccepted.get()) {
            switchToRun(new JIPipeDesktopApplyPluginManagerRun(pluginsToInstall, pluginsToUninstall, new HashSet<>(updateSiteDependencies.values())));
        }
    }

    private void createPluginInfoEntry(JIPipePlugin plugin, Insets insets, JIPipeDesktopFormPanel formPanel) {
        JPanel pluginPanel = new JPanel(new GridBagLayout());
        pluginPanel.add(new JLabel(JIPipe.RESOURCES.getIcon16("actions/puzzle-piece.png")), new GridBagConstraints(0,
                0,
                1,
                1,
                0,
                0,
                GridBagConstraints.NORTHWEST,
                GridBagConstraints.NONE,
                insets,
                0,
                0));
        pluginPanel.add(new JLabel(plugin.getMetadata().getName()), new GridBagConstraints(1,
                0,
                1,
                1,
                1,
                0,
                GridBagConstraints.NORTHWEST,
                GridBagConstraints.HORIZONTAL,
                insets,
                0,
                0));
        JLabel descriptionLabel = new JLabel(plugin.getMetadata().getDescription().getHtml());
        descriptionLabel.setFont(new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeTiny()));
        pluginPanel.add(descriptionLabel, new GridBagConstraints(1,
                1,
                1,
                1,
                1,
                0,
                GridBagConstraints.NORTHWEST,
                GridBagConstraints.HORIZONTAL,
                insets,
                0,
                0));
        formPanel.addWideToForm(pluginPanel);
    }

    private void updatePluginsList() {
        int scrollPosition = pluginsListScrollPane.getVerticalScrollBar().getValue();
        PluginEntry selectedValue = pluginEntryJList.getSelectedValue();
        DefaultListModel<PluginEntry> model = new DefaultListModel<>();
        for (PluginEntry listEntry : pluginEntryList) {
            if (!onlyNewToggle.isSelected() || listEntry.isNewPlugin()) {
                if (searchTextField.test(listEntry.plugin.getMetadata().getName())) {
                    model.addElement(listEntry);
                }
            }
        }
        pluginEntryJList.setModel(model);
        SwingUtilities.invokeLater(() -> {
            pluginEntryJList.setSelectedValue(selectedValue, true);
            SwingUtilities.invokeLater(() -> {
                pluginsListScrollPane.getVerticalScrollBar().setValue(scrollPosition);
            });
        });
        repaint();
    }

    @Override
    public void onRunnableFinished(JIPipeRunnable.FinishedEvent event) {
        if (event.getRun() instanceof JIPipeDesktopApplyPluginManagerRun) {
            switchToManager();
            SHOW_RESTART_PROMPT = true;
            updateSelectionPanel();
        }
    }

    @Override
    public void onRunnableInterrupted(JIPipeRunnable.InterruptedEvent event) {
        if (event.getRun() instanceof JIPipeDesktopApplyPluginManagerRun) {
            switchToManager();
        }
    }

    public static class PluginEntry {

        private final JIPipePlugin plugin;
        private boolean newPlugin;
        private boolean toggleInstallationStatus;

        public PluginEntry(JIPipePlugin plugin) {
            this.plugin = plugin;
        }

        public boolean isNewPlugin() {
            return newPlugin;
        }

        public void setNewPlugin(boolean newPlugin) {
            this.newPlugin = newPlugin;
        }

        public JIPipePlugin getPlugin() {
            return plugin;
        }

        public boolean isToggleInstallationStatus() {
            return toggleInstallationStatus;
        }

        public void setToggleInstallationStatus(boolean toggleInstallationStatus) {
            if (plugin.isCorePlugin()) {
                return;
            }
            this.toggleInstallationStatus = toggleInstallationStatus;
        }
    }

    public static class PluginEntryListCellRenderer extends JPanel implements ListCellRenderer<PluginEntry> {

        private final JLabel statusLabel = new JLabel();
        private final JLabel nameLabel = new JLabel();
        private final JLabel detailsLabel = new JLabel();
        private final JLabel infoLabel = new JLabel();

        public PluginEntryListCellRenderer() {
            initialize();
        }

        private void initialize() {
            setLayout(new GridBagLayout());
            setBorder(BorderFactory.createEmptyBorder(8, 0, 8, 0));
            final Insets insets = new Insets(2, 5, 2, 5);
            add(statusLabel, new GridBagConstraints(0,
                    0,
                    1,
                    1,
                    0.0,
                    0.0,
                    GridBagConstraints.WEST,
                    GridBagConstraints.NONE,
                    insets,
                    0,
                    0));
            add(nameLabel, new GridBagConstraints(1,
                    0,
                    1,
                    1,
                    1,
                    0.0,
                    GridBagConstraints.WEST,
                    GridBagConstraints.HORIZONTAL,
                    insets,
                    0,
                    0));
            add(detailsLabel, new GridBagConstraints(1,
                    1,
                    1,
                    1,
                    1,
                    0.0,
                    GridBagConstraints.WEST,
                    GridBagConstraints.HORIZONTAL,
                    insets,
                    0,
                    0));
            detailsLabel.setFont(new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeSmall()));
            add(infoLabel, new GridBagConstraints(2,
                    0,
                    1,
                    1,
                    0,
                    0.0,
                    GridBagConstraints.WEST,
                    GridBagConstraints.HORIZONTAL,
                    insets,
                    0,
                    0));
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends PluginEntry> list, PluginEntry value, int index, boolean isSelected, boolean cellHasFocus) {
            infoLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
            if (value.getPlugin().isCorePlugin()) {
                statusLabel.setIcon(JIPipe.RESOURCES.getIcon16("emblems/checkbox-checked.png"));
                infoLabel.setText("Core plugin");
            } else {
                if (!value.getPlugin().isActivated()) {
                    if (value.isToggleInstallationStatus()) {
                        statusLabel.setIcon(JIPipe.RESOURCES.getIcon16("emblems/checkbox-checked.png"));
                        infoLabel.setForeground(new Color(0x26a269));
                        infoLabel.setText("Activate");
                    } else {
                        statusLabel.setIcon(JIPipe.RESOURCES.getIcon16("emblems/checkbox-unchecked.png"));
                        infoLabel.setText("Not activated");
                    }
                } else {
                    if (value.isToggleInstallationStatus()) {
                        statusLabel.setIcon(JIPipe.RESOURCES.getIcon16("emblems/checkbox-unchecked.png"));
                        infoLabel.setForeground(new Color(0xc64600));
                        infoLabel.setText("Deactivate");
                    } else {
                        statusLabel.setIcon(JIPipe.RESOURCES.getIcon16("emblems/checkbox-checked.png"));
                        infoLabel.setText("Activated");
                    }
                }
            }
            String additionalInfo = "";
            if (value.isNewPlugin()) {
                additionalInfo = "(New)";
            }
            nameLabel.setText("<html><strong>" + value.getPlugin().getMetadata().getName() + "</strong> " + " <span style=\"color:#eba834\">" + additionalInfo + "</span></html>");
            detailsLabel.setText(value.getPlugin().getMetadata().getDescription().getHtml());

            if (isSelected) {
                setBackground(UIManager.getColor("List.selectionBackground"));
            } else {
                setBackground(UIManager.getColor("List.background"));
            }
            return this;
        }
    }
}
