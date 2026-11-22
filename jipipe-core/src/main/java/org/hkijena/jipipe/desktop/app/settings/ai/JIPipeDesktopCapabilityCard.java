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
import org.hkijena.jipipe.api.acp.AcpMcpPromptGenerator;
import org.hkijena.jipipe.api.capabilities.JIPipeCapability;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityQuery;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityStatus;
import org.hkijena.jipipe.api.servers.SharedServerDiscoveryFile;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopAIStoreApplicationSettings;
import org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * One card of the AI store: a capability's name, description, a measured
 * status chip, a {@code requires}/{@code provides} mono line, and a single
 * action button.
 * <p>
 * The card is self-contained: it is built from a {@link JIPipeCapabilityQuery}
 * (read live at render time) and decides its own chip and action from the
 * resolved status. A not-available capability offers "Set up", which opens
 * {@link JIPipeDesktopCapabilityInstallDialog} for that capability; an
 * available one offers "Configure", which deep-links the AI settings section.
 * The MCP card additionally offers two copy buttons (task 14): "Copy
 * instructions for agent" (the streamable-HTTP prompt) and "Copy stdio
 * fallback instructions" (the proxy command), built from the current MCP
 * settings so no values are invented. They appear only while the MCP layer
 * is available, because the prompts name the local endpoint (a dead endpoint
 * would get no instructions copied).
 * <p>
 * The card's width is not assumed: the store page measures the first card's
 * own preferred size and uses it for every card, so this component only
 * reports its natural preferred height and lets the page fix the width. The
 * status chip is measured with {@link FontMetrics} (no assumed text width).
 */
