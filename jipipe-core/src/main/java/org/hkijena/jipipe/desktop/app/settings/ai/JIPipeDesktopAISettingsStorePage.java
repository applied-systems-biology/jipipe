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

package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.acp.AcpAgentCatalog;
import org.hkijena.jipipe.api.acp.AcpAgentCatalogEntry;
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpDebugAgent;
import org.hkijena.jipipe.api.acp.AcpLaunchConfig;
import org.hkijena.jipipe.api.capabilities.JIPipeCapability;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityQuery;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopSettingsTab;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCard;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCardGrid;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * The AI store page: the merged settings page that replaces the AI category
 * anchor sheet's form. It renders
 * <ul>
 * <li>a grid of capability cards for the capabilities of the {@code ai}
 * domain (embedding model, MCP server, ACP client), each card driven by a
 * live query of the capability registry, and</li>
 * <li>an agent list for the capabilities of the {@code acp} domain (the
 * agents JIPipe can talk to through ACP), rendered as self-contained
 * {@link JIPipeDesktopAgentListItem} rows.</li>
 * </ul>
 * <p>
 * The registry is re-queried on every (re)build of the page (the settings
 * tab rebuilds the right pane on section selection), so status is always
 * live - nothing is cached across renders. After an install completes, the
 * dialog asks the tab to rebuild the right pane so the cards immediately
 * show the updated status.
 * <p>
 * The capability cards render on the card toolkit's responsive grid ({@link
 * org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCardGrid}):
 * columns from the pane's width, equal card sizes per row, and a collapse to
 * list rows when the pane is too narrow. The agent list renders as the same
 * toolkit's list mode.
 */
public class JIPipeDesktopAISettingsStorePage extends JPanel {

    /**
     * The merged page id this section registers under.
     */
    public static final String PAGE_AI_STORE = "ai-store";

    /**
     * The capability cards' minimum width: narrow enough that a typical
     * settings pane fits two columns after the form's label column, wide
     * enough for a description line (a pure lower bound, not a text size).
     */
    private static final int CARD_MIN_WIDTH = 260;

    /**
     * Creates the AI store page for the given workbench.
     *
     * @param workbench    the hosting workbench (for the install dialog and the
     *                     settings deep links)
     * @param settingsTab  the hosting settings tab, so an install can ask the
     *                     right pane to rebuild (refresh the live status); may
     *                     be null (the cards then skip the post-install
     *                     refresh)
     */
    public JIPipeDesktopAISettingsStorePage(JIPipeDesktopWorkbench workbench, JIPipeDesktopSettingsTab settingsTab) {
        super(new BorderLayout(8, 8));
        setOpaque(false);
        JScrollPane scroll = new JScrollPane(
                buildContent(workbench, settingsTab != null ? settingsTab::rebuildRightPane : null),
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);
    }

    private JComponent buildContent(JIPipeDesktopWorkbench workbench, Runnable afterInstall) {
        JPanel content = new JPanel(new GridBagLayout());
        content.setOpaque(false);
        content.setBorder(UIUtils.createEmptyBorder(8));

        int row = 0;
        content.add(pageHeader(), rowConstraint(row++, 0));
        content.add(cardsSection(workbench, afterInstall), rowConstraint(row++, 12));
        content.add(agentsSection(workbench, afterInstall), rowConstraint(row, 12));
        return content;
    }

