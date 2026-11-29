/* Copyright by Zoltán Cseresnyés, Ruman Gerst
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
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationSettingsSheetCategory;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationsSettingsSheet;
import org.hkijena.jipipe.plugins.nodejs.OptionalNodeJsEnvironment;

import javax.swing.*;

/**
 * The "External software" settings category: external command line software
 * JIPipe integrates with, tracked as registered environments so the user
 * controls the tooling without undiscoverable environment variables. The
 * Node.js runtime lives here (used, for example, by ACP package agents);
 * further tools (uv, Git) join the same sheet later.
 */
public class JIPipeDesktopExternalSoftwareApplicationSettings extends JIPipeDefaultApplicationsSettingsSheet {

    /**
     * The registration id (persisted in profiles; must never change).
     */
    public static final String ID = "org.hkijena.jipipe:external-software";

    /**
     * The dedicated settings tree category of this sheet.
     */
    public static final String CATEGORY = "External software";

    private OptionalNodeJsEnvironment nodeJsEnvironment = new OptionalNodeJsEnvironment();

    public static JIPipeDesktopExternalSoftwareApplicationSettings getInstance() {
        return JIPipe.getSettings().getById(ID, JIPipeDesktopExternalSoftwareApplicationSettings.class);
    }

    @SetJIPipeDocumentation(name = "Override Node.js runtime", description = "Allows to override the Node.js runtime that JIPipe uses, "
            + "for example for ACP package agents. If disabled, JIPipe picks Node.js from the system (PATH and known " +
            "version-manager directories such as nvm).")
    @JIPipeParameter("node-js-environment")
    public OptionalNodeJsEnvironment getNodeJsEnvironment() {
        return nodeJsEnvironment;
    }

    @JIPipeParameter("node-js-environment")
    public void setNodeJsEnvironment(OptionalNodeJsEnvironment nodeJsEnvironment) {
        this.nodeJsEnvironment = nodeJsEnvironment;
    }

    @Override
    public JIPipeDefaultApplicationSettingsSheetCategory getDefaultCategory() {
        return JIPipeDefaultApplicationSettingsSheetCategory.General;
    }

    @Override
    public String getCategory() {
        return CATEGORY;
    }

    @Override
    public Icon getCategoryIcon() {
        return JIPipe.RESOURCES.getIcon16("apps/utilities-terminal.png");
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public Icon getIcon() {
        return JIPipe.RESOURCES.getIcon16("apps/utilities-terminal.png");
    }

    @Override
    public String getName() {
        return "External software";
    }

    @Override
    public String getDescription() {
        return "Settings for external command line software JIPipe integrates with (Node.js, and more later)";
    }
}
