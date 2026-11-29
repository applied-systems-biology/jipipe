package org.hkijena.jipipe.desktop.commons.components.ai;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;

import javax.swing.*;
import java.awt.*;
import java.util.Optional;

/**
 * The consent gate for the agent and MCP automation features. On first use
 * (before the terms have been accepted), shows a modal dialog that explains
 * what the external AI agents and the MCP automation layer can do and what
 * the user should keep in mind, and records the acceptance in the
 * application settings.
 * <p>
 * The dialog wording and layout are verified by eye in the running app; the
 * suite does not exercise the Swing surface of this class.
 */
public final class JIPipeDesktopAgentTermsDialog {

    private JIPipeDesktopAgentTermsDialog() {
    }

    /**
     * Ensures that the agent and automation usage terms have been accepted:
     * returns immediately when the persisted flag is already set, otherwise
     * shows the consent dialog. Accepting persists the flag; declining or
     * dismissing the dialog persists nothing.
     *
     * @param parent the parent component, or null for an ownerless dialog
     * @return true when the terms are accepted now or earlier, false on
     * decline or dismissal
     */
    public static boolean ensureAccepted(Component parent) {
        if (AIApplicationSettings.getInstance().isAgentTermsAccepted()) {
            return true;
        }
        Button accept = Button.custom("I understand, continue",
                JIPipe.RESOURCES.getIcon16("actions/check.png")).asDefault();
        Optional<Button> choice = JIPipeDesktopDialogs.builder(parent, "AI agents and automation")
                .message("External AI agents and the MCP automation layer can read and modify your "
                        + "projects and run operations on your behalf. AI models can make mistakes: "
                        + "carefully check what they suggest before you rely on their results.")
                .content(tipsPanel())
                .buttons(accept)
                .show();
        if (choice.filter(button -> button == accept).isEmpty()) {
            return false;
        }
        AIApplicationSettings.getInstance().setAgentTermsAccepted(true);
        JIPipe.getSettings().saveLater();
        return true;
    }

    /**
     * The tips shown below the consent message: a vertical box of one-line,
     * left-aligned labels with a leading dash. Each label lays out from its
     * own preferred size (no fixed text sizes); the struts are pure gaps.
     */
    private static Box tipsPanel() {
        Box tips = Box.createVerticalBox();
        tips.add(Box.createVerticalStrut(8));
        String[] tipTexts = {
                "Make regular backups of important projects.",
                "Monitor what the agent does: the AI panel shows every step.",
                "JIPipe asks before MCP operations run by default; you can tighten or allow them in the MCP settings."
        };
        for (String tipText : tipTexts) {
            JLabel tip = new JLabel("- " + tipText);
            tip.setAlignmentX(Component.LEFT_ALIGNMENT);
            tips.add(tip);
            tips.add(Box.createVerticalStrut(4));
        }
        return tips;
    }
}
