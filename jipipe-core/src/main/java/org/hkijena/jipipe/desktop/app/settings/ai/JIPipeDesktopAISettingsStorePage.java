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
import org.hkijena.jipipe.api.acp.AcpAgentIconCache;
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
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopViewportTrackingPanel;
import org.hkijena.jipipe.desktop.commons.components.search.JIPipeDesktopSearchTextField;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The AI store page: the merged settings page that replaces the AI category
 * anchor sheet's form. It renders
 * <ul>
 * <li>a grid of capability cards for the capabilities of the {@code ai}
 * domain (embedding model, MCP server, ACP client), each card driven by a
 * live query of the capability registry, and</li>
 * <li>an agent list for the capabilities of the {@code acp} domain (the
 * agents JIPipe can talk to through ACP), rendered as list-mode
 * {@link JIPipeDesktopCard} rows that reuse the agent list item's state
 * chip, with a search field that re-filters the rows on every keystroke.</li>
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
    private static final int CARD_MIN_WIDTH = 350;

    /**
     * The catalog agent rows' cards by agent id: the icon cache's update
     * callbacks check it, so a card is only touched while the page still
     * displays it (a rebuilt section puts the fresh card under the same id,
     * which retires the stale callback's card).
     */
    private final Map<String, JIPipeDesktopCard> cardsByAgentId = new HashMap<>();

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
        // The content must track the scroll viewport's width (the FormPanel
        // pattern): a plain panel keeps the view at its historical maximum
        // width (the wrapping text areas' self-referential preferred widths),
        // so the page grew with the pane and never shrank back - the agents
        // search row was the visible symptom.
        JPanel content = new JIPipeDesktopViewportTrackingPanel();
        content.setLayout(new GridBagLayout());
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
     * "Enable AI functionality" and "Show AI dock when a session is active"
     * toggles (the former AI feature sheet's knobs; written directly to the
     * settings like every page-level control).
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
        JCheckBox showDock = new JCheckBox("Show AI dock when a session is active");
        showDock.setSelected(AIApplicationSettings.getInstance().isShowAiDockForActiveSession());
        showDock.addActionListener(e -> AIApplicationSettings.getInstance()
                .setShowAiDockForActiveSession(showDock.isSelected()));
        JPanel toggles = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        toggles.setOpaque(false);
        toggles.add(enableAi);
        toggles.add(showDock);
        header.add(toggles, BorderLayout.EAST);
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
     * The agents section: one card per agent of
     * the ACP catalog cache (the runtime's cached registry), plus the
     * built-in debug agent first. Each row carries the agent's icon at
     * 24 px (from the runtime's {@link AcpAgentIconCache}: the cached icon,
     * or the built-in fallback while nothing is cached; a stale icon is
     * fetched in the background and the row's header is re-set when it
     * arrives). Catalog agents are manage-only (sessions
     * start from the AI panel's picker), the action button carries the state
     * (no status chip), in installed-first order:
     * <ul>
     * <li>the built-in debug agent first: "Chat";</li>
     * <li>installed agents (name order): "Chat" (opens an AI chat session
     *     directly, the same entry the picker offers) + "Uninstall";</li>
     * <li>installable-but-not-installed agents (name order): "Install";</li>
     * <li>agents with no usable distribution (name order): a disabled
     * "Unavailable" button (never a dead action).</li>
     * </ul>
     * <p>
     * Above the rows sits the dedicated styled search control (the same one
     * the pickers use): every change (debounced) rebuilds the grid from the
     * rows' build data, keeping only the rows that match - the debug agent by
     * its name, the catalog agents through {@link
     * AcpAgentCatalogEntry#matchesSearchQuery(String)}. A non-blank query
     * that matches nothing shows a "no match" note in the grid's place.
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
        AcpAgentIconCache iconCache = runtime.getIconCache();
        // The catalog is read from its cache only (EDT-safe, no network): a
        // missing or empty cache means "no agents known yet" and the section
        // says so (the picker / a background refresh fills the cache).
        List<AcpAgentCatalogEntry> entries = AcpAgentCatalog.loadCached(
                runtime.getUserDir().resolve("ai/acp-registry.json"));

        // The rows' immutable build data, collected once: the search
        // re-filter rebuilds the cards from these specs on every keystroke
        // (the picker's renderRows shape).
        List<AgentRowSpec> specs = new ArrayList<>();

        // The built-in debug agent, first: always present (nothing to
        // install or uninstall), and its Chat action works - the picker
        // offers the same entry. Its pseudo id is never cached, so the icon
        // lookup always falls back to the built-in icon.
        AcpLaunchConfig debugConfig = runtime.resolveConfig(AcpDebugAgent.LAUNCH_CONFIG_ID);
        if (debugConfig != null) {
            specs.add(new AgentRowSpec(null, AcpDebugAgent.AGENT_NAME, "built-in",
                    new JIPipeDesktopAgentListItem.Chip(JIPipeDesktopAgentListItem.State.READY),
                    "Chat", () -> projectWorkbench.startAIChatSession(debugConfig), null));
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
            // Installed agents can open a chat directly (the same entry the
            // picker offers); the launch config resolves through the
            // installed gate, so a null config (files removed mid-session)
            // simply renders no Chat button.
            AcpLaunchConfig chatConfig = runtime.launchConfigFor(entry);
            specs.add(new AgentRowSpec(entry, name, entry.version(), null, "Uninstall", () -> {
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
            }, chatConfig != null ? () -> projectWorkbench.startAIChatSession(chatConfig) : null));
        }
        for (AcpAgentCatalogEntry entry : installable) {
            String name = entry.name() != null ? entry.name() : entry.id();
            specs.add(new AgentRowSpec(entry, name, entry.version(), null, "Install", () ->
                    AcpAgentInstallRunner.installAsync(runtime, entry, workbench, this,
                            () -> {
                                if (afterInstall != null) {
                                    afterInstall.run();
                                }
                            },
                            null), null));
        }
        for (AcpAgentCatalogEntry entry : unavailable) {
            // No usable distribution on this machine: a disabled button states
            // the row's situation (never a dead action, never nothing).
            String name = entry.name() != null ? entry.name() : entry.id();
            specs.add(new AgentRowSpec(entry, name, entry.version(), null, "Unavailable", null, null));
        }

        // The search field: the dedicated styled search control (the same one
        // the pickers use) - it carries its own icon, clear button and
        // placeholder. Its debounced action listener re-filters the rows.
        JIPipeDesktopSearchTextField searchField = new JIPipeDesktopSearchTextField();
        searchField.setToolTipText("Search agents by name or id");
        searchField.getTextField().putClientProperty("JTextField.placeholderText", "Search agents");
        JToolBar toolBar = new JToolBar();
        toolBar.setFloatable(false);
        toolBar.add(searchField);

        JIPipeDesktopCardGrid rows = new JIPipeDesktopCardGrid();
        rows.setMode(JIPipeDesktopCardGrid.Mode.LIST);
        // The rows' host: the card grid, or the "no match" note in its place.
        JPanel listArea = new JPanel(new BorderLayout());
        listArea.setOpaque(false);
        listArea.add(rows, BorderLayout.CENTER);

        searchField.addActionListener(e -> rebuildAgentRows(rows, listArea, iconCache, specs,
                searchField.getText()));

        JPanel body = new JPanel(new BorderLayout(8, 8));
        body.setOpaque(false);
        body.add(toolBar, BorderLayout.NORTH);
        body.add(listArea, BorderLayout.CENTER);
        section.add(body, BorderLayout.CENTER);
        rebuildAgentRows(rows, listArea, iconCache, specs, searchField.getText());
        return section;
    }

    /**
     * One agent row as a list-mode card: the header carries the agent's
     * icon, name and meta line, the footer carries the optional state chip
     * and the action button. A null action renders the DISABLED button with
     * its label (the row states its situation without offering a dead
     * action), the same rule the agent list item applies.
     *
     * @param icon        the agent's icon (from the icon cache, which never
     *                    returns null), or null for no icon
     * @param name        the agent's display name
     * @param meta        the meta line (version, "built-in"), may be null
     * @param chip        the state chip, or null (the button carries the state)
     * @param actionLabel the action button's text
     * @param action      the action, or null for a disabled button
     * @return the row card
     */
    private static JIPipeDesktopCard agentRow(Icon icon, String name, String meta,
                                              JIPipeDesktopAgentListItem.Chip chip,
                                              String actionLabel, Runnable action, Runnable chatAction) {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeaderInlineMeta(icon, name, meta);
        if (chip != null) {
            card.addFooterComponent(chip);
        }
        if (chatAction != null) {
            card.addFooterComponent(UIUtils.createButton("Chat", null, chatAction));
        }
        JButton button = UIUtils.createButton(actionLabel, null, action != null ? action : () -> {
        });
        button.setEnabled(action != null);
        card.addFooterComponent(button);
        return card;
    }

    /**
     * One agent row's build data: the catalog entry (null for the built-in
     * debug agent), the header name and meta line, the optional state chip,
     * the action button's label and action (a null action is the disabled
     * "Unavailable" button), and the optional Chat action (installed agents;
     * null renders no Chat button). The cards are built from these specs on
     * every rebuild, so a search re-filter only touches the Swing cards.
     *
     * @param entry       the catalog entry, or null for the debug agent row
     * @param name        the display name
     * @param meta        the meta line (version, "built-in"), may be null
     * @param chip        the state chip, or null
     * @param actionLabel the action button's text
     * @param action      the action, or null for a disabled button
     * @param chatAction  the Chat action, or null for no Chat button
     */
    private record AgentRowSpec(AcpAgentCatalogEntry entry, String name, String meta,
                                JIPipeDesktopAgentListItem.Chip chip,
                                String actionLabel, Runnable action, Runnable chatAction) {
    }

    /**
     * Rebuilds the agent rows from the specs for the given search query: the
     * grid's cards are dropped and re-added, filtered by
     * {@link AcpAgentCatalogEntry#matchesSearchQuery(String)} (the debug
     * agent row by its name), and a card is rebuilt (and its icon tracking
     * re-registered) each time, so
     * {@link #cardsByAgentId} always holds the CURRENT card of a visible
     * agent and the icon cache's late callbacks update the right one. When
     * nothing matches a non-blank query, the "no match" note replaces the
     * grid.
     *
     * @param rows      the grid the cards go into
     * @param listArea  the rows' host (the grid, or the note in its place)
     * @param iconCache the ACP agent icon cache
     * @param specs     the rows' build data, in display order
     * @param query     the search query (null or blank shows everything)
     */
    private void rebuildAgentRows(JIPipeDesktopCardGrid rows, JPanel listArea,
                                  AcpAgentIconCache iconCache, List<AgentRowSpec> specs,
                                  String query) {
        rows.removeAllCards();
        // Agent ids whose card is currently displayed: every other tracking
        // entry is stale (a filtered-out agent's callback must not touch
        // anything).
        Set<String> visibleIds = new HashSet<>();
        int visible = 0;
        for (AgentRowSpec spec : specs) {
            if (!matchesQuery(spec, query)) {
                continue;
            }
            ++visible;
            JIPipeDesktopCard card = agentRow(iconCache.getIcon24(spec.entry() != null
                            ? spec.entry().id() : AcpDebugAgent.LAUNCH_CONFIG_ID),
                    spec.name(), spec.meta(), spec.chip(), spec.actionLabel(), spec.action(),
                    spec.chatAction());
            if (spec.entry() != null) {
                visibleIds.add(spec.entry().id());
                trackAgentIcon(iconCache, spec.entry(), spec.name(), card);
            }
            rows.addCard(card);
        }
        cardsByAgentId.keySet().retainAll(visibleIds);

        boolean noMatch = visible == 0 && query != null && !query.isBlank();
        listArea.removeAll();
        if (noMatch) {
            JLabel note = new JLabel("No agent matches '" + query + "'");
            note.setForeground(UIManager.getColor("Label.disabledForeground"));
            note.setBorder(UIUtils.createEmptyBorder(4));
            listArea.add(note, BorderLayout.CENTER);
        } else {
            listArea.add(rows, BorderLayout.CENTER);
        }
        listArea.revalidate();
        listArea.repaint();
    }

    /**
     * Whether one row matches the search query: the debug agent row (no
     * entry) by its name, every catalog row through the entry's own search
     * rule.
     */
    private static boolean matchesQuery(AgentRowSpec spec, String query) {
        if (spec.entry() != null) {
            return spec.entry().matchesSearchQuery(query);
        }
        if (query == null || query.isBlank()) {
            return true;
        }
        return AcpDebugAgent.AGENT_NAME.toLowerCase().contains(query.strip().toLowerCase());
    }

    /**
     * Registers the icon-driven update of one catalog agent row: the cache
     * fetches a stale icon in the background and re-sets the card's header
     * with the fresh icon once the store succeeded. The callback is invoked
     * on the EDT by the cache (no wrapping needed here); it updates the card
     * only while the page still displays it ({@link #cardsByAgentId} holds
     * exactly the displayed card per agent id, so a rebuilt section - or a
     * search re-filter - retires the stale callback's card).
     *
     * @param iconCache the ACP agent icon cache
     * @param entry     the row's catalog entry
     * @param name      the row's display name
     * @param card      the row's card (the one put into {@link #cardsByAgentId})
     */
    private void trackAgentIcon(AcpAgentIconCache iconCache, AcpAgentCatalogEntry entry,
                                String name, JIPipeDesktopCard card) {
        cardsByAgentId.put(entry.id(), card);
        iconCache.ensureCached(entry, () -> {
            if (cardsByAgentId.get(entry.id()) == card) {
                card.setHeaderInlineMeta(iconCache.getIcon24(entry.id()), name, entry.version());
                card.revalidate();
                card.repaint();
            }
        });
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
