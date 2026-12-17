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

package org.hkijena.jipipe.plugins.settings.application;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationsSettingsSheet;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationSettingsSheetCategory;
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;

/**
 * Code editor settings (#1124): font, completion, typing feel and the
 * one-call RSTA features. The sheet is the registration anchor of the
 * "Code editor" settings section; its parameters are persisted through the
 * standard sheet bridge and applied live to open editors by the shared
 * factory.
 */
public class JIPipeDesktopCodeEditorApplicationSettings extends JIPipeDefaultApplicationsSettingsSheet {

    /**
     * The registration id (persisted in profiles; must never change).
     */
    public static final String ID = "org.hkijena.jipipe:code-editor";

    /**
     * The section's category in the settings tree.
     */
    public static final String CATEGORY = "Appearance & accessibility";

    /**
     * The sheet id of the merged "Code editor" section page (the merged-page
     * registration anchor, like the appearance/keyboard anchors).
     */
    public static final String SECTION_ID = "org.hkijena.jipipe:desktop-code-editor";

    private String fontFamily = Font.MONOSPACED;
    private int fontSize = 13;
    private boolean completionEnabled = true;
    private boolean completionAutoActivation = false;
    private boolean autoCloseEnabled = true;
    private boolean whitespaceVisible = false;
    private boolean codeFolding = true;
    private boolean markOccurrences = true;
    private boolean errorStrip = true;

    public static JIPipeDesktopCodeEditorApplicationSettings getInstance() {
        return JIPipe.getSettings().getById(ID, JIPipeDesktopCodeEditorApplicationSettings.class);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public Icon getIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/edit.png");
    }

    @Override
    public String getName() {
        return "Code editor";
    }

    @Override
    public String getDescription() {
        return "Font, completion, typing feel and editor features";
    }

    @Override
    public String getCategory() {
        return CATEGORY;
    }

    @Override
    public Icon getCategoryIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/edit.png");
    }

    @Override
    public JIPipeDefaultApplicationSettingsSheetCategory getDefaultCategory() {
        return JIPipeDefaultApplicationSettingsSheetCategory.UI;
    }

    @SetJIPipeDocumentation(name = "Font family", description = "Font family used by the code and expression editors")
    @JIPipeParameter("font-family")
    public String getFontFamily() {
        return fontFamily;
    }

    @JIPipeParameter("font-family")
    public void setFontFamily(String fontFamily) {
        this.fontFamily = fontFamily;
    }

    @SetJIPipeDocumentation(name = "Font size", description = "Font size used by the code and expression editors")
    @JIPipeParameter("font-size")
    public int getFontSize() {
        return fontSize;
    }

    @JIPipeParameter("font-size")
    public void setFontSize(int fontSize) {
        this.fontSize = fontSize;
    }

    @SetJIPipeDocumentation(name = "Enable completion", description = "Enables code completion in the expression, script and code editors (triggered with Ctrl+Space)")
    @JIPipeParameter("completion-enabled")
    public boolean isCompletionEnabled() {
        return completionEnabled;
    }

    @JIPipeParameter("completion-enabled")
    public void setCompletionEnabled(boolean completionEnabled) {
        this.completionEnabled = completionEnabled;
    }

    @SetJIPipeDocumentation(name = "Automatic popup while typing", description = "If enabled, the completion popup opens automatically while typing (off by default: the popup opens on Ctrl+Space)")
    @JIPipeParameter("completion-auto-activation")
    public boolean isCompletionAutoActivation() {
        return completionAutoActivation;
    }

    @JIPipeParameter("completion-auto-activation")
    public void setCompletionAutoActivation(boolean completionAutoActivation) {
        this.completionAutoActivation = completionAutoActivation;
    }

    @SetJIPipeDocumentation(name = "Auto-close brackets and quotes", description = "Automatically close brackets and quotes while typing")
    @JIPipeParameter("auto-close-enabled")
    public boolean isAutoCloseEnabled() {
        return autoCloseEnabled;
    }

    @JIPipeParameter("auto-close-enabled")
    public void setAutoCloseEnabled(boolean autoCloseEnabled) {
        this.autoCloseEnabled = autoCloseEnabled;
    }

    @SetJIPipeDocumentation(name = "Show whitespace", description = "Shows tabs and spaces as visible characters in the script and code editors")
    @JIPipeParameter("whitespace-visible")
    public boolean isWhitespaceVisible() {
        return whitespaceVisible;
    }

    @JIPipeParameter("whitespace-visible")
    public void setWhitespaceVisible(boolean whitespaceVisible) {
        this.whitespaceVisible = whitespaceVisible;
    }

    @SetJIPipeDocumentation(name = "Code folding", description = "Enables code folding in the script and code editors")
    @JIPipeParameter("code-folding")
    public boolean isCodeFolding() {
        return codeFolding;
    }

    @JIPipeParameter("code-folding")
    public void setCodeFolding(boolean codeFolding) {
        this.codeFolding = codeFolding;
    }

    @SetJIPipeDocumentation(name = "Mark occurrences", description = "Highlights other occurrences of the word at the caret")
    @JIPipeParameter("mark-occurrences")
    public boolean isMarkOccurrences() {
        return markOccurrences;
    }

    @JIPipeParameter("mark-occurrences")
    public void setMarkOccurrences(boolean markOccurrences) {
        this.markOccurrences = markOccurrences;
    }

    @SetJIPipeDocumentation(name = "Error strip", description = "Shows the error strip with markers for errors and warnings in the script and code editors")
    @JIPipeParameter("error-strip")
    public boolean isErrorStrip() {
        return errorStrip;
    }

    @JIPipeParameter("error-strip")
    public void setErrorStrip(boolean errorStrip) {
        this.errorStrip = errorStrip;
    }
}
