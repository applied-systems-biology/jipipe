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

package org.hkijena.jipipe.plugins.settings.application;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationSettingsSheetCategory;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationsSettingsSheet;

import javax.swing.*;

/**
 * The <em>AI</em> category anchor of the settings tree (ACP client panel
 * plan, Task 9): a seed-exempt placeholder sheet with no parameters of its
 * own, whose form is replaced by the AI store page ({@link
 * org.hkijena.jipipe.desktop.app.settings.ai.JIPipeDesktopAISettingsStorePage})
 * through {@code registerMergedPage}. It gives the AI store its own category
 * in the tree; the {@code org.hkijena.jipipe:ai} (AI features) and
 * {@code org.hkijena.jipipe:mcp} (MCP server) sheets are moved into that
 * category as regular tree sheets (deliberately NOT through
 * {@code registerAbsorbedSheet}, which would remove their tree entries and
 * break the deep links from the AI monitor, so their settings surface stays
 * reachable).
 */
public class JIPipeDesktopAIStoreApplicationSettings extends JIPipeDefaultApplicationsSettingsSheet {

    /**
     * The registration id (persisted in profiles; must never change).
     */
    public static final String ID = "org.hkijena.jipipe:ai-store";

    /**
     * The category name the AI store and the AI feature sheets appear under.
     */
    public static final String CATEGORY = "AI";

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public Icon getIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/ai.png");
    }

    @Override
    public String getName() {
        // The tree shows "AI" > "Setup" and "MCP" (the merged AI store page).
        return "Setup";
    }

    @Override
    public String getDescription() {
        return "AI capabilities: what is installed, what is missing, and the external agents JIPipe can talk to";
    }

    @Override
    public String getCategory() {
        return CATEGORY;
    }

    @Override
    public Icon getCategoryIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/ai.png");
    }

    @Override
    public JIPipeDefaultApplicationSettingsSheetCategory getDefaultCategory() {
        return JIPipeDefaultApplicationSettingsSheetCategory.General;
    }

    /**
     * {@inheritDoc}
     * <p>
     * The placeholder anchor has no parameters of its own (it hosts the AI
     * store merged page), so an empty document block would be pure profile
     * noise. The engine must not seed one.
     *
     * @return always {@code true}
     */
    @Override
    public boolean isSeedExempt() {
        return true;
    }
}
