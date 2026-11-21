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

package org.hkijena.jipipe.desktop.app.chat.ui;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.content.JIPipeDesktopAcpMarkdownContentUI;
import org.hkijena.jipipe.desktop.app.chat.content.JIPipeDesktopAcpTextContentUI;
import org.hkijena.jipipe.desktop.app.chat.events.JIPipeDesktopAcpChatLogEntriesAddedEvent;
import org.hkijena.jipipe.desktop.app.chat.events.JIPipeDesktopAcpChatLogEntriesAddedEventListener;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * Renders the ACP chat log: one form row per {@link JIPipeDesktopAcpChatLogEntry}
 * (icon + title + optional secondary title, a copy button when the entry has
 * content, and the content rendered inline below).
 * <p>
 * Subscribes to the log's entries event. A <em>new</em> entry appends a row;
 * a <em>merged</em> entry (a streamed chunk with the same message id as the
 * last entry) updates the last row's content in place, so token streaming
 * reads as one growing message rather than a new row per chunk; a cleared log
 * (a history load) re-renders from scratch. Extracted and simplified from the
 * donated {@code JIPipeDesktopChatLogUI}: the attachment chips, the
 * structured-input renderers, the detail-expander toggle (none exist on
 * master), and the separate "active status" spinner (ACP streaming is handled
 * by the merge, not a progress preview) are not ported - content is rendered
 * inline.
 */
public class JIPipeDesktopAcpChatLogUI extends JIPipeDesktopWorkbenchPanel
        implements JIPipeDesktopAcpChatLogEntriesAddedEventListener {

    private final JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
    private JIPipeDesktopAcpChatLog chatLog = new JIPipeDesktopAcpChatLog();

    /**
     * The content panel of the last rendered row (null when the last row has
     * no content). A streamed merge re-renders this panel in place.
     */
    private JPanel lastContentHolder;
    /**
     * The last rendered entry, by identity - the merge target.
     */
    private JIPipeDesktopAcpChatLogEntry lastRenderedEntry;

    public JIPipeDesktopAcpChatLogUI(JIPipeDesktopWorkbench workbench) {
        super(workbench);
        this.chatLog.getEntriesAddedEventEmitter().subscribe(this);
        initialize();
    }

    private void initialize() {
        setLayout(new BorderLayout());
        add(formPanel, BorderLayout.CENTER);
    }

    public JIPipeDesktopAcpChatLog getChatLog() {
        return chatLog;
    }

    public void setChatLog(JIPipeDesktopAcpChatLog chatLog) {
        if (this.chatLog != chatLog) {
            this.chatLog.getEntriesAddedEventEmitter().unsubscribe(this);
            this.chatLog = chatLog;
            this.chatLog.getEntriesAddedEventEmitter().subscribe(this);
            reloadChatLog();
        }
    }

    public void reloadChatLog() {
        formPanel.clear();
        lastContentHolder = null;
        lastRenderedEntry = null;
        for (JIPipeDesktopAcpChatLogEntry entry : chatLog.getEntries()) {
            renderRow(entry);
        }
    }

    @Override
    public void onChatLogEntriesAdded(JIPipeDesktopAcpChatLogEntriesAddedEvent event) {
        if (event.isCleared()) {
            formPanel.clear();
            lastContentHolder = null;
            lastRenderedEntry = null;
            for (JIPipeDesktopAcpChatLogEntry entry : event.getEntries()) {
                renderRow(entry);
            }
            return;
        }
        JIPipeDesktopAcpChatLogEntry entry = event.getEntries().isEmpty()
                ? null : event.getEntries().iterator().next();
        if (entry == null) {
            return;
        }
        if (entry == lastRenderedEntry) {
            // A streamed merge updated the last row in place: re-render its
            // content without adding a row.
            if (lastContentHolder != null) {
                lastContentHolder.removeAll();
                JComponent content = contentComponent(entry);
                if (content != null) {
                    lastContentHolder.add(content, BorderLayout.CENTER);
                }
                lastContentHolder.revalidate();
                lastContentHolder.repaint();
            }
        } else {
            renderRow(entry);
        }
        scrollToEnd();
    }

    private void renderRow(JIPipeDesktopAcpChatLogEntry entry) {
        if (entry.getType() == null) {
            return;
        }
        lastRenderedEntry = entry;
        lastContentHolder = null;

        JPanel entryPanel = UIUtils.boxHorizontal();

        String titleText = (entry.getTitle() != null && !entry.getTitle().isEmpty())
                ? entry.getTitle()
                : entry.getType().getTitle();
        JLabel titleLabel = new JLabel(titleText);
        titleLabel.setForeground(ThemeUtils.getCurrentStyle().getIconBaseColor());
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        entryPanel.add(titleLabel);

        String secondaryIconName = entry.getSecondaryIcon();
        if (secondaryIconName != null && !secondaryIconName.isEmpty()) {
            entryPanel.add(Box.createHorizontalStrut(8));
            entryPanel.add(new JLabel(JIPipe.RESOURCES.getIcon16(secondaryIconName)));
        }
        String secondaryTitleText = entry.getSecondaryTitle();
        if (secondaryTitleText != null && !secondaryTitleText.isEmpty()) {
            JLabel secondaryTitleLabel = new JLabel(secondaryTitleText);
            secondaryTitleLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            secondaryTitleLabel.setFont(secondaryTitleLabel.getFont().deriveFont(Font.ITALIC));
            entryPanel.add(Box.createHorizontalStrut(8));
            entryPanel.add(secondaryTitleLabel);
        }

        boolean hasContent = !StringUtils.isNullOrEmpty(entry.getContent());
        if (hasContent) {
            entryPanel.add(Box.createHorizontalGlue());
            JButton copyButton = UIUtils.createIconOnlyButton("Copy to clipboard",
                    JIPipe.RESOURCES.getIcon16Inverted("actions/edit-copy.png"),
                    () -> UIUtils.copyToClipboard(entry.getContent()));
            UIUtils.makeButtonFlatWithSize(copyButton, 16, 2);
            copyButton.setBorder(null);
            copyButton.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            entryPanel.add(copyButton);
        }

        String iconName = (entry.getIcon() != null && !entry.getIcon().isEmpty())
                ? entry.getIcon()
                : entry.getType().getIconName();
        JComponent iconComponent = new JLabel(JIPipe.RESOURCES.getIcon16(iconName));

        formPanel.addToForm(entryPanel, iconComponent);

        if (hasContent) {
            JPanel contentPanel = new JPanel(new BorderLayout());
            contentPanel.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 1, 0, 0, ThemeUtils.getCurrentStyle().getBorderColor()),
                    BorderFactory.createEmptyBorder(4, 16, 4, 4)));
            JComponent content = contentComponent(entry);
            if (content != null) {
                contentPanel.add(content, BorderLayout.CENTER);
                formPanel.addToForm(contentPanel, null);
                lastContentHolder = contentPanel;
            }
        }
        scrollToEnd();
    }

    /**
     * @return the content component for the entry's content type, or null when
     *         the type has no content to render
     */
    private JComponent contentComponent(JIPipeDesktopAcpChatLogEntry entry) {
        switch (entry.getType().getContentType()) {
            case Markdown:
                return new JIPipeDesktopAcpMarkdownContentUI(entry.getContent());
            case Text:
                return new JIPipeDesktopAcpTextContentUI(entry.getContent());
            case None:
            default:
                return null;
        }
    }

    private void scrollToEnd() {
        UIUtils.invokeScrollToBottom(formPanel.getScrollPane());
    }
}
