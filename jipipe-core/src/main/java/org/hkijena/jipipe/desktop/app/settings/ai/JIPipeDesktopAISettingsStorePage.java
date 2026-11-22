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
 * The grid is a {@link FlowLayout} of cards: the first card's own preferred
 * size fixes the width of every card (no hardcoded text width), and the
 * layout wraps as the pane narrows.
 */
public class JIPipeDesktopAISettingsStorePage extends JPanel {

    /**
     * The merged page id this section registers under.
     */
    public static final String PAGE_AI_STORE = "ai-store";

    /**
     * The gap between cards in the flow layout (a pure gap, not a text size).
     */
    private static final int CARD_GAP = 10;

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
     * The capability cards section: a flow layout of one card per
     * capability of the {@code ai} domain. The first card's preferred size
     * fixes the width of every card (measured, not assumed).
     */
    private JComponent cardsSection(JIPipeDesktopWorkbench workbench, Runnable afterInstall) {
        JPanel section = new JPanel(new BorderLayout(8, 8));
        section.setOpaque(false);
        section.add(sectionHeader("Capabilities"), BorderLayout.NORTH);

        JPanel flow = new JPanel(new FlowLayout(FlowLayout.LEFT, CARD_GAP, CARD_GAP));
        flow.setOpaque(false);

        List<JIPipeCapability> aiCapabilities = capabilitiesOfDomain("ai");
        // Build the cards with an unconstrained width first, so each card's
        // preferred size is its natural (measured) width.
        List<JIPipeDesktopCapabilityCard> cards = new ArrayList<>();
        for (JIPipeCapability capability : aiCapabilities) {
            JIPipeCapabilityQuery query = JIPipe.getCapabilities().query(capability.getId());
            cards.add(new JIPipeDesktopCapabilityCard(workbench, capability, query, afterInstall));
        }
        if (cards.isEmpty()) {
            return section;
        }
        // Uniform grid width: the WIDEST card's measured width, so a card
        // with a long description never clips regardless of iteration order.
        int cardWidth = 0;
        for (JIPipeDesktopCapabilityCard card : cards) {
            cardWidth = Math.max(cardWidth, card.getPreferredSize().width);
        }
        for (JIPipeDesktopCapabilityCard card : cards) {
            card.setPreferredSize(new Dimension(cardWidth, card.getPreferredSize().height));
            flow.add(card);
        }
        // FlowLayout(LEFT) already left-aligns and wraps the cards.
        section.add(flow, BorderLayout.CENTER);
        return section;
    }

    /**
     * The agents section: one {@link JIPipeDesktopAgentListItem} per agent of
     * the ACP catalog cache (the runtime's cached registry), with per-state
     * actions and installed-first order:
     * <ul>
     * <li>the built-in debug agent row first (state READY, "Chat");</li>
     * <li>installed agents (name order): "Chat" and "Uninstall";</li>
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

        JPanel rows = new JPanel();
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        rows.setOpaque(false);

        // The built-in debug agent: always present, first.
        AcpLaunchConfig debugConfig = runtime.resolveConfig(AcpDebugAgent.LAUNCH_CONFIG_ID);
        if (debugConfig != null) {
            rows.add(new JIPipeDesktopAgentListItem(
                    AcpDebugAgent.AGENT_NAME, "built-in",
                    JIPipeDesktopAgentListItem.State.READY, "Chat", () ->
                    projectWorkbench.startAIChatSession(debugConfig)));
        }

        List<AcpAgentCatalogEntry> installed = new ArrayList<>();
        List<AcpAgentCatalogEntry> installable = new ArrayList<>();
        List<AcpAgentCatalogEntry> unavailable = new ArrayList<>();
        for (AcpAgentCatalogEntry entry : entries) {
            if (runtime.launchConfigFor(entry) != null) {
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
            rows.add(new JIPipeDesktopAgentListItem(
                    name, entry.version(), JIPipeDesktopAgentListItem.State.READY, "Chat", () -> {
                        // Re-resolve at click time: a stale row after another
                        // install would otherwise launch a just-invalidated
                        // config.
                        AcpLaunchConfig config = runtime.launchConfigFor(entry);
                        if (config != null) {
                            projectWorkbench.startAIChatSession(config);
                        } else {
                            // The row said Chat, so the agent was installed when
                            // the page rendered; if it vanished since (uninstall,
                            // cache rewrite), say so instead of dropping the
                            // click silently.
                            JIPipeDesktopDialogs.message(this,
                                    "Agent not installed",
                                    "The agent '" + name + "' is no longer installed. "
                                            + "Install it again from this page to chat with it.");
                        }
                    }));
            rows.add(new JIPipeDesktopAgentListItem(
                    name, "installed" + (entry.version() != null ? " " + entry.version() : ""),
                    JIPipeDesktopAgentListItem.State.READY, "Uninstall", () -> {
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
            rows.add(new JIPipeDesktopAgentListItem(
                    entry.name() != null ? entry.name() : entry.id(), entry.version(),
                    JIPipeDesktopAgentListItem.State.NOT_INSTALLED, "Install", () ->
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
            rows.add(new JIPipeDesktopAgentListItem(
                    entry.name() != null ? entry.name() : entry.id(), entry.version(),
                    JIPipeDesktopAgentListItem.State.NOT_INSTALLED, "Unavailable", null));
        }
        section.add(rows, BorderLayout.CENTER);
        return section;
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
