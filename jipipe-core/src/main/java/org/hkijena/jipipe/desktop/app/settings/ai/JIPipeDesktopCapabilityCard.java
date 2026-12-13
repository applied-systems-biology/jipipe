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
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityQuery;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityStatus;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.automation.McpAttachInstructions;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCard;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopAIStoreApplicationSettings;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * One card of the AI store: a capability's name, description, a measured
 * status chip, and its actions, rendered on the card toolkit's scaffold
 * ({@link JIPipeDesktopCard}: header, wrapping body, footer).
 * <p>
 * The card is self-contained: it is built from a {@link JIPipeCapabilityQuery}
 * (read live at render time) and decides its own chip and actions from the
 * resolved status. A not-available capability offers "Set up", which opens
 * {@link JIPipeDesktopCapabilityInstallDialog} for that capability; an
 * available one offers "Configure", which deep-links the AI settings section.
 * The MCP card additionally offers one copy button (task 14): "Copy
 * instructions for agent", which copies the COMBINED attach prompt (both
 * transports; the agent picks the one its client supports), built from the
 * current MCP settings so no values are invented (the shared
 * {@link McpAttachInstructions} system, #1492). It appears only while the
 * MCP layer is available, because the prompt names the local endpoint (a dead
 * endpoint would get no instructions copied).
 * <p>
 * The card's width is decided by the store page's {@link JIPipeDesktopCardGrid};
 * this component reports its measured preferred height (height-for-width via
 * the scaffold) and owns no width.
 */
public class JIPipeDesktopCapabilityCard extends JIPipeDesktopCard {

    /**
     * A capability card.
     *
     * @param workbench    the hosting workbench (for the install dialog and the
     *                     settings deep link)
     * @param capability   the capability definition (name, description, requires, id)
     * @param query        the live query for the capability (status, install hint)
     * @param afterInstall a callback run after an install completes so the
     *                     store page can re-query the live registry, or null
     */
    public JIPipeDesktopCapabilityCard(JIPipeDesktopWorkbench workbench,
                                       JIPipeCapability capability,
                                       JIPipeCapabilityQuery query,
                                       Runnable afterInstall) {
        String description = capability.getDescription() == null ? "" : capability.getDescription();
        setHeader(icon(capability), capability.getName());
        setBodyText(description);

        JIPipeCapabilityStatus.State state = query.status().state();
        addFooterComponent(new Chip(statusLabel(state), statusColor(state), statusBackground(state)));
        JButton action = createAction(workbench, capability.getId(), state, afterInstall);
        if (action != null) {
            addFooterComponent(action);
        }
        // The MCP card additionally offers one copyable "add the server"
        // prompt for AI agents: the COMBINED prompt (streamable HTTP
        // preferred, the stdio proxy fallback), so the agent picks the
        // transport its client supports. Shown only when the MCP layer is
        // AVAILABLE: the prompt names the local endpoint, which is only
        // reachable while the layer runs, so a not-available card (needs
        // setup, blocked, missing, or the AI feature off) must not offer
        // instructions to a dead endpoint.
        if ("ai:mcp".equals(capability.getId()) && state == JIPipeCapabilityStatus.State.AVAILABLE) {
            addFooterComponent(UIUtils.createButton("Copy instructions for agent", null,
                    this::copyAgentInstructions));
        }
    }

    /**
     * Copies the combined "add JIPipe's MCP server" prompt for an AI agent (the shared
     * attach-instructions system, #1492) and shows the preview dialog. A build failure
     * (settings or file read) must not crash the card: log it and leave the clipboard
     * untouched.
     */
    private void copyAgentInstructions() {
        try {
            McpAttachInstructions.copyWithPreview(this, McpAttachInstructions.combinedPrompt());
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(JIPipeDesktopCapabilityCard.class)
                    .warn("Copying the MCP instructions failed: {}", e.toString(), e);
            JIPipeDesktopDialogs.error(SwingUtilities.getWindowAncestor(this), "Copy instructions for agent", "Unable to copy the instructions!", e);
        }
    }

    /**
     * The capability's standard icon for the header.
     */
    private static Icon icon(JIPipeCapability capability) {
        return capability.getIconPath() != null
                ? JIPipe.RESOURCES.getIcon32(capability.getIconPath())
                : JIPipe.RESOURCES.getIcon32("actions/ai.png");
    }

    /**
     * The single action button: "Set up" (opens the install dialog) when the
     * capability is not available, "Configure" (deep-links the AI settings
     * section) when it is, and nothing when the state carries no sensible
     * action.
     */
    private static JButton createAction(JIPipeDesktopWorkbench workbench, String capabilityId,
                                        JIPipeCapabilityStatus.State state, Runnable afterInstall) {
        if (state == JIPipeCapabilityStatus.State.AVAILABLE) {
            return UIUtils.createButton("Configure", null, () -> {
                if (workbench instanceof JIPipeDesktopProjectWorkbench projectWorkbench) {
                    // Each capability configures the sheet that owns it: the
                    // MCP card opens the MCP section, the others the AI Setup
                    // page (the org.hkijena.jipipe:ai sheet is absorbed, so
                    // its id is no longer a legal deep-link target).
                    String sheetId = "ai:mcp".equals(capabilityId)
                            ? MCPApplicationSettings.ID
                            : JIPipeDesktopAIStoreApplicationSettings.ID;
                    projectWorkbench.openSettingsSection(SettingsScope.APPLICATION, sheetId);
                }
            });
        }
        if (state == JIPipeCapabilityStatus.State.NEEDS_SETUP
                || state == JIPipeCapabilityStatus.State.BLOCKED
                || state == JIPipeCapabilityStatus.State.MISSING) {
            return UIUtils.createButton("Set up", null, () ->
                    JIPipeDesktopCapabilityInstallDialog.show(workbench, capabilityId, afterInstall));
        }
        return null;
    }

    /**
     * The chip's text for a status state.
     */
    private static String statusLabel(JIPipeCapabilityStatus.State state) {
        switch (state) {
            case AVAILABLE:
                return "Ready";
            case NEEDS_SETUP:
                return "Set up available";
            case BLOCKED:
                return "Blocked";
            case MISSING:
                return "Not installed";
            case UNAVAILABLE:
            default:
                return "Unavailable";
        }
    }

    /**
     * The chip's foreground colour for a status state.
     */
    private static Color statusColor(JIPipeCapabilityStatus.State state) {
        switch (state) {
            case AVAILABLE:
                return ThemeUtils.getCurrentStyle().getSuccessColor();
            case NEEDS_SETUP:
                return ThemeUtils.getCurrentStyle().getInfoColor();
            case BLOCKED:
                return ThemeUtils.getCurrentStyle().getWarningColor();
            case MISSING:
            case UNAVAILABLE:
            default:
                return UIManager.getColor("Label.disabledForeground");
        }
    }

    /**
     * The chip's background: the theme's semantic background for the state's
     * color (a neutral disabled tint for the gray states). Never derived from
     * the foreground: the theme defines the pair.
     */
    private static Color statusBackground(JIPipeCapabilityStatus.State state) {
        switch (state) {
            case AVAILABLE:
                return ThemeUtils.getCurrentStyle().getSuccessBackground();
            case NEEDS_SETUP:
                return ThemeUtils.getCurrentStyle().getInfoBackground();
            case BLOCKED:
                return ThemeUtils.getCurrentStyle().getWarningBackground();
            case MISSING:
            case UNAVAILABLE:
            default:
                return ThemeUtils.getCurrentStyle().getButtonDisabledBackground();
        }
    }

    /**
     * A measured status chip, shared in shape with the agent list's chip: the
     * label on the theme's semantic background, sized from
     * {@link FontMetrics} so no text width is assumed.
     */
    static final class Chip extends JComponent {
        private final String text;
        private final Color foreground;
        private final Color background;

        Chip(String text, Color foreground, Color background) {
            this.text = text;
            this.foreground = foreground;
            this.background = background;
            setAlignmentX(LEFT_ALIGNMENT);
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            int width = fm.stringWidth(text) + 16;
            int height = fm.getHeight() + 4;
            return new Dimension(width, height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(background);
            int arc = getHeight() - 1;
            g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
            g2.setColor(foreground);
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            int textX = (getWidth() - fm.stringWidth(text)) / 2;
            int textY = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2.drawString(text, textX, textY);
            g2.dispose();
        }
    }
}