    /**
     * A single-column grid constraint; the top inset is a pure vertical gap.
     */
    private static GridBagConstraints rowConstraint(int row, int top) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = row;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(top, 0, 0, 0);
        return c;
    }

    /**
     * The page header: the section title and subtitle, plus the always-present
     * "Enable AI functionality" toggle (the former AI feature sheet's knob;
     * written directly to the settings like every page-level control).
     */
    private JComponent pageHeader() {
        JLabel title = new JLabel("AI");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() * 1.2f));
        title.setForeground(UIManager.getColor("Label.foreground"));
        JLabel subtitle = new JLabel("Capabilities that power AI features in JIPipe");
        subtitle.setForeground(UIManager.getColor("Label.disabledForeground"));
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        header.add(title, BorderLayout.WEST);
        header.add(subtitle, BorderLayout.CENTER);

        JCheckBox enableAi = new JCheckBox("Enable AI functionality");
        enableAi.setSelected(AIApplicationSettings.getInstance().isEnableAI());
        enableAi.addActionListener(e -> AIApplicationSettings.getInstance()
                .setEnableAI(enableAi.isSelected()));
        header.add(enableAi, BorderLayout.EAST);
        return header;
    }

    /**
     * The capability cards section: a responsive card grid with one card per
     * capability of the {@code ai} domain. The grid derives its columns from
     * the pane's width (cards at least {@link #CARD_MIN_WIDTH} wide) and
     * collapses to list rows when too narrow; the cards' heights follow their
     * content (equal per row).
     */
    private JComponent cardsSection(JIPipeDesktopWorkbench workbench, Runnable afterInstall) {
        JPanel section = new JPanel(new BorderLayout(8, 8));
        section.setOpaque(false);
        section.add(sectionHeader("Capabilities"), BorderLayout.NORTH);

        List<JIPipeCapability> aiCapabilities = capabilitiesOfDomain("ai");
        if (aiCapabilities.isEmpty()) {
            return section;
        }
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(CARD_MIN_WIDTH);
        for (JIPipeCapability capability : aiCapabilities) {
            JIPipeCapabilityQuery query = JIPipe.getCapabilities().query(capability.getId());
            grid.addCard(new JIPipeDesktopCapabilityCard(workbench, capability, query, afterInstall));
        }
        section.add(grid, BorderLayout.CENTER);
        return section;
    }

    /**
     * The agents section: one {@link JIPipeDesktopAgentListItem} per agent of
     * the ACP catalog cache (the runtime's cached registry), plus the
     * built-in debug agent first. Catalog agents are manage-only (sessions
     * start from the AI panel's picker), the action button carries the state
     * (no status chip), in installed-first order:
     * <ul>
     * <li>the built-in debug agent first: "Chat";</li>
     * <li>installed agents (name order): "Uninstall";</li>
     * <li>installable-but-not-installed agents (name order): "Install";</li>
     * <li>agents with no usable distribution (name order): a disabled
     * "Unavailable" button (never a dead action).</li>
     * </ul>
     * <p>
     * The section is rebuilt on demand by the settings tab; after an install
     * or uninstall completes the runner's callback re-queries the cached
     * catalog and rebuilds the right pane, so the rows flip state without a
     * restart.
     *
     * @param workbench    the hosting workbench (here always a project workbench:
     *                     the store page is only built for one)
     * @param afterInstall the post-install refresh (rebuild the right pane), or
     *                     null (the row then updates on the next page build)
     */
    private JComponent agentsSection(JIPipeDesktopWorkbench workbench, Runnable afterInstall) {
        JPanel section = new JPanel(new BorderLayout(8, 8));
        section.setOpaque(false);
        section.add(sectionHeader("Agents"), BorderLayout.NORTH);

        if (!(workbench instanceof JIPipeDesktopProjectWorkbench projectWorkbench)) {
            JLabel empty = new JLabel("Agents require an open project.");
            empty.setForeground(UIManager.getColor("Label.disabledForeground"));
            section.add(empty, BorderLayout.CENTER);
            return section;
        }
        AcpAgentRuntime runtime = projectWorkbench.getAcpAgentRuntime();
        // The catalog is read from its cache only (EDT-safe, no network): a
        // missing or empty cache means "no agents known yet" and the section
        // says so (the picker / a background refresh fills the cache).
        List<AcpAgentCatalogEntry> entries = AcpAgentCatalog.loadCached(
                runtime.getUserDir().resolve("ai/acp-registry.json"));

        JIPipeDesktopCardGrid rows = new JIPipeDesktopCardGrid();
        rows.setMode(JIPipeDesktopCardGrid.Mode.LIST);

        // The built-in debug agent, first: always present (nothing to
        // install or uninstall), and its Chat action works - the picker
        // offers the same entry.
        AcpLaunchConfig debugConfig = runtime.resolveConfig(AcpDebugAgent.LAUNCH_CONFIG_ID);
        if (debugConfig != null) {
            rows.addCard(agentRow(AcpDebugAgent.AGENT_NAME, "built-in",
                    new JIPipeDesktopAgentListItem.Chip(JIPipeDesktopAgentListItem.State.READY),
                    "Chat", () -> projectWorkbench.startAIChatSession(debugConfig)));
        }

        // One row per catalog agent: the button carries the state, so no
        // status chip. Installed = files exist under the JIPipe install
        // directory (NOT "a launch config resolves": an npx agent resolves
        // whenever Node exists, which marked every package agent installed).
        List<AcpAgentCatalogEntry> installed = new ArrayList<>();
        List<AcpAgentCatalogEntry> installable = new ArrayList<>();
        List<AcpAgentCatalogEntry> unavailable = new ArrayList<>();
        for (AcpAgentCatalogEntry entry : entries) {
            if (runtime.isInstalled(entry)) {
                installed.add(entry);
            } else if (runtime.isInstallable(entry)) {
                installable.add(entry);
            } else {
                unavailable.add(entry);
            }
        }
        java.util.Comparator<AcpAgentCatalogEntry> byName = java.util.Comparator.comparing(
                entry -> entry.name() != null ? entry.name() : entry.id());
        installed.sort(byName);
        installable.sort(byName);
        unavailable.sort(byName);

        for (AcpAgentCatalogEntry entry : installed) {
            String name = entry.name() != null ? entry.name() : entry.id();
            rows.addCard(agentRow(name, entry.version(), null, "Uninstall", () -> {
                if (!JIPipeDesktopDialogs.confirm(this, "Uninstall agent",
                        "Remove the installed files of '" + name + "'?")) {
                    return;
                }
                AcpAgentInstallRunner.uninstallAsync(runtime, entry.id(), name, this,
                        () -> {
                            if (afterInstall != null) {
                                afterInstall.run();
                            }
                        });
            }));
        }
        for (AcpAgentCatalogEntry entry : installable) {
            final Runnable refresh = afterInstall;
            rows.addCard(agentRow(entry.name() != null ? entry.name() : entry.id(), entry.version(),
                    null, "Install", () ->
                    AcpAgentInstallRunner.installAsync(runtime, entry, workbench, this,
                            () -> {
                                if (refresh != null) {
                                    refresh.run();
                                }
                            },
                            null)));
        }
        for (AcpAgentCatalogEntry entry : unavailable) {
            // No usable distribution on this machine: a disabled button states
            // the row's situation (never a dead action, never nothing).
            rows.addCard(agentRow(entry.name() != null ? entry.name() : entry.id(), entry.version(),
                    null, "Unavailable", null));
        }
        section.add(rows, BorderLayout.CENTER);
        return section;
    }

    /**
     * One agent row as a list-mode card: the header carries the agent's name
     * and its meta line (no icon - the rows carry none), the footer carries
     * the optional state chip and the action button. A null action renders
     * the DISABLED button with its label (the row states its situation
     * without offering a dead action), the same rule the agent list item
     * applies.
     *
     * @param name        the agent's display name
     * @param meta        the meta line (version, "built-in"), may be null
     * @param chip        the state chip, or null (the button carries the state)
     * @param actionLabel the action button's text
     * @param action      the action, or null for a disabled button
     * @return the row card
     */
    private static JIPipeDesktopCard agentRow(String name, String meta,
                                              JIPipeDesktopAgentListItem.Chip chip,
                                              String actionLabel, Runnable action) {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, name, meta);
        if (chip != null) {
            card.addFooterComponent(chip);
        }
        JButton button = UIUtils.createButton(actionLabel, null, action != null ? action : () -> {
        });
        button.setEnabled(action != null);
        card.addFooterComponent(button);
        return card;
    }

    /**
     * The section heading (a bold label, like the mockup's
     * "Agents / from the ACP registry").
     */
    private static JComponent sectionHeader(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setForeground(UIManager.getColor("Label.disabledForeground"));
        return label;
    }

    /**
     * @return the capabilities of one domain, in registration order
     */
    private static List<JIPipeCapability> capabilitiesOfDomain(String domainId) {
        List<JIPipeCapability> result = new ArrayList<>();
        for (JIPipeCapability capability : JIPipe.getCapabilities().getCapabilities()) {
            if (domainId.equals(capability.getDomain())) {
                result.add(capability);
            }
        }
        return result;
    }
}
