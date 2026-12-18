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

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.utils.UIUtils;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

import javax.swing.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * One external editing round of a large code editor (#1124): the editor
 * content is written into a temp file that is opened in the system's
 * external editor (for example VS Code), and the temp file is monitored
 * while the in-app editor is disabled. Taking it back stops the monitoring,
 * syncs the last external state, re-enables the editor and deletes the temp
 * file.
 */
public class JIPipeDesktopCodeEditorExternalEditorSession {

    private final RSyntaxTextArea area;
    private final Path file;
    private final Timer timer;
    private boolean active;

    /**
     * Starts a session: writes the editor content into a fresh temp file
     * (with the language's file extension), disables the editor and opens
     * the file with the system's default external editor.
     */
    public static JIPipeDesktopCodeEditorExternalEditorSession start(RSyntaxTextArea area, String mimeType) {
        Path file = JIPipe.getTemporaryDirectory("code-editor")
                .resolve("code-" + System.nanoTime() + extensionFor(mimeType));
        return new JIPipeDesktopCodeEditorExternalEditorSession(area, file, true);
    }

    /**
     * Test-visible constructor: {@code launch} controls whether the system's
     * external editor is opened (tests pass false).
     */
    JIPipeDesktopCodeEditorExternalEditorSession(RSyntaxTextArea area, Path file, boolean launch) {
        this.area = area;
        this.file = file;
        writeContent();
        active = true;
        area.setEnabled(false);
        timer = new Timer(1000, actionEvent -> pollForExternalChanges());
        timer.setRepeats(true);
        timer.start();
        if (launch) {
            UIUtils.desktopOpenFile(file.toFile());
        }
    }

    /**
     * @return whether the external editing is ongoing
     */
    public boolean isActive() {
        return active;
    }

    /**
     * @return the monitored temp file
     */
    public Path getFile() {
        return file;
    }

    /**
     * One monitoring step: loads the temp file when its content differs from
     * the editor. The comparison (not a timestamp) drives the change
     * detection, so two saves within one timestamp tick are still seen. Runs
     * on the timer and directly in tests; must run on the EDT (it touches
     * the editor).
     */
    public void pollForExternalChanges() {
        if (!active || !Files.exists(file)) {
            return;
        }
        try {
            // RSTA documents use \n; external editors may save CRLF
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
            if (Objects.equals(text, area.getText())) {
                return;
            }
            int caret = Math.max(0, Math.min(area.getCaretPosition(), text.length()));
            area.setText(text);
            area.setCaretPosition(caret);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * Takes the editing back into the app: syncs the last external state,
     * stops the monitoring, re-enables the editor and deletes the temp file.
     */
    public void takeBack() {
        if (!active) {
            return;
        }
        pollForExternalChanges();
        active = false;
        timer.stop();
        area.setEnabled(true);
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private void writeContent() {
        try {
            Files.write(file, area.getText().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * @param mimeType the syntax style
     * @return the temp file extension for the language (including the dot);
     * the system's default application for that extension is the external
     * editor
     */
    static String extensionFor(String mimeType) {
        switch (mimeType == null ? "" : mimeType) {
            case "text/x-python":
                return ".py";
            case "text/x-r":
                return ".R";
            case "text/ijm":
                return ".ijm";
            case "text/x-opencl-src":
                return ".cl";
            case "text/x-groovy":
                return ".groovy";
            default:
                return ".txt";
        }
    }
}
