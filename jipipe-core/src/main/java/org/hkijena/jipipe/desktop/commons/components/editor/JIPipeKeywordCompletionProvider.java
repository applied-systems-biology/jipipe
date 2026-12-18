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

import org.fife.ui.autocomplete.BasicCompletion;
import org.fife.ui.autocomplete.DefaultCompletionProvider;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings;

import javax.swing.text.JTextComponent;
import java.util.ArrayList;
import java.util.List;

/**
 * Keyword completion for the script languages (#1124): one completion per
 * keyword of the language's keyword list (data supplied by the factory from
 * the language definitions). Same trigger policy as the expression provider:
 * explicit Ctrl+Space, no auto-activation.
 */
public class JIPipeKeywordCompletionProvider extends DefaultCompletionProvider {

    private final List<String> keywords = new ArrayList<>();

    /**
     * @param mimeType the syntax style the keywords belong to (informational)
     * @param keywords the language's keywords
     */
    public JIPipeKeywordCompletionProvider(String mimeType, List<String> keywords) {
        this.keywords.addAll(keywords);
        for (String keyword : keywords) {
            BasicCompletion completion = new BasicCompletion(this, keyword);
            completion.setIcon(JIPipeCompletionData.icon(JIPipeCompletionData.Kind.KEYWORD));
            addCompletion(completion);
        }
    }

    /**
     * @return the keywords this provider offers (test access)
     */
    public List<String> getKeywordList() {
        return keywords;
    }

    /**
     * Auto-activation is the settings opt-in (default off: the popup opens
     * on the explicit Ctrl+Space trigger only).
     */
    @Override
    public boolean isAutoActivateOkay(JTextComponent component) {
        JIPipeDesktopCodeEditorApplicationSettings settings =
                JIPipeDesktopCodeEditorApplicationSettings.getInstance();
        return settings != null && settings.isCompletionAutoActivation();
    }
}
