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

import org.fife.ui.autocomplete.AutoCompletion;
import org.fife.ui.autocomplete.CompletionProvider;
import org.fife.ui.rsyntaxtextarea.ErrorStrip;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameterVariableInfo;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Objects;

/**
 * The shared factory for the RSTA editor surfaces (#1124): one place creates
 * and configures the editors per role (theme, font, completion, squiggles,
 * typing feel, the one-call features), and keeps a live registry so theme
 * switches and settings changes restyle open editors immediately.
 * <p>
 * The factory owns the mitigation policy wiring: the completion popup opens
 * on explicit Ctrl+Space (providers refuse auto-activation), parameter
 * assistance stays off, and completion itself is a setting.
 */
public final class JIPipeDesktopCodeEditorFactory {

    private static final List<WeakReference<RSyntaxTextArea>> LIVE_EDITORS = new ArrayList<>();
    private static boolean settingsListenerInstalled = false;

    private JIPipeDesktopCodeEditorFactory() {
    }

    /**
     * Creates and configures an editor for the role.
     *
     * @param role      the surface role
     * @param mimeType  the syntax style (e.g. {@code text/expression}, {@code text/ijm})
     * @param variables the parameter-context variables for expression roles
     *                  (ignored otherwise)
     * @return the configured editor
     */
    public static JIPipeDesktopRSyntaxTextArea create(JIPipeDesktopCodeEditorRole role, String mimeType,
                                                      Set<JIPipeExpressionParameterVariableInfo> variables) {
        JIPipeDesktopRSyntaxTextArea area = new JIPipeDesktopRSyntaxTextArea(role, mimeType);
        configure(role, mimeType, variables, area);
        return area;
    }

    /**
     * Creates and configures an editor for the role around a pre-built
     * document (for surfaces whose syntax style needs a custom token maker,
     * e.g. the expression editors' per-parameter token maker).
     *
     * @param role      the surface role
     * @param mimeType  the syntax style
     * @param variables the parameter-context variables for expression roles
     *                  (ignored otherwise)
     * @param document  the pre-built document (its syntax style must match mimeType)
     * @return the configured editor
     */
    public static JIPipeDesktopRSyntaxTextArea create(JIPipeDesktopCodeEditorRole role, String mimeType,
                                                      Set<JIPipeExpressionParameterVariableInfo> variables,
                                                      org.fife.ui.rsyntaxtextarea.RSyntaxDocument document) {
        JIPipeDesktopRSyntaxTextArea area = new JIPipeDesktopRSyntaxTextArea(role, mimeType, document);
        configure(role, mimeType, variables, area);
        return area;
    }

    private static void configure(JIPipeDesktopCodeEditorRole role, String mimeType,
                                  Set<JIPipeExpressionParameterVariableInfo> variables,
                                  JIPipeDesktopRSyntaxTextArea area) {
        boolean large = role.hasLargeEditorChrome();
        area.setSyntaxEditingStyle(mimeType);
        area.setCodeFoldingEnabled(large && settings().isCodeFolding());
        area.setMarkOccurrences(large && settings().isMarkOccurrences());
        area.setPaintTabLines(large && settings().isWhitespaceVisible());
        area.setWhitespaceVisible(large && settings().isWhitespaceVisible());
        // Large editors: highlight the current line, Tab inserts the
        // indentation (emulated spaces, tab size 4); the inline fields keep
        // the Tab-to-focus behavior of the shared text field
        area.setHighlightCurrentLine(large);
        area.setTabsEmulated(large);
        area.setTabSize(4);
        area.setTabTransfersFocus(!large);
        area.setFocusTraversalKeysEnabled(!large);
        if (large) {
            installLargeEditorActions(area);
        }

        if (role.isExpression()) {
            area.addParser(new JIPipeExpressionParser());
        }
        if (settings().isCompletionEnabled()) {
            installCompletion(area, role, mimeType, variables);
        }
        if (settings().isAutoCloseEnabled()) {
            JIPipeTypingFeelAdapter.install(area, JIPipeAutoClosePairSet.forMimeType(mimeType));
        }
        // Theme first, then the font: the theme XML carries its own base font
        // and would overwrite ours
        ThemeUtils.applyThemeToCodeEditor(area);
        area.setBackground(UIManager.getColor("TextArea.background"));
        applyFont(area);
        registerLive(area);
        installSettingsListener();
    }

