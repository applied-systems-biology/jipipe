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
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The agent's ask, rendered as its own box in the conversation (between the
 * transcript and the input box, or inside the fallback dialog): a card with a
 * primary-colored border (the chat panel's control shape), a header with the
 * ask's kind, one radio row per offered option (name plus the optional
 * description an agent may attach through the option's {@code _meta}), a
 * free-text "Other" row, and a Discard / Continue footer. Vertical and
 * self-contained, like the reference chat UIs.
 * <p>
 * The header says "Question" when the agent marked the ask as one through the
 * request's {@code _meta} ({@link #ASK_KIND_META_KEY}), and "Permission
 * request" otherwise (the schema has no neutral option kind, so an unmarked
 * ask is treated as a permission).
 * <p>
 * The free-text answer is only offered when the owner can actually deliver it
 * (the inline card in the AI panel): the protocol's selected outcome must
 * name one of the agent's option ids, so free text travels as the user's
 * next prompt after the ask ends cancelled. The dialog fallback passes
 * {@code null} and the row is hidden.
 */
public final class JIPipeDesktopAcpPermissionCard extends JPanel {

    /**
     * The {@code _meta} key an agent may set on a permission option to
     * describe it: the card shows the value under the option's name. A
     * client-side display hint; agents that omit it get name-only rows.
     */
    public static final String DESCRIPTION_META_KEY = "jipipe:description";

    /**
     * The {@code _meta} key an agent may set on the request to mark the ask
     * as a question ({@code "question"}) rather than a tool permission: the
     * card's header then says "Question". Without it the header says
     * "Permission request" (the schema has no neutral option kind, so the
     * mark is the only reliable signal).
     */
    public static final String ASK_KIND_META_KEY = "jipipe:ask";

    /** The {@code jipipe:ask} value that renders the header as a question. */
    public static final String ASK_KIND_QUESTION = "question";

    private final ButtonGroup radioGroup = new ButtonGroup();
    private final JTextField otherField = new JTextField();
    private final JButton continueButton;
    private final Consumer<PermissionOption> choose;
    private final Consumer<String> freeText;
    private final Runnable cancel;
    /** The radio option currently picked, or null (then only "Other" counts). */
    private PermissionOption selected;

    /**
     * @param toolCall  the tool call the ask belongs to (title, name, kind)
     * @param options   the offered options, already ordered; may be null or
     *                  empty (then only a discard is possible)
     * @param meta      the request's {@code _meta} extension map (display
     *                  hints), or null
     * @param choose    called with the picked option (exactly once)
     * @param freeText  called with the "Other" text (exactly once), or null
     *                  to hide the free-text row
     * @param cancel    called when the card's discard action is used
     */
    public JIPipeDesktopAcpPermissionCard(ToolCallUpdate toolCall,
                                          List<PermissionOption> options,
                                          Map<String, Object> meta,
                                          Consumer<PermissionOption> choose,
                                          Consumer<String> freeText,
                                          Runnable cancel) {
        super(new BorderLayout(0, 8));
        this.choose = choose;
        this.freeText = freeText;
        this.cancel = cancel;
        setOpaque(true);
        setBackground(ThemeUtils.getCurrentStyle().getPanelBackground());
        setBorder(UIUtils.createControlBorder(ThemeUtils.getCurrentStyle().getPrimaryColor()));

        add(buildHeader(meta), BorderLayout.NORTH);
        add(buildBody(toolCall, options), BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout(8, 0));
        footer.setOpaque(false);
        JButton discardButton = UIUtils.createButton("Discard", null, this::discard);
        footer.add(discardButton, BorderLayout.WEST);
        continueButton = UIUtils.createButton("Continue", null, this::confirm);
        continueButton.setEnabled(false);
        continueButton.setFont(continueButton.getFont().deriveFont(Font.BOLD));
        footer.add(continueButton, BorderLayout.EAST);
        add(footer, BorderLayout.SOUTH);
    }

    /** The header: the question mark icon and the ask's kind as the title. */
    private JComponent buildHeader(Map<String, Object> meta) {
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        JLabel icon = new JLabel(JIPipe.RESOURCES.getIcon16("actions/dialog-question.png"));
        icon.setVerticalAlignment(SwingConstants.TOP);
        header.add(icon, BorderLayout.WEST);
        JLabel titleLabel = new JLabel(isQuestionAsk(meta) ? "Question" : "Permission request");
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        titleLabel.setVerticalAlignment(SwingConstants.TOP);
        header.add(titleLabel, BorderLayout.CENTER);
        return header;
    }

