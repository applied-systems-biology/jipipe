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

package org.hkijena.jipipe.desktop.app.ai.assistant;

import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * The inline permission ask, rendered as the last thing in the conversation
 * (between the transcript and the input box) instead of a floating dialog:
 * a compact card with the tool description and one button per offered
 * option. Built by the AI assistant panel (the presenter's ask sink).
 * <p>
 * Option buttons are ordered by kind (always-decisions first), mirroring the
 * dialog path's ordering.
 */
public final class JIPipeDesktopAcpPermissionCard extends JPanel {

    /**
     * @param toolLabel the tool call description component (pre-styled; never
     *                  null)
     * @param options   the offered options, may be null or empty (then only
     *                  a cancel action is offered)
     * @param choose    called with the picked option (exactly once)
     * @param cancel    called when the card's cancel action is used
     */
    public JIPipeDesktopAcpPermissionCard(JComponent toolLabel,
                                          List<PermissionOption> options,
                                          Consumer<PermissionOption> choose,
                                          Runnable cancel) {
        super(new BorderLayout());
        setOpaque(true);
        setBackground(ThemeUtils.getCurrentStyle().getPanelBackground());
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, ThemeUtils.getCurrentStyle().getBorderColor()),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));

        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        JLabel icon = new JLabel(JIPipe.RESOURCES.getIcon16("actions/ai.png"));
        icon.setVerticalAlignment(SwingConstants.TOP);
        header.add(icon, BorderLayout.WEST);

        JPanel textPanel = new JPanel(new GridLayout(2, 1, 0, 2));
        textPanel.setOpaque(false);
        JLabel titleLabel = new JLabel("Permission request");
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        textPanel.add(titleLabel);
        toolLabel.setOpaque(false);
        textPanel.add(toolLabel);
        header.add(textPanel, BorderLayout.CENTER);
        add(header, BorderLayout.NORTH);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        buttons.setOpaque(false);
        if (options == null || options.isEmpty()) {
            // The agent offered no options: the only possible answer is a
            // cancellation (a plain selected needs an option id to name).
            // With options, the chat input's stop button cancels the prompt,
            // which revokes this card (protocol: pending asks of a cancelled
            // turn are answered cancelled).
            buttons.add(UIUtils.createButton("Deny", null, cancel::run));
        } else {
            for (PermissionOption option : options) {
                buttons.add(UIUtils.createButton(
                        option.name() != null ? option.name() : option.optionId(), null,
                        () -> choose.accept(option)));
            }
        }
        add(buttons, BorderLayout.SOUTH);
    }
}
