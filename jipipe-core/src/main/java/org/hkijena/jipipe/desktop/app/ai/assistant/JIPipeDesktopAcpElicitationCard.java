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

import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import org.hkijena.jipipe.api.acp.AcpElicitationField;
import org.hkijena.jipipe.api.acp.AcpElicitationForm;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.jdesktop.swingx.JXTextField;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The form card for one agent elicitation ({@code elicitation/create},
 * form mode): the agent's message, one editor row per schema field, and the
 * three distinct outcomes the protocol requires. Submit answers
 * {@code accept} with the validated content, Decline answers
 * {@code decline}, and the discard action (and a window close) answers
 * {@code cancel}.
 * <p>
 * The field model and the validation live in {@link AcpElicitationForm}; this
 * card only lays out widgets and collects raw values. A required field the
 * form cannot render (an unknown schema type from a newer agent) disables
 * Submit and tells the user to decline, so an answer that violates the
 * agent's schema can never be sent.
 * <p>
 * The dialog footers' convention (the #1341 UX review): the dismissal
 * anchored alone at the left edge, the actions right-anchored with the
 * affirmative (default) one right-most and filled as the primary.
 */
public class JIPipeDesktopAcpElicitationCard extends JPanel {

    /** The gap between the card's sections (header, body, footer), in px. */
    private static final int SECTION_GAP = 8;

    /** The gap between field rows, in px. */
    private static final int ROW_GAP = 6;

    /** The card's inner padding between the border and the content, in px. */
    private static final int PADDING = 12;

    private final AcpElicitationForm form;
    private final Consumer<Map<String, Object>> accept;
    private final Runnable decline;
    private final Runnable cancel;

    /** One editor row: the field and the widget(s) collecting its raw value. */
    private final List<FieldRow> rows = new ArrayList<>();
    private final List<JCheckBox> multiCheckBoxes = new ArrayList<>();

    private final JLabel problemLabel = new JLabel();
    private final JButton submitButton;

    /**
     * @param request the agent's elicitation request (message and schema)
     * @param accept  called with the validated content when the user submits
     * @param decline called when the user explicitly declines
     * @param cancel  called when the user dismisses the card without an answer
     */
    public JIPipeDesktopAcpElicitationCard(CreateElicitationRequest request,
                                           Consumer<Map<String, Object>> accept,
                                           Runnable decline,
                                           Runnable cancel) {
        this.accept = accept;
        this.decline = decline;
        this.cancel = cancel;
        this.form = AcpElicitationForm.of(request != null ? request.requestedSchema() : null);
        setOpaque(true);
        setBackground(ThemeUtils.getCurrentStyle().getPanelBackground());
        setBorder(BorderFactory.createCompoundBorder(
                UIUtils.createControlBorder(ThemeUtils.getCurrentStyle().getPrimaryColor()),
                UIUtils.createEmptyBorder(PADDING)));
        setLayout(new BorderLayout(0, SECTION_GAP));

        add(buildHeader(request), BorderLayout.NORTH);
        add(buildBody(request), BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout(8, 0));
        footer.setOpaque(false);
        JButton discardButton = UIUtils.createButton("Discard", null, this::discard);
        discardButton.setPreferredSize(new Dimension(discardButton.getPreferredSize().width,
                UIUtils.DIALOG_BUTTON_HEIGHT));
        footer.add(discardButton, BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actions.setOpaque(false);
        JButton declineButton = UIUtils.createButton("Decline", null, this::doDecline);
        declineButton.setPreferredSize(new Dimension(declineButton.getPreferredSize().width,
                UIUtils.DIALOG_BUTTON_HEIGHT));
        actions.add(declineButton);
        submitButton = UIUtils.createButton("Submit", null, this::doSubmit);
        submitButton.setPreferredSize(new Dimension(submitButton.getPreferredSize().width,
                UIUtils.DIALOG_BUTTON_HEIGHT));
        UIUtils.styleAsPrimaryButton(submitButton);
        actions.add(submitButton);
        footer.add(actions, BorderLayout.EAST);
        add(footer, BorderLayout.SOUTH);

        updateSubmitState();
    }

    /** The header: the question mark icon and the card's title. */
    private JComponent buildHeader(CreateElicitationRequest request) {
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        JLabel icon = new JLabel(JIPipe.RESOURCES.getIcon16("actions/dialog-question.png"));
        icon.setVerticalAlignment(SwingConstants.TOP);
        header.add(icon, BorderLayout.WEST);
        JLabel titleLabel = new JLabel("Question");
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        titleLabel.setVerticalAlignment(SwingConstants.TOP);
        header.add(titleLabel, BorderLayout.CENTER);
        String message = request != null ? request.message() : null;
        if (message != null && !message.isBlank()) {
            JLabel messageLabel = new JLabel("<html>" + escapeHtml(message) + "</html>");
            messageLabel.setVerticalAlignment(SwingConstants.TOP);
            header.add(messageLabel, BorderLayout.SOUTH);
        }
        return header;
    }

    /** The body: one editor row per schema field, then the problem line. */
    private JComponent buildBody(CreateElicitationRequest request) {
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));

