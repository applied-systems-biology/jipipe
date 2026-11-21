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
import org.hkijena.jipipe.api.capabilities.JIPipeCapability;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityCandidate;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityQuery;
import org.hkijena.jipipe.api.capabilities.JIPipeProviderKind;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopSettingsTab;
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
        content.add(agentsSection(), rowConstraint(row, 12));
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
     * The page header: the section title and subtitle.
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
     * The agents section: one {@link JIPipeDesktopAgentListItem} per
     * provider candidate of the {@code acp:agent} capability. While no agent
     * provider is registered (the catalog lands in the ACP client plan,
     * Task 10), the section shows an empty-state label.
     */
    private JComponent agentsSection() {
        JPanel section = new JPanel(new BorderLayout(8, 8));
        section.setOpaque(false);
        section.add(sectionHeader("Agents"), BorderLayout.NORTH);

        JIPipeCapabilityQuery agentQuery = JIPipe.getCapabilities().query("acp:agent");
        if (agentQuery.candidates().isEmpty()) {
            JLabel empty = new JLabel("No agents registered yet. Add one to the ACP catalog to chat with it.");
            empty.setForeground(UIManager.getColor("Label.disabledForeground"));
            section.add(empty, BorderLayout.CENTER);
            return section;
        }
        JPanel rows = new JPanel();
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        rows.setOpaque(false);
        for (JIPipeCapabilityCandidate candidate : agentQuery.candidates()) {
            String name = candidate.displayName() != null ? candidate.displayName() : candidate.providerId();
            JIPipeDesktopAgentListItem.State state = stateOf(candidate);
            String actionLabel = actionLabelOf(state);
            rows.add(new JIPipeDesktopAgentListItem(name,
                    "provides acp:agent", state, actionLabel, actionOf(actionLabel)));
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

    /**
     * Maps one agent candidate to a display state (ruling: the four states
     * derive from the candidate's provider kind and installability; the
     * {@code acp:agent} capability status stays a single domain-level
     * availability that the chat re-checks per agent in Task 11).
     */
    private static JIPipeDesktopAgentListItem.State stateOf(JIPipeCapabilityCandidate candidate) {
        if (candidate.present()) {
            return JIPipeDesktopAgentListItem.State.READY;
        }
        if (candidate.providerId().startsWith(JIPipeProviderKind.CUSTOM.getPrefix())) {
            return JIPipeDesktopAgentListItem.State.CUSTOM;
        }
        if (candidate.hint() != null && candidate.hint().isInstallable()) {
            return JIPipeDesktopAgentListItem.State.NOT_INSTALLED;
        }
        return JIPipeDesktopAgentListItem.State.SIGN_IN_REQUIRED;
    }

    /**
     * The agent-row action button label for a state, or null for none.
     */
    private static String actionLabelOf(JIPipeDesktopAgentListItem.State state) {
        return switch (state) {
            case READY -> "Chat";
            case SIGN_IN_REQUIRED -> "Sign in";
            case NOT_INSTALLED -> "Install";
            case CUSTOM -> null;
        };
    }

    /**
     * The agent-row action for a label. The concrete actions (open the chat,
     * run sign-in, install the agent) land with the ACP client panel and the
     * agent catalog (Tasks 10-11); for now the rows carry the action as a
     * no-op so the list is self-contained and reusable.
     */
    private static Runnable actionOf(String actionLabel) {
        return () -> {
            // Placeholder action: the wiring arrives with the agent catalog
            // and the chat (Tasks 10-11).
        };
    }
}