    /**
     * The large-editor keymap: Shift+Tab outdents (the focus traversal is
     * disabled, so it cannot steal the focus), Ctrl+G goes to a line, and
     * the popup gains the navigation entries.
     */
    private static void installLargeEditorActions(JIPipeDesktopRSyntaxTextArea area) {
        Action decreaseIndent = null;
        for (Action action : new org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaEditorKit().getActions()) {
            if (org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaEditorKit.rstaDecreaseIndentAction.equals(action.getValue(Action.NAME))) {
                decreaseIndent = action;
                break;
            }
        }
        if (decreaseIndent != null) {
            area.getInputMap().put(KeyStroke.getKeyStroke("shift pressed TAB"), "jipipe.decreaseIndent");
            area.getActionMap().put("jipipe.decreaseIndent", decreaseIndent);
        }
        area.getInputMap().put(KeyStroke.getKeyStroke("control pressed G"), "jipipe.gotoLine");
        area.getActionMap().put("jipipe.gotoLine", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent actionEvent) {
                gotoLine(area);
            }
        });
        JPopupMenu popupMenu = area.getPopupMenu();
        if (popupMenu != null) {
            popupMenu.add(UIUtils.createMenuItem("Go to line...", "Jumps to a line of the document",
                    null, () -> gotoLine(area)));
            if (JIPipeDesktopCodeEditorOutline.hasOutline(area.getMimeType())) {
                area.getInputMap().put(KeyStroke.getKeyStroke("control pressed O"), "jipipe.outline");
                area.getActionMap().put("jipipe.outline", new AbstractAction() {
                    @Override
                    public void actionPerformed(ActionEvent actionEvent) {
                        JIPipeDesktopCodeEditorOutline.showPopup(area, area.getMimeType());
                    }
                });
                popupMenu.add(UIUtils.createMenuItem("Go to function...", "Jumps to a declaration of the document (Ctrl+O)",
                        null, () -> JIPipeDesktopCodeEditorOutline.showPopup(area, area.getMimeType())));
            }
        }
    }

    /**
     * Asks for a line number and moves the caret to its start.
     */
    private static void gotoLine(RSyntaxTextArea area) {
        Window window = SwingUtilities.windowForComponent(area);
        int lineCount = area.getLineCount();
        java.util.Optional<String> value = JIPipeDesktopDialogs.inputText(window, "Go to line",
                "Line number (1-" + lineCount + "):", String.valueOf(textAreaToLine(area) + 1));
        if (value.isEmpty()) {
            return;
        }
        try {
            int line = Integer.parseInt(value.get().trim());
            if (line >= 1 && line <= lineCount) {
                area.setCaretPosition(area.getLineStartOffset(line - 1));
                area.requestFocusInWindow();
            }
        } catch (NumberFormatException | javax.swing.text.BadLocationException ignored) {
            // Not a line number: leave the caret where it is
        }
    }

    private static int textAreaToLine(RSyntaxTextArea area) {
        try {
            return area.getLineOfOffset(area.getCaretPosition());
        } catch (javax.swing.text.BadLocationException e) {
            return 0;
        }
    }

    /**
     * Wraps the editor into the large-editor surface: line numbers, the fold
     * indicator, the adaptive toolbar (clipboard and history, the simple
     * search with its navigation controls, the search-and-replace dialog, the
     * external editor round trip) and, optionally, the error strip. The
     * large-editor surfaces host the wrapped component instead of the bare
     * editor.
     */
    public static JComponent wrapInScroll(RSyntaxTextArea area, boolean withErrorStrip) {
        RTextScrollPane scrollPane = new RTextScrollPane(area);
        scrollPane.setLineNumbersEnabled(true);
        scrollPane.setFoldIndicatorEnabled(area.isCodeFoldingEnabled());
        scrollPane.getVerticalScrollBar().setUnitIncrement(25);

        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar();
        JIPipeDesktopToolBar.Group editGroup = toolBar.getOrCreateGroup("code-editor.edit", "Edit",
                JIPipeDesktopToolBarSolver.Tier.ANCHOR, 0);
        editGroup.addAction(JIPipeDesktopToolBarAction.button(
                toolbarButton("Undoes the last change",
                        JIPipe.RESOURCES.getIcon16("actions/edit-undo.png"), area::undoLastAction)));
        editGroup.addAction(JIPipeDesktopToolBarAction.button(
                toolbarButton("Redoes the last change",
                        JIPipe.RESOURCES.getIcon16("actions/edit-redo.png"), area::redoLastAction)));
        editGroup.addAction(JIPipeDesktopToolBarAction.button(
                toolbarButton("Cuts the selection",
                        JIPipe.RESOURCES.getIcon16("actions/edit-cut.png"), area::cut)));
        editGroup.addAction(JIPipeDesktopToolBarAction.button(
                toolbarButton("Copies the selection",
                        JIPipe.RESOURCES.getIcon16("actions/edit-copy.png"), area::copy)));
        editGroup.addAction(JIPipeDesktopToolBarAction.button(
                toolbarButton("Pastes the clipboard content",
                        JIPipe.RESOURCES.getIcon16("actions/edit-paste.png"), area::paste)));

        JIPipeDesktopToolBar.Group searchGroup = toolBar.getOrCreateGroup("code-editor.search", "Search",
                JIPipeDesktopToolBarSolver.Tier.ANCHOR, 1);
        JTextField searchField = new JTextField(16) {
            @Override
            public Point getToolTipLocation(java.awt.event.MouseEvent event) {
                return anchoredTooltipLocation(this);
            }
        };
        searchField.setToolTipText("Search in the document (Enter: next match)");
        searchGroup.addAction(JIPipeDesktopToolBarAction.textField(searchField));
        searchGroup.addAction(JIPipeDesktopToolBarAction.button(
                toolbarButton("Jumps to the previous match",
                        JIPipe.RESOURCES.getIcon16("actions/chevron-up.png"),
                        () -> JIPipeDesktopCodeEditorFindReplaceDialog.findSimple(area, searchField.getText(), false))));
        searchGroup.addAction(JIPipeDesktopToolBarAction.button(
                toolbarButton("Jumps to the next match",
                        JIPipe.RESOURCES.getIcon16("actions/chevron-down.png"),
                        () -> JIPipeDesktopCodeEditorFindReplaceDialog.findSimple(area, searchField.getText(), true))));
        searchGroup.addAction(JIPipeDesktopToolBarAction.button(
                toolbarButton("Opens the search-and-replace dialog",
                        JIPipe.RESOURCES.getIcon16("actions/edit-find-replace.png"),
                        () -> JIPipeDesktopCodeEditorFindReplaceDialog.showDialog(area))));
        searchField.addActionListener(actionEvent ->
                JIPipeDesktopCodeEditorFindReplaceDialog.findSimple(area, searchField.getText(), true));

        // The external editor round trip: the toolbar button starts it (the
        // system's external editor opens a monitored temp file; the in-app
        // editor is disabled) and takes the editing back
        JIPipeDesktopCodeEditorExternalEditorSession[] session = new JIPipeDesktopCodeEditorExternalEditorSession[1];
        Icon externalIcon = JIPipe.RESOURCES.getIcon16("actions/arrow-up-right-from-square.png");
        Icon takeBackIcon = JIPipe.RESOURCES.getIcon16("actions/lock-open.png");
        String externalTooltip = "Edits the content in an external application (for example VS Code) via a monitored temp file. "
                + "The editor stays disabled until you take the editing back.";
        String takeBackTooltip = "Takes the editing back into the editor and ends the external editing session";
        JButton[] externalButtonHolder = new JButton[1];
        // The banner makes the external-editing state visible: the disabled
        // RSTA text keeps its syntax colors, so the editor itself does not
        // look different
        JLabel externalBanner = new JLabel("The content is being edited in an external application");
        externalBanner.setIcon(externalIcon);
        externalBanner.setFont(externalBanner.getFont().deriveFont(Font.ITALIC));
        externalBanner.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        externalBanner.setVisible(false);
        JButton externalButton = toolbarButton(externalTooltip, externalIcon, () -> {
            JButton self = externalButtonHolder[0];
            if (session[0] == null) {
                String mimeType = area instanceof JIPipeDesktopRSyntaxTextArea typedArea
                        ? typedArea.getMimeType() : "text/plain";
                session[0] = JIPipeDesktopCodeEditorExternalEditorSession.start(area, mimeType);
                self.setIcon(takeBackIcon);
                self.setToolTipText(takeBackTooltip);
                externalBanner.setVisible(true);
            } else {
                session[0].takeBack();
                session[0] = null;
                self.setIcon(externalIcon);
                self.setToolTipText(externalTooltip);
                externalBanner.setVisible(false);
            }
        });
        externalButtonHolder[0] = externalButton;
        JIPipeDesktopToolBarAction externalAction = JIPipeDesktopToolBarAction.button(externalButton);
        JIPipeDesktopToolBar.Group externalGroup = toolBar.getOrCreateGroup("code-editor.external", "External",
                JIPipeDesktopToolBarSolver.Tier.PRIMARY, 2);
        externalGroup.addAction(externalAction);
        toolBar.rebuild();

        JPanel panel = new EditorPanel(() -> {
            // The editor surface is torn down: end an ongoing external session
            if (session[0] != null) {
                session[0].takeBack();
                session[0] = null;
            }
        });
        panel.setLayout(new BorderLayout());
        JPanel top = new JPanel(new BorderLayout());
        top.add(toolBar, BorderLayout.CENTER);
        top.add(externalBanner, BorderLayout.SOUTH);
        panel.add(top, BorderLayout.NORTH);
        panel.add(scrollPane, BorderLayout.CENTER);
        if (withErrorStrip) {
            panel.add(new ErrorStrip(area), BorderLayout.LINE_END);
        }

        // Ctrl+F focuses the search field
        area.getInputMap().put(KeyStroke.getKeyStroke("control pressed F"), "jipipe.find");
        area.getActionMap().put("jipipe.find", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent actionEvent) {
                searchField.selectAll();
                searchField.requestFocusInWindow();
            }
        });
        JPopupMenu popupMenu = area.getPopupMenu();
        if (popupMenu != null) {
            popupMenu.add(UIUtils.createMenuItem("Find", "Searches in the document (Ctrl+F)",
                    null, () -> {
                        searchField.selectAll();
                        searchField.requestFocusInWindow();
                    }));
            popupMenu.add(UIUtils.createMenuItem("Search and replace...", "Opens the search-and-replace dialog",
                    JIPipe.RESOURCES.getIcon16("actions/edit-find-replace.png"),
                    () -> JIPipeDesktopCodeEditorFindReplaceDialog.showDialog(area)));
        }
        return panel;
    }

    /**
     * The toolbar buttons of the editor surface: flat 25x25 icon buttons
     * whose tooltip is anchored component-relative (below the control). The
     * anchoring makes the placement independent of the mouse event's
     * coordinate translation: misdelivered events (for example while the
     * toolbar relayouts under the mouse) placed tooltips far away from the
     * hovered control (user report 2026-12-18).
     */
    private static JButton toolbarButton(String tooltip, Icon icon, Runnable action) {
        JButton button = new JButton() {
            @Override
            public Point getToolTipLocation(java.awt.event.MouseEvent event) {
                Point anchor = anchoredTooltipLocation(this);
                if (TOOLTIP_DEBUG) {
                    System.out.println("[tooltip-debug] getToolTipLocation -> " + anchor
                            + " button-loc-on-screen=" + this.getLocationOnScreen());
                }
                return anchor;
            }
        };
        button.setToolTipText(tooltip);
        button.setIcon(icon);
        UIUtils.makeButtonFlatWithSize(button, 25, 3);
        button.addActionListener(e -> action.run());
        installTooltipDebug(button);
        return button;
    }

    // ==================================================================
    // TEMPORARY tooltip diagnostics (#1124 round 6, user report: the
    // tooltip appears far away from the hovered button). Enabled with
    // -Djipipe.debug.tooltips=true. DELETE BEFORE MERGE.
    // ==================================================================

    private static final boolean TOOLTIP_DEBUG = Boolean.getBoolean("jipipe.debug.tooltips");
    private static final java.util.concurrent.atomic.AtomicInteger TOOLTIP_DEBUG_LINES =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicBoolean TOOLTIP_DEBUG_DUMPED =
            new java.util.concurrent.atomic.AtomicBoolean();

    private static void installTooltipDebug(JButton button) {
        if (!TOOLTIP_DEBUG) {
            return;
        }
        dumpTooltipEnvironmentOnce();
        button.addMouseMotionListener(new java.awt.event.MouseMotionAdapter() {
            @Override
            public void mouseMoved(java.awt.event.MouseEvent event) {
                if (TOOLTIP_DEBUG_LINES.incrementAndGet() > 40) {
                    return;
                }
                Point eventScreen = event.getLocationOnScreen();
                Point treeConverted = event.getPoint();
                SwingUtilities.convertPointToScreen(treeConverted, button);
                PointerInfo pointerInfo = MouseInfo.getPointerInfo();
                Point truePointer = pointerInfo != null ? pointerInfo.getLocation() : null;
                Window window = SwingUtilities.getWindowAncestor(button);
                System.out.printf("[tooltip-debug] event-screen=%s tree-converted=%s true-pointer=%s"
                                + " button-loc-on-screen=%s window-loc=%s window-bounds=%s%n",
                        eventScreen, treeConverted, truePointer, button.getLocationOnScreen(),
                        window != null ? window.getLocation() : null,
                        window != null ? window.getBounds() : null);
                dumpActualTooltip(button);
            }
        });
    }

    /**
     * Finds the visible tooltip window/component after the manager showed it
     * and prints where it actually is: window location, its parent (light/
     * medium/heavy), and its layered-pane location.
     */
    private static void dumpActualTooltip(JButton button) {
        if (!TOOLTIP_DEBUG) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            for (Window window : Window.getWindows()) {
                if (!window.isShowing()) {
                    continue;
                }
                JComponent tip = findToolTipComponent(window);
                if (tip != null && tip.isShowing()) {
                    Point actual = tip.getLocationOnScreen();
                    System.out.printf("[tooltip-debug] actual-tooltip window=%s loc=%s size=%s"
                                    + " parent-is-layered=%s root=%s%n",
                            window.getClass().getName(), actual,
                            new Dimension(tip.getWidth(), tip.getHeight()),
                            tip.getParent() instanceof JLayeredPane,
                            SwingUtilities.getRoot(tip).getClass().getSimpleName());
                }
            }
        });
    }

    private static JComponent findToolTipComponent(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JToolTip toolTip) {
                return toolTip;
            }
            if (child instanceof Container nested) {
                JComponent found = findToolTipComponent(nested);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void dumpTooltipEnvironmentOnce() {
        if (!TOOLTIP_DEBUG_DUMPED.compareAndSet(false, true)) {
            return;
        }
        System.out.println("[tooltip-debug] java=" + System.getProperty("java.version")
                + " vendor=" + System.getProperty("java.vendor")
                + " os=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + " session=" + System.getenv("XDG_SESSION_TYPE")
                + " uiScale-property=" + System.getProperty("sun.java2d.uiScale"));
        for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
            GraphicsConfiguration configuration = device.getDefaultConfiguration();
            System.out.println("[tooltip-debug] screen " + device.getIDstring()
                    + " bounds=" + configuration.getBounds()
                    + " transform=" + configuration.getDefaultTransform()
                    + " insets=" + Toolkit.getDefaultToolkit().getScreenInsets(configuration));
        }
    }

    /**
     * @param component the control
     * @return the tooltip location relative to the control: below it
     */
    private static Point anchoredTooltipLocation(JComponent component) {
        return new Point(0, component.getHeight() + 6);
    }

    /**
     * The large-editor surface panel: ends an ongoing external editor session
     * when the surface is removed from its hierarchy (no orphaned timers or
     * temp files).
     */
    private static final class EditorPanel extends JPanel {

        private final Runnable disposeHook;

        private EditorPanel(Runnable disposeHook) {
            this.disposeHook = disposeHook;
        }

        @Override
        public void removeNotify() {
            disposeHook.run();
            super.removeNotify();
        }
    }

    /**
     * Wraps the editor into a scroll pane with the error strip (for the roles
     * and settings where the strip applies). The strip reads the parser
     * notices of the editor.
     */
    public static JComponent wrapWithErrorStrip(RSyntaxTextArea area) {
        return wrapInScroll(area, true);
    }

    private static final String COMPLETION_KEY = "jipipe.code-editor.completion";
    private static final String VARIABLES_KEY = "jipipe.code-editor.expression-variables";

    private static void installCompletion(RSyntaxTextArea area, JIPipeDesktopCodeEditorRole role,
                                          String mimeType, Set<JIPipeExpressionParameterVariableInfo> variables) {
        if (role.isExpression()) {
            installExpressionCompletion(area, variables == null ? Set.of() : variables);
            return;
        }
        AutoCompletion autoCompletion = buildAutoCompletion(
                new JIPipeKeywordCompletionProvider(mimeType, keywordsFor(mimeType)));
        autoCompletion.install(area);
        area.putClientProperty(COMPLETION_KEY, autoCompletion);
    }

    /**
     * (Re)installs the expression completion onto the editor with the given
     * variables: the variable set can change after the editor was created
     * (global parameters, annotations), so callers refresh it. No-op when
     * completion is switched off in the settings.
     */
    public static void installExpressionCompletion(RSyntaxTextArea area,
                                                   Set<JIPipeExpressionParameterVariableInfo> variables) {
        Set<JIPipeExpressionParameterVariableInfo> stored = variables == null ? Set.of() : Set.copyOf(variables);
        area.putClientProperty(VARIABLES_KEY, stored);
        if (area.getClientProperty(COMPLETION_KEY) instanceof AutoCompletion installed) {
            installed.uninstall();
            area.putClientProperty(COMPLETION_KEY, null);
        }
        if (!settings().isCompletionEnabled()) {
            return;
        }
        AutoCompletion autoCompletion = buildAutoCompletion(new JIPipeExpressionCompletionProvider(stored));
        autoCompletion.install(area);
        area.putClientProperty(COMPLETION_KEY, autoCompletion);
    }

    private static AutoCompletion buildAutoCompletion(CompletionProvider provider) {
        AutoCompletion autoCompletion = new AutoCompletion(provider);
        // Mitigation policy: explicit Ctrl+Space only; auto-activation is the
        // settings opt-in ("Automatic popup while typing")
        autoCompletion.setAutoActivationEnabled(settings().isCompletionAutoActivation());
        autoCompletion.setShowDescWindow(true);
        // The modern popup: two-line rows with glyphs and the app's flat
        // selection; the window chrome is flattened by the decorator; the
        // description window follows the theme
        autoCompletion.setListCellRenderer(new JIPipeCompletionCellRenderer());
        autoCompletion.setDescriptionWindowColor(themeDescriptionColor());
        JIPipeCompletionPopupDecorator.install();
        return autoCompletion;
    }

    /**
     * @return the description window background for the active theme (a
     * neutral flat surface)
     */
    static Color themeDescriptionColor() {
        Color background = UIManager.getColor("Panel.background");
        return background != null ? background : new Color(0xF5F5F5);
    }

    /**
     * The keyword lists per script language (data; extended per language as
     * needed - the providers are cheap).
     */
    private static List<String> keywordsFor(String mimeType) {
        if ("text/x-python".equals(mimeType)) {
            return List.of("and", "as", "assert", "break", "class", "continue", "def", "del", "elif", "else",
                    "except", "False", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda",
                    "None", "nonlocal", "not", "or", "pass", "raise", "return", "True", "try", "while", "with", "yield");
        }
        if ("text/x-r".equals(mimeType)) {
            return List.of("break", "else", "for", "function", "if", "in", "next", "repeat", "return", "TRUE",
                    "FALSE", "NULL", "NA", "Inf", "NaN", "while");
        }
        if ("text/x-groovy".equals(mimeType)) {
            return List.of("as", "assert", "break", "case", "catch", "class", "continue", "def", "default", "do",
                    "else", "finally", "for", "if", "import", "in", "new", "return", "switch", "this", "throw",
                    "try", "while", "true", "false", "null");
        }
        return List.of();
    }

    /**
     * Applies the configured editor font to the area (font family and size
     * from the code editor settings).
     */
    public static void applyFont(RSyntaxTextArea area) {
        JIPipeDesktopCodeEditorApplicationSettings settings = settings();
        Font current = area.getFont();
        Font wanted = new Font(settings.getFontFamily(), current.getStyle(), settings.getFontSize());
        if (!current.getFontName().equals(wanted.getFontName()) || current.getSize() != wanted.getSize()) {
            area.setFont(wanted);
        }
    }

    private static JIPipeDesktopCodeEditorApplicationSettings settings() {
        JIPipeDesktopCodeEditorApplicationSettings settings =
                JIPipeDesktopCodeEditorApplicationSettings.getInstance();
        return settings != null ? settings : new JIPipeDesktopCodeEditorApplicationSettings();
    }

    private static void registerLive(RSyntaxTextArea area) {
        LIVE_EDITORS.removeIf(reference -> reference.get() == null);
        LIVE_EDITORS.add(new WeakReference<>(area));
    }

    private static void installSettingsListener() {
        if (settingsListenerInstalled) {
            return;
        }
        settingsListenerInstalled = true;
        JIPipeDesktopCodeEditorApplicationSettings sheet = JIPipeDesktopCodeEditorApplicationSettings.getInstance();
        if (sheet != null) {
            sheet.getParameterChangedEventEmitter().subscribeLambda((emitter, event) ->
                    SwingUtilities.invokeLater(JIPipeDesktopCodeEditorFactory::refreshAll));
        }
    }
    /**
     * Re-applies theme, font and feature toggles to every live editor
     * (the theme lifecycle fix: editors created before a theme or settings
     * change restyle immediately instead of keeping stale colors).
     */
    public static void refreshAll() {
        List<WeakReference<RSyntaxTextArea>> stale = new ArrayList<>();
        for (WeakReference<RSyntaxTextArea> reference : LIVE_EDITORS) {
            RSyntaxTextArea area = reference.get();
            if (area == null) {
                stale.add(reference);
                continue;
            }
            ThemeUtils.applyThemeToCodeEditor(area);
            area.setBackground(UIManager.getColor("TextArea.background"));
            applyFont(area);
            if (area instanceof JIPipeDesktopRSyntaxTextArea typedArea) {
                applyFeatureToggles(typedArea);
                applyCompletionSetting(typedArea);
            }
        }
        LIVE_EDITORS.removeAll(stale);
    }

    private static void applyFeatureToggles(JIPipeDesktopRSyntaxTextArea area) {
        JIPipeDesktopCodeEditorApplicationSettings settings = settings();
        boolean chrome = area.getRole().hasLargeEditorChrome();
        area.setCodeFoldingEnabled(chrome && settings.isCodeFolding());
        area.setMarkOccurrences(chrome && settings.isMarkOccurrences());
        area.setPaintTabLines(chrome && settings.isWhitespaceVisible());
        area.setWhitespaceVisible(chrome && settings.isWhitespaceVisible());
    }

    /**
     * Applies the completion setting to a live editor: installs or uninstalls
     * the popup on the fly. Expression editors keep their stored variables.
     */
    private static void applyCompletionSetting(JIPipeDesktopRSyntaxTextArea area) {
        boolean enabled = settings().isCompletionEnabled();
        boolean installed = area.getClientProperty(COMPLETION_KEY) instanceof AutoCompletion;
        if (enabled == installed) {
            return;
        }
        if (!enabled) {
            ((AutoCompletion) area.getClientProperty(COMPLETION_KEY)).uninstall();
            area.putClientProperty(COMPLETION_KEY, null);
            return;
        }
        if (area.getRole().isExpression()) {
            installExpressionCompletion(area, expressionVariablesOf(area));
        } else {
            AutoCompletion autoCompletion = buildAutoCompletion(
                    new JIPipeKeywordCompletionProvider(area.getMimeType(), keywordsFor(area.getMimeType())));
            autoCompletion.install(area);
            area.putClientProperty(COMPLETION_KEY, autoCompletion);
        }
    }

    @SuppressWarnings("unchecked")
    private static Set<JIPipeExpressionParameterVariableInfo> expressionVariablesOf(RSyntaxTextArea area) {
        Object stored = area.getClientProperty(VARIABLES_KEY);
        return stored instanceof Set ? (Set<JIPipeExpressionParameterVariableInfo>) stored : Set.of();
    }

    /**
     * The number of live editors (test access).
     */
    static int liveEditorCount() {
        LIVE_EDITORS.removeIf(reference -> reference.get() == null);
        return LIVE_EDITORS.size();
    }

    /**
     * The shared RSTA subclass: carries the role and mime type for the live
     * refresh, and keeps the inline Tab-to-focus-transfer behavior of the
     * previous shared field.
     */
    public static class JIPipeDesktopRSyntaxTextArea extends org.hkijena.jipipe.desktop.commons.components.textfield.JIPipeDesktopRSyntaxTextField {

        private final JIPipeDesktopCodeEditorRole role;
        private final String mimeType;

        public JIPipeDesktopRSyntaxTextArea(JIPipeDesktopCodeEditorRole role, String mimeType) {
            this.role = Objects.requireNonNull(role);
            this.mimeType = Objects.requireNonNull(mimeType);
            setTabTransfersFocus(!role.hasLargeEditorChrome());
        }

        public JIPipeDesktopRSyntaxTextArea(JIPipeDesktopCodeEditorRole role, String mimeType,
                                            org.fife.ui.rsyntaxtextarea.RSyntaxDocument document) {
            super(document);
            this.role = Objects.requireNonNull(role);
            this.mimeType = Objects.requireNonNull(mimeType);
            setTabTransfersFocus(!role.hasLargeEditorChrome());
        }

        public JIPipeDesktopCodeEditorRole getRole() {
            return role;
        }

        public String getMimeType() {
            return mimeType;
        }
    }
}
