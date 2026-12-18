package org.hkijena.jipipe.desktop.app.codeeditor;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.commons.components.textfield.JIPipeDesktopDocumentChangeListener;
import org.hkijena.jipipe.plugins.parameters.api.scripts.JIPipeScriptParameter;
import org.hkijena.jipipe.desktop.commons.components.editor.JIPipeDesktopCodeEditorFactory;
import org.hkijena.jipipe.desktop.commons.components.editor.JIPipeDesktopCodeEditorRole;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.utils.debounce.StaticDebouncer;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import java.awt.*;

public class JIPipeDesktopCodeEditorRSyntaxTextEditorUI extends JIPipeDesktopWorkbenchPanel {

    private final JIPipeDesktopCodeEditorUI editorUI;
    private final StaticDebouncer pushDebouncer;
    private JIPipeDesktopCodeEditorFactory.JIPipeDesktopRSyntaxTextArea textArea;
    private boolean isReloading;

    public JIPipeDesktopCodeEditorRSyntaxTextEditorUI(JIPipeDesktopCodeEditorUI editorUI) {
        super(editorUI.getDesktopWorkbench());
        this.editorUI = editorUI;
        this.pushDebouncer = new StaticDebouncer(125, this::pushDocument);
        initialize();
    }

    private void initialize() {
        setLayout(new BorderLayout());

        // Initialize text area (#1124: factory-built plain RSTA; the scijava
        // EditorPane is replaced). The syntax style follows the document.
        textArea = JIPipeDesktopCodeEditorFactory.create(JIPipeDesktopCodeEditorRole.CODE_EDITOR, "text/plain", null);
        textArea.getDocument().addDocumentListener(new JIPipeDesktopDocumentChangeListener() {
            @Override
            public void changed(DocumentEvent documentEvent) {
                pushDebouncer.debounce();
            }
        });

        JComponent editorContainer = JIPipeDesktopCodeEditorFactory.wrapInScroll(textArea, false);
        add(editorContainer, BorderLayout.CENTER);
    }

    private void pushDocument() {
        if (!isReloading) {
            JIPipeDesktopCodeEditorDocument document = editorUI.getDocument();
            if (document != null) {
                JIPipeScriptParameter copy = JIPipe.duplicateParameter(document.pull());
                copy.setCode(textArea.getText());
                document.push(copy);
            }
        }
    }

    public void onDocumentUpdated() {
        JIPipeDesktopCodeEditorDocument document = editorUI.getDocument();
        try {
            isReloading = true;

            if (document != null) {
                JIPipeScriptParameter script = document.pull();
                textArea.setText(script.getCode());
                textArea.setSyntaxEditingStyle(script.getMimeType());
            }
        } finally {
            isReloading = false;
        }

    }
}
