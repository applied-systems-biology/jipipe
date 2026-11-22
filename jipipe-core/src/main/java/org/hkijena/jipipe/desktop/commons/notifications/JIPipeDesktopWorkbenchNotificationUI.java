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

package org.hkijena.jipipe.desktop.commons.notifications;

import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.notifications.JIPipeNotification;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationAction;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.desktop.commons.theme.ui.JIPipeDesktopRoundedButtonUI;
import org.hkijena.jipipe.plugins.parameters.library.markup.MarkdownText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeNotificationUIApplicationSettings;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.utils.ui.RoundedLineBorder;

import javax.swing.*;
import java.awt.*;

/**
 * This is the notification inbox system. It is different from the balloon tip
 * notifications (net.java.balloontip.BalloonTip, for example the missing author
 * info prompt or the MCP permission ask) and is currently not actively used.
 */
public class JIPipeDesktopWorkbenchNotificationUI extends JIPipeDesktopWorkbenchPanel {

    private final JIPipeDesktopWorkbenchNotificationInboxUI inboxUI;
    private final JIPipeNotification notification;
    private final boolean blocked;
    private final boolean dismissed;

    /**
     * @param inboxUI      the workbench
     * @param notification the notification instance
     * @param blocked      if blocked
     * @param dismissed    if dismissed
     */
    public JIPipeDesktopWorkbenchNotificationUI(JIPipeDesktopWorkbenchNotificationInboxUI inboxUI, JIPipeNotification notification, boolean blocked, boolean dismissed) {
        super(inboxUI.getDesktopWorkbench());
        this.inboxUI = inboxUI;
        this.notification = notification;
        this.blocked = blocked;
        this.dismissed = dismissed;
        initialize();
    }

    private void initialize() {
        setLayout(new BorderLayout());
        setBorder(UIUtils.createControlBorder());

        JPanel headerPanel = new JPanel();
        headerPanel.setLayout(new BoxLayout(headerPanel, BoxLayout.X_AXIS));

        // Add heading
        JLabel headingLabel = new JLabel(notification.getHeading());
        headingLabel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        headingLabel.setFont(new Font(Font.DIALOG, Font.BOLD, ThemeUtils.getCurrentStyle().getFontSizeLarge()));
        headerPanel.add(headingLabel);
        headerPanel.add(Box.createHorizontalGlue());
        add(headerPanel, BorderLayout.NORTH);

        if (this.blocked) {
            JButton unblockButton = new JButton("Unblock", JIPipe.RESOURCES.getIcon16("actions/eye.png"));
            UIUtils.makeButtonBorderlessWithoutMargin(unblockButton);
            unblockButton.setToolTipText("Unblocks this type of notification");
            unblockButton.addActionListener(e -> unblock());
            headerPanel.add(unblockButton);
        } else {
            JButton blockButton = new JButton(JIPipe.RESOURCES.getIcon16("actions/eye-slash.png"));
            UIUtils.makeButtonFlat25x25(blockButton);
            blockButton.setToolTipText("Blocks this type of notification");
            blockButton.addActionListener(e -> block());
            headerPanel.add(blockButton);

            if (!dismissed) {
                JButton dismissButton = new JButton(JIPipe.RESOURCES.getIcon16("actions/close-tab.png"));
                UIUtils.makeButtonFlat25x25(dismissButton);
                dismissButton.setToolTipText("Dismisses this notification");
                dismissButton.addActionListener(e -> notification.dismiss());
                headerPanel.add(dismissButton);

                // Attach to AI chat: the notification (id, heading, text)
                // rides along with the next prompt, so the agent knows what
                // the user is looking at.
                if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench) {
                    JButton attachButton = new JButton(JIPipe.RESOURCES.getIcon16("actions/attach-path.png"));
                    UIUtils.makeButtonFlat25x25(attachButton);
                    attachButton.setToolTipText("Attach this notification to the AI chat");
                    attachButton.addActionListener(e -> projectWorkbench.getAcpAttachmentTray().add(
                            AcpAttachment.of(AcpAttachment.Kind.Notification,
                                    notification.getHeading(),
                                    notification.getId(),
                                    notification.getDescription() != null
                                            ? new MarkdownText(notification.getDescription()).getMarkdown()
                                            : null)));
                    headerPanel.add(attachButton);
                }
            }
        }

        // Add content
        JTextPane textPane = UIUtils.createBorderlessReadonlyTextPane(new MarkdownText(notification.getDescription()).getRenderedHTML(), true);
        textPane.setOpaque(false);
        textPane.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        add(textPane, BorderLayout.CENTER);

        // Action panel
        JPanel actionPanel = new JPanel();
        actionPanel.setBorder(BorderFactory.createEmptyBorder(8, 4, 4, 4));
        actionPanel.setLayout(new BoxLayout(actionPanel, BoxLayout.X_AXIS));

        actionPanel.add(Box.createHorizontalGlue());
        for (JIPipeNotificationAction action : notification.getActions()) {
            JButton actionButton = new JButton(action.getLabel(), action.getIcon());
            actionButton.setFont(new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeLarge()));
            actionButton.setToolTipText(action.getTooltip());
            actionButton.setBorder(BorderFactory.createCompoundBorder(new RoundedLineBorder(new Color(0xabb8c3), 1, 4),
                    BorderFactory.createEmptyBorder(8, 8, 8, 8)));
            if (action.getStyle().getBackground() != null) {
                actionButton.setBackground(action.getStyle().getBackground());
            }
            if (action.getStyle().getText() != null) {
                actionButton.setForeground(action.getStyle().getText());
            }
            actionButton.setUI(new JIPipeDesktopRoundedButtonUI(4, actionButton.getBackground().darker(), actionButton.getBackground().darker()));
            actionButton.addActionListener(e -> {
                action.getAction().accept(getDesktopWorkbench());
                if (action.isDismiss())
                    notification.dismiss();
            });
            actionPanel.add(Box.createHorizontalStrut(4));
            actionPanel.add(actionButton);
        }

        add(actionPanel, BorderLayout.SOUTH);
    }

    private void block() {
        if (JIPipeDesktopDialogs.confirm(getDesktopWorkbench().getWindow(), "Block notification", "Do you really want to block all future notifications of " +
                "the type '" + notification.getHeading() + "'?")) {
            JIPipeNotificationUIApplicationSettings.getInstance().getBlockedNotifications().add(notification.getId());
            JIPipeNotificationUIApplicationSettings.getInstance().emitParameterChangedEvent("blocked-action-notifications");
            notification.dismiss();
        }
    }

    private void unblock() {
        JIPipeNotificationUIApplicationSettings.getInstance().getBlockedNotifications().remove(notification.getId());
        JIPipeNotificationUIApplicationSettings.getInstance().emitParameterChangedEvent("blocked-action-notifications");
    }
}
