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
import org.jdesktop.swingx.JXTextField;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The agent's ask, rendered as its own box in the conversation (between the
 * transcript and the input box, or inside the fallback dialog): a card with a
 * primary-colored border (the chat panel's control shape), a header with the
 * ask's kind, one vertical radio row per offered option (name plus the
 * optional description an agent may attach through the option's {@code
 * _meta}), a radio free-text row ("Other", a {@link JXTextField} with a
 * prompt), and a Discard / Continue footer.
 * <p>
 * The radios are custom-painted (anti-aliased ring, primary-colored ring and
 * dot when selected); every row is clickable as a whole, not only the radio.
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

    /** The gap between the card's sections (header, body, footer), in px. */
    private static final int SECTION_GAP = 8;

    /** The gap between radio rows, in px. */
    private static final int ROW_GAP = 6;

    /** The card's inner padding between the border and the content, in px. */
    private static final int PADDING = 12;

    private final ButtonGroup radioGroup = new ButtonGroup();
    private final JTextField otherField = new JXTextField("Answer with your own text");
    private final JRadioButton otherRadio = new JRadioButton();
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
        super(new BorderLayout(0, SECTION_GAP));
        this.choose = choose;
        this.freeText = freeText;
        this.cancel = cancel;
        setOpaque(true);
        setBackground(ThemeUtils.getCurrentStyle().getPanelBackground());
        setBorder(BorderFactory.createCompoundBorder(
                UIUtils.createControlBorder(ThemeUtils.getCurrentStyle().getPrimaryColor()),
                UIUtils.createEmptyBorder(PADDING)));

        add(buildHeader(meta), BorderLayout.NORTH);
        add(buildBody(toolCall, options), BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout(8, 0));
        footer.setOpaque(false);
        // The dialog footers' convention (the #1341 UX review): the dismissal
        // anchored alone at the left edge, the actions right-anchored with
        // the affirmative (default) one right-most and filled as the primary.
        JButton discardButton = UIUtils.createButton("Discard", null, this::discard);
        discardButton.setPreferredSize(new Dimension(discardButton.getPreferredSize().width,
                UIUtils.DIALOG_BUTTON_HEIGHT));
        footer.add(discardButton, BorderLayout.WEST);
        continueButton = UIUtils.createButton("Continue", null, this::confirm);
        continueButton.setEnabled(false);
        UIUtils.styleAsPrimaryButton(continueButton);
        continueButton.setPreferredSize(new Dimension(continueButton.getPreferredSize().width,
                UIUtils.DIALOG_BUTTON_HEIGHT));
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
            body.add(Box.createVerticalStrut(2));
        }
        String subheading = subheadingOf(toolCall);
        if (subheading != null) {
            JLabel subheadingLabel = new JLabel("<html>" + escapeHtml(subheading) + "</html>");
            subheadingLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            subheadingLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(subheadingLabel);
            body.add(Box.createVerticalStrut(SECTION_GAP));
        }

        if (options != null) {
            for (PermissionOption option : options) {
                body.add(buildOptionRow(option));
                body.add(Box.createVerticalStrut(ROW_GAP));
            }
        }
        if (freeText != null) {
            body.add(buildOtherRow());
        }
        return body;
    }

    /**
     * One vertical radio row: the custom-painted radio with the option's name
     * and its description stacked to the right, the description aligned under
     * the name by the layout (no measured offsets). The whole row selects the
     * radio, not only the radio control itself.
     */
    private JComponent buildOptionRow(PermissionOption option) {
        JRadioButton radio = createRadio();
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

        JPanel row = rowWithRadio(radio, labels);
        selectRowOnClick(row, radio);
        return row;    }

    /** @param option the option @return the label rows its cell needs */
    private static int optionDescriptionCount(PermissionOption option) {
        return descriptionOf(option) != null ? 2 : 1;
    }

    /**
     * The free-text row: the same radio with the prompt field to its right.
     * Typing selects it; picking an option clears the field.
     */
    private JComponent buildOtherRow() {
        otherField.setColumns(24);
        otherField.setBorder(UIUtils.createEmptyBorder(0));
        otherField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                if (!otherRadio.isSelected()) {
                    otherRadio.setSelected(true);
                }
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
        otherRadio.addItemListener(e -> {
            if (e.getStateChange() == java.awt.event.ItemEvent.DESELECTED) {
                otherField.setText("");
            }
            updateContinueState();
        });
        radioGroup.add(otherRadio);

        JPanel row = rowWithRadio(otherRadio, otherField);
        return row;
    }

    /**
     * Lays out one radio row: the radio at the left, the content to its
     * right (top-aligned, so a two-line option row hangs under its name).
     */
    private JPanel rowWithRadio(JRadioButton radio, JComponent content) {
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
        row.add(content, constraints);
        return row;
    }

    /** Makes the whole row select the radio (the radio's own click included). */
    private static void selectRowOnClick(JComponent row, JRadioButton radio) {
        MouseAdapter selectOnClick = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (!radio.isSelected()) {
                    radio.setSelected(true);
                }
            }
        };
        row.addMouseListener(selectOnClick);
        for (Component child : row.getComponents()) {
            child.addMouseListener(selectOnClick);
            if (child instanceof Container container) {
                for (Component grandChild : container.getComponents()) {
                    grandChild.addMouseListener(selectOnClick);
                }
            }
        }
    }

    /**
     * Creates a radio with the custom-painted icon (anti-aliased ring; ring
     * and dot in the primary color when selected).
     */
    private JRadioButton createRadio() {
        JRadioButton radio = new JRadioButton();
        radio.setOpaque(false);
        radio.setBackground(getBackground());
        radio.setFocusPainted(false);
        radio.setIcon(new AskRadioIcon());
        return radio;
    }

    /** Enables Continue exactly when an answer is available. */
    private void updateContinueState() {
        if (otherRadio.isSelected()) {
            continueButton.setEnabled(!otherField.getText().isBlank());
        } else {
            continueButton.setEnabled(selected != null);
        }
    }

    /** The Discard action: ends the ask without an answer. */
    private void discard() {
        cancel.run();
    }

    /** The Continue action: delivers the picked option or the free text. */
    private void confirm() {
        String text = otherField.getText();
        if (otherRadio.isSelected() && text != null && !text.isBlank()) {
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

    /**
     * The ask's radio icon: an anti-aliased ring, muted when unselected and
     * in the primary color with a primary dot when selected. State-aware:
     * {@code paintIcon} receives the button and reads its selection.
     */
    private static final class AskRadioIcon implements Icon {

        /** Matches the app's 16 px icon rhythm. */
        private static final int SIZE = 16;

        @Override
        public int getIconWidth() {
            return SIZE;
        }

        @Override
        public int getIconHeight() {
            return SIZE;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D graphics = (Graphics2D) g.create();
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,
                    RenderingHints.VALUE_STROKE_PURE);
            try {
                boolean selected = c instanceof JToggleButton button && button.isSelected();
                graphics.setStroke(new BasicStroke(1.2f));
                graphics.setColor(selected
                        ? ThemeUtils.getCurrentStyle().getPrimaryColor()
                        : ThemeUtils.getCurrentStyle().getTextMuted());
                graphics.drawOval(x + 1, y + 1, SIZE - 3, SIZE - 3);
                if (selected) {
                    int dot = SIZE / 3;
                    graphics.fillOval(x + (SIZE - dot) / 2, y + (SIZE - dot) / 2, dot, dot);
                }
            } finally {
                graphics.dispose();
            }
        }
    }
}