        if (request != null && request.requestedSchema() != null
                && request.requestedSchema().description() != null
                && !request.requestedSchema().description().isBlank()) {
            JLabel schemaDescription = new JLabel("<html>"
                    + escapeHtml(request.requestedSchema().description()) + "</html>");
            schemaDescription.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            schemaDescription.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(schemaDescription);
            body.add(Box.createVerticalStrut(SECTION_GAP));
        }

        List<String> unrenderable = form.requiredUnrenderableFields();
        for (AcpElicitationField field : form.fields()) {
            if (field.renderable()) {
                body.add(buildFieldRow(field));
            } else {
                body.add(buildUnsupportedRow(field));
            }
            body.add(Box.createVerticalStrut(ROW_GAP));
        }
        if (!unrenderable.isEmpty()) {
            JLabel unsupportedNotice = new JLabel("<html>JIPipe cannot display the fields "
                    + escapeHtml(unrenderable.toString()) + ". Decline this question and ask the agent "
                    + "to use a supported form.</html>");
            unsupportedNotice.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            unsupportedNotice.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(unsupportedNotice);
            body.add(Box.createVerticalStrut(ROW_GAP));
        }

        problemLabel.setForeground(ThemeUtils.getCurrentStyle().getDangerColor());
        problemLabel.setVisible(false);
        problemLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(problemLabel);
        return body;
    }

    /** One editor row for a renderable field: the label and its widget(s). */
    private JComponent buildFieldRow(AcpElicitationField field) {
        JPanel row = new JPanel(new BorderLayout(8, 2));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel label = new JLabel("<html>" + escapeHtml(field.displayTitle()) + "</html>");
        label.setVerticalAlignment(SwingConstants.TOP);
        row.add(label, BorderLayout.WEST);

        JPanel editor = new JPanel();
        editor.setOpaque(false);
        editor.setLayout(new BoxLayout(editor, BoxLayout.Y_AXIS));
        switch (field.kind()) {
            case TEXT:
            case INTEGER:
            case NUMBER:
                editor.add(buildTextFieldRow(field));
                break;
            case BOOLEAN:
                editor.add(buildBooleanRow(field));
                break;
            case SINGLE_CHOICE:
                editor.add(buildSingleChoiceRows(field));
                break;
            case MULTI_CHOICE:
                editor.add(buildMultiChoiceRows(field));
                break;
            case UNSUPPORTED:
            default:
                break;
        }
        if (field.description() != null && !field.description().isBlank()) {
            JLabel description = new JLabel("<html>" + escapeHtml(field.description()) + "</html>");
            description.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            description.setFont(description.getFont().deriveFont(description.getFont().getSize2D() - 1f));
            description.setVerticalAlignment(SwingConstants.TOP);
            description.setAlignmentX(Component.LEFT_ALIGNMENT);
            editor.add(description);
        }
        row.add(editor, BorderLayout.CENTER);
        return row;
    }

    private JComponent buildTextFieldRow(AcpElicitationField field) {
        JXTextField input = new JXTextField(field.displayTitle());
        if (field.defaultValue() != null) {
            input.setText(String.valueOf(field.defaultValue()));
        }
        input.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                updateSubmitState();
            }

            @Override
            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                updateSubmitState();
            }

            @Override
            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                updateSubmitState();
            }
        });
        rows.add(new FieldRow(field, () -> {
            String text = input.getText();
            return text != null && !text.isBlank() ? text : null;
        }));
        return input;
    }

    private JComponent buildBooleanRow(AcpElicitationField field) {
        JCheckBox checkBox = new JCheckBox();
        checkBox.setOpaque(false);
        checkBox.setSelected(Boolean.TRUE.equals(field.defaultValue()));
        checkBox.addItemListener(e -> updateSubmitState());
        rows.add(new FieldRow(field, () -> checkBox.isSelected()));
        JPanel holder = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        holder.setOpaque(false);
        holder.setAlignmentX(Component.LEFT_ALIGNMENT);
        holder.add(checkBox);
        return holder;
    }

    private JComponent buildSingleChoiceRows(AcpElicitationField field) {
        ButtonGroup group = new ButtonGroup();
        JPanel holder = new JPanel();
        holder.setOpaque(false);
        holder.setLayout(new BoxLayout(holder, BoxLayout.Y_AXIS));
        holder.setAlignmentX(Component.LEFT_ALIGNMENT);
        List<JRadioButton> radios = new ArrayList<>();
        for (int i = 0; i < field.choices().size(); i++) {
            String choice = field.choices().get(i);
            String choiceLabel = i < field.choiceLabels().size() ? field.choiceLabels().get(i) : choice;
            JRadioButton radio = new JRadioButton(choiceLabel);
            radio.setOpaque(false);
            radio.setActionCommand(choice);
            group.add(radio);
            radio.addItemListener(e -> updateSubmitState());
            radios.add(radio);
            holder.add(radio);
        }
        // preselect the schema default, else nothing (required fields then
        // block Submit until the user picks one)
        if (field.defaultValue() != null) {
            for (JRadioButton radio : radios) {
                if (choiceEquals(radio.getActionCommand(), field.defaultValue())) {
                    radio.setSelected(true);
                    break;
                }
            }
        }
        rows.add(new FieldRow(field, () -> {
            for (JRadioButton radio : radios) {
                if (radio.isSelected()) {
                    return radio.getActionCommand();
                }
            }
            return null;
        }));
        return holder;
    }

    private JComponent buildMultiChoiceRows(AcpElicitationField field) {
        JPanel holder = new JPanel();
        holder.setOpaque(false);
        holder.setLayout(new BoxLayout(holder, BoxLayout.Y_AXIS));
        holder.setAlignmentX(Component.LEFT_ALIGNMENT);
        List<JCheckBox> boxes = new ArrayList<>();
        for (int i = 0; i < field.choices().size(); i++) {
            String choice = field.choices().get(i);
            String choiceLabel = i < field.choiceLabels().size() ? field.choiceLabels().get(i) : choice;
            JCheckBox checkBox = new JCheckBox(choiceLabel);
            checkBox.setOpaque(false);
            checkBox.putClientProperty("choice", choice);
            if (field.defaultValue() instanceof List<?> defaults && defaults.contains(choice)) {
                checkBox.setSelected(true);
            }
            checkBox.addItemListener(e -> updateSubmitState());
            boxes.add(checkBox);
            multiCheckBoxes.add(checkBox);
            holder.add(checkBox);
        }
        rows.add(new FieldRow(field, () -> {
            List<Object> picked = new ArrayList<>();
            for (JCheckBox checkBox : boxes) {
                if (checkBox.isSelected()) {
                    picked.add(checkBox.getClientProperty("choice"));
                }
            }
            return picked.isEmpty() ? null : picked;
        }));
        return holder;
    }

    /** The muted row for a field this implementation cannot render. */
    private JComponent buildUnsupportedRow(AcpElicitationField field) {
        JLabel label = new JLabel("<html>" + escapeHtml(field.name())
                + " (unsupported field type, not sent)</html>");
        label.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    /**
     * Re-evaluates the Submit gate and the problem line from the current
     * widget values: Submit is enabled exactly when the form would accept.
     */
    private void updateSubmitState() {
        Map<String, Object> raw = collectRawValues();
        boolean submittable = form.isSubmittable(raw);
        submitButton.setEnabled(submittable);
        if (submittable) {
            problemLabel.setVisible(false);
        } else {
            try {
                form.validate(raw);
            } catch (IllegalArgumentException e) {
                problemLabel.setText("<html>" + escapeHtml(e.getMessage()) + "</html>");
                problemLabel.setVisible(true);
            }
        }
    }

    /** The field name to the current widget value (blank values absent). */
    private Map<String, Object> collectRawValues() {
        Map<String, Object> raw = new LinkedHashMap<>();
        for (FieldRow row : rows) {
            Object value = row.valueSupplier().get();
            if (value != null) {
                raw.put(row.field().name(), value);
            }
        }
        return raw;
    }

    /** The Submit action: validate again, then answer with the content. */
    private void doSubmit() {
        Map<String, Object> raw = collectRawValues();
        try {
            Map<String, Object> content = form.validate(raw);
            accept.accept(content);
        } catch (IllegalArgumentException e) {
            problemLabel.setText("<html>" + escapeHtml(e.getMessage()) + "</html>");
            problemLabel.setVisible(true);
        }
    }

    /** The Decline action: an explicit no, distinct from a dismissal. */
    private void doDecline() {
        decline.run();
    }

    /** The Discard action: ends the request without an answer (cancel). */
    private void discard() {
        cancel.run();
    }

    /** Compares a choice value against a default (both as strings). */
    private static boolean choiceEquals(String choice, Object defaultValue) {
        return choice != null && choice.equals(String.valueOf(defaultValue));
    }

    /** Escapes the HTML entities that would change the displayed text. */
    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** One editor row: the field it belongs to and its raw-value supplier. */
    private record FieldRow(AcpElicitationField field, java.util.function.Supplier<Object> valueSupplier) {
    }
}
