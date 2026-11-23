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
import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.desktop.app.chat.api.ChatInputHistory;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.text.Utilities;
import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The AI chat's prompt composer: a text pane whose attachments are real
 * inline entities - embedded components in the styled document, each one
 * document character wide (backspace removes one whole, the caret steps
 * over it), so the user can weave them into their sentence: "look at
 * [a.png], currently we get y. Change node z so we get the same result."
 * <p>
 * The document is the source of truth. {@link #getParts()} reads it back as
 * an ordered list of text segments and attachments for the prompt builder;
 * {@link #getTranscriptText()} reads it back as one line with {@code
 * @[label]} placeholders where a chip sits.
 * <p>
 * Text carrying a {@code @[label]} placeholder enters as a chip whenever the
 * label is known (the "@" completion and paste both land in {@link
 * #replaceSelection(String)}; unknown labels stay literal text). The known
 * labels also drive the history: it stores the placeholder text and {@link
 * #setFromPlaceholders(String)} re-chips it on restore.
 * <p>
 * The sent-input history (the shell's Up/Down) lives here too: it steps
 * through the recorded prompts, keeping the in-progress draft. The Up/Down
 * keys themselves are shortcut actions; the composer only answers whether
 * the caret is on the first or last row ({@link #atFirstRow()} / {@link
 * #atLastRow()}) so the keys keep their caret-movement job inside a
 * multi-row prompt.
 */
public final class AcpChatComposer extends JTextPane {

    /**
     * The document attribute that marks a run element as an attachment chip.
     */
    public static final String ATTACHMENT_KEY = "jipipe.chat.attachment";

    /**
     * The placeholder that stands for one attachment in plain text (the
     * transcript, the history): "@[" + label + "]".
     */
    public static final String PLACEHOLDER_PREFIX = "@[";

    /** The placeholder's closing character. */
    public static final char PLACEHOLDER_SUFFIX = ']';

    /** The known attachments, keyed by their (deduplicated) label. */
    private final Map<String, AcpAttachment> knownEntities = new LinkedHashMap<>();

    /** The sent-input history. */
    private final ChatInputHistory history = new ChatInputHistory(100);

    /** True while this composer manipulates its own document programmatically. */
    private boolean restoring;

    /**
     * Creates the composer.
     */
    public AcpChatComposer() {
        setFont(UIManager.getFont("Label.font"));
        setMargin(new Insets(4, 4, 4, 4));
        applyTheme();
    }

    /** Applies the current theme's colors. */
    private void applyTheme() {
        var style = ThemeUtils.getCurrentStyle();
        setBackground(style.getPanelBackground());
        setCaretColor(style.getTextForeground());
        setForeground(style.getTextForeground());
        setSelectionColor(style.getSelectionHighlight());
        setSelectedTextColor(style.getTextForeground());
        setDisabledTextColor(style.getTextMuted());
    }

    /**
     * Re-applies the theme colors (called when the application theme
     * changes).
     */
    public void reapplyTheme() {
        applyTheme();
    }

    /**
     * Inserts an attachment as an inline chip at the caret (or at the end
     * when the caret sits inside a chip - a chip is one character, the
     * caret cannot be "inside"). The label is deduplicated against the
     * known entities, and the attachment is remembered so history restores
     * and the "@" completion can reference it again.
     *
     * @param attachment the attachment (null is ignored)
     */
    public void insertAttachment(AcpAttachment attachment) {
        if (attachment == null) {
            return;
        }
        String label = uniqueLabel(attachment.getLabel());
        knownEntities.put(label, attachment);
        String placeholder = PLACEHOLDER_PREFIX + label + PLACEHOLDER_SUFFIX;
        // A leading space when the caret follows text or another chip: the
        // chip reads as a word in the sentence.
        String lead = needsWordSeparator() ? " " : "";
        replaceSelection(lead + placeholder + " ");
        requestFocusInWindow();
    }

    /**
     * @param label the wanted label
     * @return the label, suffixed " (2)", " (3)", ... when already taken
     */
    private String uniqueLabel(String label) {
        String candidate = label;
        int suffix = 2;
        while (knownEntities.containsKey(candidate)) {
            candidate = label + " (" + suffix + ")";
            suffix++;
        }
        return candidate;
    }

    /**
     * @return whether the caret needs a separating space before an inserted
     *         chip (it follows text or another chip)
     */
    private boolean needsWordSeparator() {
        try {
            int caret = getCaretPosition();
            if (caret == 0) {
                return false;
            }
            String before = getStyledDocument().getText(caret - 1, 1);
            return !before.isBlank() || StyleConstants.getComponent(
                    getStyledDocument().getCharacterElement(caret - 1).getAttributes()) != null;
        } catch (BadLocationException e) {
            return false;
        }
    }

    /**
     * Intercepts every selection-replacing insertion: the "@" completion and
     * paste both land here. Text carrying known {@code @[label]}
     * placeholders becomes chips; everything else is inserted as text.
     *
     * @param content the text to insert in place of the selection
     */
    @Override
    public void replaceSelection(String content) {
        if (restoring || content == null || !content.contains(PLACEHOLDER_PREFIX)) {
            super.replaceSelection(content);
            return;
        }
        insertMixed(content);
    }

    /**
     * Inserts text that may carry {@code @[label]} placeholders: known
     * labels become chips, unknown ones stay literal text. Replaces the
     * current selection, like {@code replaceSelection} would.
     *
     * @param content the text with placeholders
     */
    private void insertMixed(String content) {
        StyledDocument document = getStyledDocument();
        try {
            int start = getSelectionStart();
            int end = getSelectionEnd();
            if (start < 0 || end < start) {
                start = end = getCaretPosition();
            }
            if (end > start) {
                document.remove(start, end - start);
            }
            int cursor = start;
            int index = 0;
            while (index < content.length()) {
                int entityStart = content.indexOf(PLACEHOLDER_PREFIX, index);
                if (entityStart < 0) {
                    String rest = content.substring(index);
                    document.insertString(cursor, rest, null);
                    cursor += rest.length();
                    break;
                }
                if (entityStart > index) {
                    String before = content.substring(index, entityStart);
                    document.insertString(cursor, before, null);
                    cursor += before.length();
                }
                int entityEnd = content.indexOf(PLACEHOLDER_SUFFIX, entityStart + PLACEHOLDER_PREFIX.length());
                if (entityEnd < 0) {
                    // Unterminated placeholder: plain text from here on.
                    String rest = content.substring(entityStart);
                    document.insertString(cursor, rest, null);
                    cursor += rest.length();
                    break;
                }
                String label = content.substring(entityStart + PLACEHOLDER_PREFIX.length(), entityEnd);
                AcpAttachment attachment = knownEntities.get(label);
                if (attachment != null) {
                    cursor = insertChip(document, cursor, attachment, label);
                } else {
                    String literal = content.substring(entityStart, entityEnd + 1);
                    document.insertString(cursor, literal, null);
                    cursor += literal.length();
                }
                index = entityEnd + 1;
            }
            setCaretPosition(cursor);
        } catch (BadLocationException e) {
            // A race with a concurrent document change: fall back to the
            // plain insertion rather than dropping the text.
            super.replaceSelection(content);
        }
    }

    /**
     * Inserts one chip (the icon-and-label component, one document
     * character) at the given offset.
     *
     * @param document   the styled document
     * @param offset     where to insert
     * @param attachment the attachment
     * @param label      the chip's (deduplicated) label
     * @return the offset after the chip
     */
    private int insertChip(StyledDocument document, int offset, AcpAttachment attachment, String label)
            throws BadLocationException {
        restoring = true;
        try {
            setCaretPosition(offset);
            insertComponent(createChip(attachment, label));
            SimpleAttributeSet attributes = new SimpleAttributeSet();
            attributes.addAttribute(ATTACHMENT_KEY, attachment);
            document.setCharacterAttributes(offset, 1, attributes, false);
            return offset + 1;
        } finally {
            restoring = false;
        }
    }

    /**
     * Builds the chip: the kind icon, the label, and a small remove button
     * (x) on the info background (the app's chip pair), sized by its own
     * content. A click on the chip body places the caret right after it (so
     * the next backspace removes the whole chip); the remove button deletes
     * it directly.
     *
     * @param attachment the attachment
     * @param label      the label
     * @return the chip component
     */
    private JComponent createChip(AcpAttachment attachment, String label) {
        JPanel chip = new JPanel(new BorderLayout(0, 0)) {
            @Override
            public Dimension getMaximumSize() {
                // The paragraph's row distributes its spare width to children
                // whose maximum span exceeds their preferred one; capping the
                // maximum at the preferred size keeps the chip at its natural
                // width (the contract a plain JLabel chip had: its UI reports
                // max = preferred).
                return getPreferredSize();
            }
        };
        JLabel nameLabel = new JLabel(label, iconOf(attachment), SwingConstants.LEADING);
        nameLabel.setFont(nameLabel.getFont().deriveFont(nameLabel.getFont().getSize2D() - 1f));
        nameLabel.setIconTextGap(4);
        nameLabel.setVerticalAlignment(SwingConstants.CENTER);
        nameLabel.setOpaque(false);
        nameLabel.setBorder(BorderFactory.createEmptyBorder(1, 6, 1, 0));
        chip.add(nameLabel, BorderLayout.CENTER);

        JButton removeButton = UIUtils.createIconOnlyButton("Remove attachment",
                JIPipe.RESOURCES.getIcon16("actions/tab-close-2.png"), () -> removeChip(chip));
        UIUtils.makeButtonFlatWithSize(removeButton, 14, 2);
        removeButton.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
        chip.add(removeButton, BorderLayout.EAST);

        chip.setOpaque(true);
        chip.setBackground(ThemeUtils.getCurrentStyle().getInfoBackground());
        chip.setForeground(ThemeUtils.getCurrentStyle().getTextForeground());
        chip.setBorder(BorderFactory.createLineBorder(ThemeUtils.getCurrentStyle().getInfoColor()));
        chip.setFocusable(false);
        // Center the chip on the text line: the alignment fraction that sits
        // above the baseline matches the text's own ascent share (measured
        // from the composer's font), so the chip hangs neither on the
        // baseline nor above it.
        FontMetrics metrics = getFontMetrics(getFont());
        chip.setAlignmentY(metrics.getAscent() / (float) (metrics.getAscent() + metrics.getDescent()));
        // Clicks on an embedded component never reach the text pane's caret
        // mapping, so a chip click would leave the caret wherever it was and
        // a following backspace would eat unrelated text while the chip
        // "still appears". Place the caret right after the chip instead.
        chip.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int offset = indexOfComponent(chip);
                if (offset >= 0) {
                    setCaretPosition(offset + 1);
                    requestFocusInWindow();
                }
            }
        });
        return chip;
    }

    /**
     * @param chipComponent the embedded chip component
     * @return the document offset of the chip (its single character), or -1
     *         when the component is not (or no longer) in the document
     */
    private int indexOfComponent(Component chipComponent) {
        StyledDocument document = getStyledDocument();
        Element root = document.getDefaultRootElement();
        for (int paragraphIndex = 0; paragraphIndex < root.getElementCount(); paragraphIndex++) {
            Element paragraph = root.getElement(paragraphIndex);
            for (int runIndex = 0; runIndex < paragraph.getElementCount(); runIndex++) {
                Element run = paragraph.getElement(runIndex);
                if (StyleConstants.getComponent(run.getAttributes()) == chipComponent) {
                    return run.getStartOffset();
                }
            }
        }
        return -1;
    }

    /**
     * Removes one chip from the document (the remove button's action). The
     * chip is one document character; its neighbors rejoin as plain text.
     * One adjacent space is removed with the chip (the insertion adds a
     * leading/trailing space around the chip, so without the tidy the
     * removal would leave a doubled space).
     *
     * @param chipComponent the embedded chip component
     */
    private void removeChip(Component chipComponent) {
        int offset = indexOfComponent(chipComponent);
        if (offset < 0) {
            return;
        }
        try {
            getStyledDocument().remove(offset, 1);
            // Tidy one adjacent space: prefer the one after the chip (the
            // insertion's trailing separator), fall back to the one before.
            if (offset < getDocument().getLength()
                    && " ".equals(getDocument().getText(offset, 1))) {
                getStyledDocument().remove(offset, 1);
            } else if (offset > 0
                    && " ".equals(getDocument().getText(offset - 1, 1))) {
                getStyledDocument().remove(offset - 1, 1);
            }
        } catch (BadLocationException e) {
            // The chip vanished concurrently: nothing to remove.
        }
        requestFocusInWindow();
    }

    /**
     * @param attachment the attachment
     * @return the chip icon for the attachment's kind (the same icons the
     *         attachment UIs use elsewhere)
     */
    static Icon iconOf(AcpAttachment attachment) {
        return switch (attachment.getKind()) {
            case File -> JIPipe.RESOURCES.getIcon16("actions/file.png");
            case Directory -> JIPipe.RESOURCES.getIcon16("actions/folder-closed.png");
            case Selection -> JIPipe.RESOURCES.getIcon16("actions/arrow-pointer.png");
            case Log -> JIPipe.RESOURCES.getIcon16("actions/show_log.png");
            case Error -> JIPipe.RESOURCES.getIcon16("emblems/warning.png");
            case Notification -> JIPipe.RESOURCES.getIcon16("emblems/warning.png");
            case Text -> JIPipe.RESOURCES.getIcon16("actions/dialog-information.png");
        };
    }

    /**
     * Reads the composer back as the prompt's ordered parts: text segments
     * (trimmed at the overall start and end, blank ones dropped) and
     * attachments, in document order.
     *
     * @return the parts (each entry a {@code String} or an {@code
     * AcpAttachment}, never null)
     */
    public List<Object> getParts() {
        List<Object> parts = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        StyledDocument document = getStyledDocument();
        Element root = document.getDefaultRootElement();
        for (int paragraphIndex = 0; paragraphIndex < root.getElementCount(); paragraphIndex++) {
            if (paragraphIndex > 0) {
                text.append('\n');
            }
            Element paragraph = root.getElement(paragraphIndex);
            for (int runIndex = 0; runIndex < paragraph.getElementCount(); runIndex++) {
                Element run = paragraph.getElement(runIndex);
                Object attachment = run.getAttributes().getAttribute(ATTACHMENT_KEY);
                if (attachment instanceof AcpAttachment chip) {
                    if (!text.isEmpty()) {
                        parts.add(text.toString());
                        text.setLength(0);
                    }
                    parts.add(chip);
                } else {
                    try {
                        text.append(document.getText(run.getStartOffset(),
                                run.getEndOffset() - run.getStartOffset()));
                    } catch (BadLocationException e) {
                        // The element vanished mid-walk (concurrent edit):
                        // skip the run rather than corrupting the prompt.
                    }
                }
            }
        }
        if (!text.isEmpty()) {
            parts.add(text.toString());
        }
        // Trim the overall leading and trailing whitespace (the prompt's
        // text blocks are stripped like the plain-text path's was).
        while (!parts.isEmpty() && parts.get(0) instanceof String first && first.isBlank()) {
            parts.remove(0);
        }
        while (!parts.isEmpty() && parts.get(parts.size() - 1) instanceof String last && last.isBlank()) {
            parts.remove(parts.size() - 1);
        }
        if (!parts.isEmpty()) {
            if (parts.get(0) instanceof String first) {
                parts.set(0, first.stripLeading());
            }
            if (parts.get(parts.size() - 1) instanceof String last) {
                parts.set(parts.size() - 1, last.stripTrailing());
            }
        }
        return parts;
    }

    /**
     * @return the composer's content as one line, with {@code @[label]}
     *         placeholders where chips sit (the transcript form)
     */
    public String getTranscriptText() {
        StringBuilder text = new StringBuilder();
        StyledDocument document = getStyledDocument();
        Element root = document.getDefaultRootElement();
        for (int paragraphIndex = 0; paragraphIndex < root.getElementCount(); paragraphIndex++) {
            if (paragraphIndex > 0) {
                text.append('\n');
            }
            Element paragraph = root.getElement(paragraphIndex);
            for (int runIndex = 0; runIndex < paragraph.getElementCount(); runIndex++) {
                Element run = paragraph.getElement(runIndex);
                Object attachment = run.getAttributes().getAttribute(ATTACHMENT_KEY);
                if (attachment instanceof AcpAttachment chip) {
                    text.append(PLACEHOLDER_PREFIX).append(chip.getLabel()).append(PLACEHOLDER_SUFFIX);
                } else {
                    try {
                        text.append(document.getText(run.getStartOffset(),
                                run.getEndOffset() - run.getStartOffset()));
                    } catch (BadLocationException e) {
                        // Skipped: see getParts.
                    }
                }
            }
        }
        return text.toString().strip();
    }

    /**
     * Replaces the content with the given placeholder text: known labels
     * become chips again (the history restore).
     *
     * @param placeholderText the text with {@code @[label]} placeholders
     */
    public void setFromPlaceholders(String placeholderText) {
        restoring = true;
        try {
            setText("");
            setCaretPosition(0);
        } finally {
            restoring = false;
        }
        if (placeholderText != null && !placeholderText.isBlank()) {
            restoring = true;
            try {
                // Go through the mixed insertion so known labels re-chip.
                insertMixedIntoEmpty(placeholderText);
            } finally {
                restoring = false;
            }
        }
    }

    /**
     * Inserts placeholder text into the assumed-empty document without
     * touching the selection (the restore path).
     *
     * @param placeholderText the text with placeholders
     */
    private void insertMixedIntoEmpty(String placeholderText) {
        // replaceSelection with no selection inserts at the caret (0).
        insertMixed(placeholderText);
    }

    /**
     * Clears the composer and resets the history navigation to the draft.
     */
    public void clearInput() {
        setText("");
        history.resetNavigation();
    }

    /**
     * Records a sent prompt into the history (deduplicates consecutive
     * identical prompts).
     *
     * @param placeholderText the sent text with placeholders
     */
    public void recordSent(String placeholderText) {
        history.record(placeholderText);
    }

    /**
     * Steps back through the sent prompts (the Up action).
     *
     * @return true when the composer's content changed
     */
    public boolean historyPrevious() {
        String previous = history.previous(getTranscriptText());
        if (previous == null) {
            return false;
        }
        setFromPlaceholders(previous);
        setCaretPosition(getDocument().getLength());
        return true;
    }

    /**
     * Steps forward through the sent prompts (the Down action); past the
     * newest prompt the draft is restored.
     *
     * @return true when the composer's content changed
     */
    public boolean historyNext() {
        String next = history.next(getTranscriptText());
        if (next == null) {
            return false;
        }
        setFromPlaceholders(next);
        setCaretPosition(getDocument().getLength());
        return true;
    }

    /**
     * @return whether the caret is on the first row (the Up key may go to
     *         the history)
     */
    public boolean atFirstRow() {
        try {
            return Utilities.getRowStart(this, getCaretPosition()) == 0;
        } catch (BadLocationException e) {
            return false;
        }
    }

    /**
     * @return whether the caret is on the last row (the Down key may go to
     *         the history)
     */
    public boolean atLastRow() {
        int length = getDocument().getLength();
        if (length == 0) {
            return true;
        }
        try {
            String text = getStyledDocument().getText(0, length);
            int lastNewline = text.lastIndexOf('\n');
            return Utilities.getRowStart(this, getCaretPosition())
                    == (lastNewline < 0 ? 0 : lastNewline + 1);
        } catch (BadLocationException e) {
            return false;
        }
    }

    /**
     * @return the known attachments (for the "@" completion), keyed by label
     */
    public Collection<Map.Entry<String, AcpAttachment>> getKnownEntities() {
        return knownEntities.entrySet();
    }

    /**
     * @return whether the composer holds no text and no chips
     */
    public boolean isEmpty() {
        return getDocument().getLength() == 0;
    }
}