    /**
     * The body: the tool call as the heading (bold) with the tool name and
     * kind as the muted line under it, then one radio row per option and the
     * free-text row.
     */
    private JComponent buildBody(ToolCallUpdate toolCall, List<PermissionOption> options) {
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));

        String heading = toolCall != null && toolCall.title() != null && !toolCall.title().isBlank()
                ? toolCall.title()
                : toolCall != null && toolCall.name() != null ? toolCall.name() : null;
        if (heading != null) {
            JLabel headingLabel = new JLabel("<html>" + escapeHtml(heading) + "</html>");
            headingLabel.setFont(headingLabel.getFont().deriveFont(Font.BOLD));
            headingLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(headingLabel);
            body.add(Box.createVerticalStrut(4));
        }
        String subheading = subheadingOf(toolCall);
        if (subheading != null) {
            JLabel subheadingLabel = new JLabel("<html>" + escapeHtml(subheading) + "</html>");
            subheadingLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            subheadingLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(subheadingLabel);
            body.add(Box.createVerticalStrut(6));
        }

        if (options != null) {
            for (PermissionOption option : options) {
                body.add(buildOptionRow(option));
                body.add(Box.createVerticalStrut(4));
            }
        }
        if (freeText != null) {
            body.add(buildOtherRow());
        }
        return body;
    }

    /**
     * One vertical radio row: an empty radio (the picker) with the option's
     * name and its description stacked to the right, the description aligned
     * under the name by the layout (no measured offsets).
     */
    private JComponent buildOptionRow(PermissionOption option) {
        JRadioButton radio = new JRadioButton();
        radio.setOpaque(false);
        radio.setBackground(getBackground());
        radio.addItemListener(e -> {
            if (e.getStateChange() == java.awt.event.ItemEvent.SELECTED) {
                selected = option;
            }
            updateContinueState();
        });
        radioGroup.add(radio);

        JPanel labels = new JPanel(new GridLayout(optionDescriptionCount(option), 1, 0, 1));
        labels.setOpaque(false);
        JLabel nameLabel = new JLabel("<html>"
                + escapeHtml(option.name() != null && !option.name().isBlank()
                ? option.name()
                : option.optionId())
                + "</html>");
        nameLabel.setVerticalAlignment(SwingConstants.TOP);
        labels.add(nameLabel);
        String description = descriptionOf(option);
        if (description != null) {
            JLabel descriptionLabel = new JLabel("<html>" + escapeHtml(description) + "</html>");
            descriptionLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            descriptionLabel.setFont(descriptionLabel.getFont()
                    .deriveFont(descriptionLabel.getFont().getSize2D() - 1f));
            descriptionLabel.setVerticalAlignment(SwingConstants.TOP);
            labels.add(descriptionLabel);
        }

        JPanel row = new JPanel(new GridBagLayout());
        row.setOpaque(false);
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.gridy = 0;
        constraints.anchor = GridBagConstraints.LINE_START;
        constraints.insets = new Insets(0, 0, 0, 6);
        row.add(radio, constraints);
        constraints.gridx = 1;
        constraints.weightx = 1.0;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.insets = new Insets(0, 0, 0, 0);
        row.add(labels, constraints);
        return row;
    }

    /** @param option the option @return the label rows its cell needs */
    private static int optionDescriptionCount(PermissionOption option) {
        return descriptionOf(option) != null ? 2 : 1;
    }

    /** The free-text row: the edit icon and the input that deselects the radios. */
    private JComponent buildOtherRow() {
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.setOpaque(false);
        JLabel icon = new JLabel(JIPipe.RESOURCES.getIcon16("actions/accessories-text-editor.png"));
        row.add(icon, BorderLayout.WEST);
        otherField.setToolTipText("Answer with your own text");
        otherField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                radioGroup.clearSelection();
                selected = null;
                updateContinueState();
            }

            @Override
            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                updateContinueState();
            }

            @Override
            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                updateContinueState();
            }
        });
        row.add(otherField, BorderLayout.CENTER);
        return row;
    }

    /** Enables Continue exactly when an answer is available. */
    private void updateContinueState() {
        continueButton.setEnabled(selected != null || !otherField.getText().isBlank());
    }

    /** The Discard action: ends the ask without an answer. */
    private void discard() {
        cancel.run();
    }

    /** The Continue action: delivers the picked option or the free text. */
    private void confirm() {
        String text = otherField.getText();
        if (text != null && !text.isBlank()) {
            freeText.accept(text.strip());
        } else if (selected != null) {
            choose.accept(selected);
        }
    }

    /**
     * @param meta the request's {@code _meta} extension map, or null
     * @return whether the agent marked the ask as a question (the header
     *         then says "Question" instead of "Permission request")
     */
    private static boolean isQuestionAsk(Map<String, Object> meta) {
        return meta != null && ASK_KIND_QUESTION.equals(meta.get(ASK_KIND_META_KEY));
    }

    /** The muted line under the heading: the tool name with its kind. */
    private static String subheadingOf(ToolCallUpdate toolCall) {
        if (toolCall == null) {
            return null;
        }
        String name = toolCall.name();
        String kind = toolCall.kind() != null ? toolCall.kind().value() : null;
        if (name == null || name.isBlank()) {
            return null;
        }
        return name + (kind != null ? " (" + kind + ")" : "");
    }

    /** The option's {@code _meta} description, or null. */
    private static String descriptionOf(PermissionOption option) {
        Map<String, Object> meta = option.meta();
        if (meta == null) {
            return null;
        }
        Object value = meta.get(DESCRIPTION_META_KEY);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    /** Escapes the HTML entities that would change the displayed text. */
    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
