/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichweite-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The "Go to function" outline of the large code editors (#1124): a popup
 * that lists the declarations of the document (per-language patterns) and
 * jumps to the clicked one. Pure line scanning - no semantic engine (the
 * documented editor ceiling).
 */
public final class JIPipeDesktopCodeEditorOutline {

    private static final Map<String, Pattern> PATTERNS = new LinkedHashMap<>();

    static {
        PATTERNS.put("text/x-python", Pattern.compile("^\\s*(?:def|class)\\s+([A-Za-z_]\\w*)"));
        PATTERNS.put("text/x-r", Pattern.compile("^\\s*([A-Za-z._][\\w.]*)\\s*(?:<-|=)\\s*function\\b"));
        PATTERNS.put("text/ijm", Pattern.compile("^\\s*function\\s+([A-Za-z_]\\w*)"));
        PATTERNS.put("text/x-opencl-src", Pattern.compile("^\\s*(?:__kernel\\s+)?(?:void|kernel)\\s+([A-Za-z_]\\w*)"));
    }

    private JIPipeDesktopCodeEditorOutline() {
    }

    /**
     * @param mimeType the syntax style
     * @return whether the language has an outline (a declaration pattern)
     */
    public static boolean hasOutline(String mimeType) {
        return mimeType != null && PATTERNS.containsKey(mimeType);
    }

    /**
     * One outline entry: the declaration name and its document line.
     */
    public record Entry(String name, int line) {
    }

    /**
     * Scans the document for declarations.
     */
    public static List<Entry> scan(RSyntaxTextArea area, String mimeType) {
        Pattern pattern = PATTERNS.get(mimeType);
        List<Entry> result = new ArrayList<>();
        if (pattern == null) {
            return result;
        }
        try {
            String text = area.getDocument().getText(0, area.getDocument().getLength());
            String[] lines = text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                Matcher matcher = pattern.matcher(lines[i]);
                if (matcher.find()) {
                    result.add(new Entry(matcher.group(1), i));
                }
            }
        } catch (javax.swing.text.BadLocationException ignored) {
            // Document changed concurrently: return what we have
        }
        return result;
    }

    /**
     * Shows the outline popup at the caret.
     */
    public static void showPopup(RSyntaxTextArea area, String mimeType) {
        List<Entry> entries = scan(area, mimeType);
        if (entries.isEmpty()) {
            return;
        }
        JPopupMenu popup = new JPopupMenu();
        for (Entry entry : entries) {
            JMenuItem item = new JMenuItem(entry.name() + "  (line " + (entry.line() + 1) + ")");
            item.addActionListener((ActionEvent actionEvent) -> {
                try {
                    area.setCaretPosition(area.getLineStartOffset(entry.line()));
                    area.requestFocusInWindow();
                } catch (javax.swing.text.BadLocationException ignored) {
                    // Document shrank: ignore the jump
                }
            });
            popup.add(item);
        }
        popup.show(area, 0, Math.max(0, caretY(area)));
    }

    private static int caretY(RSyntaxTextArea area) {
        try {
            return (int) area.modelToView2D(area.getCaretPosition()).getY();
        } catch (javax.swing.text.BadLocationException e) {
            return 0;
        }
    }
}
