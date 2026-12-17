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
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings;
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;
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
        area.setSyntaxEditingStyle(mimeType);
        area.setCodeFoldingEnabled(role.hasLargeEditorChrome() && settings().isCodeFolding());
        area.setMarkOccurrences(role.hasLargeEditorChrome() && settings().isMarkOccurrences());
        area.setPaintTabLines(role.hasLargeEditorChrome() && settings().isWhitespaceVisible());
        area.setWhitespaceVisible(role.hasLargeEditorChrome() && settings().isWhitespaceVisible());
        area.setTabsEmulated(false);
        area.setTabSize(4);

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
     * Wraps the editor into a scroll pane with the error strip (for the roles
     * and settings where the strip applies). The strip reads the parser
     * notices of the editor.
     */
    public static JComponent wrapWithErrorStrip(RSyntaxTextArea area) {
        RTextScrollPane scrollPane = new RTextScrollPane(area);
        scrollPane.setLineNumbersEnabled(true);
        scrollPane.setFoldIndicatorEnabled(area.isCodeFoldingEnabled());
        ErrorStrip errorStrip = new ErrorStrip(area);
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(scrollPane, BorderLayout.CENTER);
        panel.add(errorStrip, BorderLayout.LINE_END);
        return panel;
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
        return autoCompletion;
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
        }

        public JIPipeDesktopRSyntaxTextArea(JIPipeDesktopCodeEditorRole role, String mimeType,
                                            org.fife.ui.rsyntaxtextarea.RSyntaxDocument document) {
            super(document);
            this.role = Objects.requireNonNull(role);
            this.mimeType = Objects.requireNonNull(mimeType);
        }

        public JIPipeDesktopCodeEditorRole getRole() {
            return role;
        }

        public String getMimeType() {
            return mimeType;
        }
    }
}