public class JIPipeDesktopCapabilityCard extends JPanel {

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
        super(new GridBagLayout());
        setOpaque(false);
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(ThemeUtils.getCurrentStyle().getBorderColor(), 1),
                UIUtils.createEmptyBorder(10)));

        int row = 0;
        add(iconTile(capability), rowConstraint(row++, 4));
        JLabel name = new JLabel(capability.getName());
        name.setFont(name.getFont().deriveFont(Font.BOLD));
        name.setForeground(UIManager.getColor("Label.foreground"));
        add(name, rowConstraint(row++, 2));
        String description = capability.getDescription() == null ? "" : capability.getDescription();
        JLabel desc = new JLabel(description);
        desc.setForeground(UIManager.getColor("Label.disabledForeground"));
        add(desc, rowConstraint(row++, 6));

        JIPipeCapabilityStatus.State state = query.status().state();
        Chip chip = new Chip(statusLabel(state), statusColor(state));
        add(chip, rowConstraint(row++, 0));

        add(monoLine(capability), rowConstraint(row++, 8));

        JButton action = createAction(workbench, capability.getId(), state, afterInstall);
        if (action != null) {
            JPanel buttonRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            buttonRow.setOpaque(false);
            buttonRow.add(action);
            add(buttonRow, rowConstraint(row, 0));
            row++;
        }
        // The MCP card additionally offers copyable "add the server" prompts
        // for AI agents (task 14): the streamable-HTTP prompt (preferred) and
        // the stdio-proxy fallback. The other cards carry no such actions.
        // Shown only when the MCP layer is AVAILABLE: the prompts name the
        // local endpoint, which is only reachable while the layer runs, so a
        // not-available card (needs setup, blocked, missing, or the AI
        // feature off) must not offer instructions to a dead endpoint.
        if ("ai:mcp".equals(capability.getId()) && state == JIPipeCapabilityStatus.State.AVAILABLE) {
            JPanel copyRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            copyRow.setOpaque(false);
            copyRow.add(UIUtils.createButton("Copy instructions for agent", null,
                    this::copyHttpPrompt));
            copyRow.add(UIUtils.createButton("Copy stdio fallback instructions", null,
                    this::copyStdioPrompt));
            add(copyRow, rowConstraint(row, 8));
        }
    }

    /**
     * Copies the streamable-HTTP "add JIPipe's MCP server" prompt for an AI
     * agent, built from the CURRENT MCP settings (the port, and the bearer
     * token only when require-token is on, read from the shared token file).
     * No values are invented: a missing token file degrades to a tokenless
     * prompt.
     */
    private void copyHttpPrompt() {
        try {
            String url = mcpEndpointUrl();
            UIUtils.copyToClipboard(AcpMcpPromptGenerator.http(url, mcpTokenOrNull()));
        } catch (RuntimeException e) {
            // A copy failure (settings or file read) must not crash the card:
            // log it and leave the clipboard untouched.
            org.slf4j.LoggerFactory.getLogger(JIPipeDesktopCapabilityCard.class)
                    .warn("Copying the MCP HTTP prompt failed: {}", e.toString(), e);
        }
    }

    /**
     * Copies the stdio-fallback prompt (the proxy launch command as a JSON
     * command/args object, plus the token file when require-token is on and
     * the file exists). The proxy command is built by
     * {@link MCPStdioProxyMain#buildLaunchCommand} so the prompt always
     * describes a runnable command.
     */
    private void copyStdioPrompt() {
        try {
            String url = mcpEndpointUrl();
            UIUtils.copyToClipboard(
                    AcpMcpPromptGenerator.stdio(MCPStdioProxyMain.buildLaunchCommand(url), mcpTokenFilePathOrNull()));
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(JIPipeDesktopCapabilityCard.class)
                    .warn("Copying the MCP stdio prompt failed: {}", e.toString(), e);
        }
    }

    /**
     * The local MCP endpoint URL. Prefers the ACTUAL broker port from the
     * discovery file (the configured port may have fallen back to a free one
     * when 8781 was occupied); the discovery file carries the real port and is
     * written when the broker starts and deleted when it stops, so a fresh
     * file (live PID) is trusted. When the file is absent or stale (broker not
     * running / PID gone), falls back to the configured port.
     */
    private static String mcpEndpointUrl() {
        int port = liveBrokerPortOrConfigured();
        return "http://127.0.0.1:" + port + "/mcp";
    }

    /**
     * The broker's actual port from a fresh discovery file (live PID), else the
     * configured port. Reuses {@link SharedServerDiscoveryFile} for the read
     * (no hand-rolled JSON).
     */
    private static int liveBrokerPortOrConfigured() {
        MCPApplicationSettings settings = MCPApplicationSettings.getInstance();
        int configured = settings != null ? settings.getPort() : 8781;
        try {
            // Same path the broker client uses: <userDir>/mcp/discovery.json.
            java.nio.file.Path discovery = org.hkijena.jipipe.utils.PathUtils.getJIPipeUserDir()
                    .resolve("mcp").resolve("discovery.json");
            SharedServerDiscoveryFile.DiscoveryData data = SharedServerDiscoveryFile.read(discovery);
            if (data != null && data.getPort() > 0
                    && SharedServerDiscoveryFile.isPidAlive(data.getPid())) {
                return data.getPort();
            }
        } catch (RuntimeException e) {
            // A failed discovery read is not fatal: fall back to the configured
            // port (the common case when the broker is not running at all).
        }
        return configured;
    }

    /** The shared token file path ({@code <JIPipe user dir>/mcp/token}). */
    private static java.nio.file.Path mcpTokenFile() {
        return org.hkijena.jipipe.utils.PathUtils.getJIPipeUserDir().resolve("mcp").resolve("token");
    }

    /**
     * The bearer token as a string, or null: only when require-token is on AND
     * the token file exists (never invented).
     */
    private static String mcpTokenOrNull() {
        String path = mcpTokenFilePathOrNull();
        if (path == null) {
            return null;
        }
        try {
            String token = java.nio.file.Files.readString(java.nio.file.Path.of(path)).trim();
            return token.isEmpty() ? null : token;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /**
     * The token file path to offer, or null: only when require-token is on AND
     * the token file exists.
     */
    private static String mcpTokenFilePathOrNull() {
        MCPApplicationSettings settings = MCPApplicationSettings.getInstance();
        if (settings != null && settings.isRequireToken()) {
            java.nio.file.Path file = mcpTokenFile();
            if (java.nio.file.Files.isRegularFile(file)) {
                return file.toString();
            }
        }
        return null;
    }

    /**
     * A single-column grid constraint for one card row. The top inset is a
     * pure vertical gap between rows (it does not encode a text size).
     */
    private static GridBagConstraints rowConstraint(int row, int top) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = row;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        c.insets = new Insets(top, 0, 0, 0);
        return c;
    }

    /**
     * The icon on a soft tile. The tile is the icon's own size (a non-text
     * dimension), so no text measurement is involved.
     */
    private static JComponent iconTile(JIPipeCapability capability) {
        Icon icon = capability.getIconPath() != null
                ? JIPipe.RESOURCES.getIcon32(capability.getIconPath())
                : JIPipe.RESOURCES.getIcon32("actions/ai.png");
        JPanel tile = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        tile.setOpaque(false);
        JLabel label = new JLabel(icon);
        label.setOpaque(true);
        label.setBackground(JIPipeDesktopCapabilityCard.softChipBackground(ThemeUtils.getCurrentStyle().getInfoColor()));
        tile.add(label);
        tile.setAlignmentX(LEFT_ALIGNMENT);
        return tile;
    }

    /**
     * The {@code requires}/{@code provides} line in a monospaced font.
     */
    private static JLabel monoLine(JIPipeCapability capability) {
        StringBuilder sb = new StringBuilder();
        sb.append("provides ").append(capability.getId());
        if (capability.getRequires() != null && !capability.getRequires().isEmpty()) {
            sb.append("  ·  requires ").append(String.join(", ", capability.getRequires()));
        }
        JLabel label = new JLabel(sb.toString());
        label.setFont(new Font(Font.MONOSPACED, label.getFont().getStyle(), label.getFont().getSize()));
        label.setForeground(UIManager.getColor("Label.disabledForeground"));
        return label;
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
     * A soft background tinted from a semantic foreground colour: the colour
     * blended 85% toward white, so chips read as pale badges in any theme.
     *
     * @param foreground the semantic colour to tint from
     * @return a pale version of it
     */
    public static Color softChipBackground(Color foreground) {
        return new Color(
                (int) (foreground.getRed() + (255 - foreground.getRed()) * 0.85),
                (int) (foreground.getGreen() + (255 - foreground.getGreen()) * 0.85),
                (int) (foreground.getBlue() + (255 - foreground.getBlue()) * 0.85));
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
            case MISSING:
            case UNAVAILABLE:
            default:
                return UIManager.getColor("Label.disabledForeground");
        }
    }

    /**
     * A measured status chip, shared in shape with the agent list's chip: the
     * label on a soft background, sized from {@link FontMetrics} so no text
     * width is assumed.
     */
    private static final class Chip extends JComponent {
        private final String text;
        private final Color foreground;
        private final Color background;

        Chip(String text, Color foreground) {
            this.text = text;
            this.foreground = foreground;
            this.background = softChipBackground(foreground);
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
