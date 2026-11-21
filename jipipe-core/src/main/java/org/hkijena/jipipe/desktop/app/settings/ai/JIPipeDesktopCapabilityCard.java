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
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;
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
        }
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
                    // MCP card opens the MCP server section, the others the
                    // AI feature section.
                    String sheetId = "ai:mcp".equals(capabilityId)
                            ? MCPApplicationSettings.ID
                            : AIApplicationSettings.ID;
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
