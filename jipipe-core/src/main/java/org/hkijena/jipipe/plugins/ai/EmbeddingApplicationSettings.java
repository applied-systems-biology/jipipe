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

package org.hkijena.jipipe.plugins.ai;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationSettingsSheetCategory;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationsSettingsSheet;
import org.hkijena.jipipe.plugins.ai.environments.EmbeddingModelEnvironment;
import org.hkijena.jipipe.plugins.ai.environments.OptionalEmbeddingModelEnvironment;
import org.hkijena.jipipe.plugins.parameters.library.jipipe.JIPipeArtifactQueryParameter;

import javax.swing.*;

/**
 * The "Embedding" settings sheet: the embedding model override (semantic
 * search and related AI features). A dedicated top-level category, separate
 * from the AI setup tree (the former AI feature sheet's embedding knob moved
 * here; its saved value resets once because the parameter moved sheets).
 */
public class EmbeddingApplicationSettings extends JIPipeDefaultApplicationsSettingsSheet {

    /**
     * The registration id (persisted in profiles; must never change).
     */
    public static final String ID = "org.hkijena.jipipe:ai-embedding";

    /**
     * The dedicated settings tree category of this sheet.
     */
    public static final String CATEGORY = "Embedding";

    private OptionalEmbeddingModelEnvironment overrideEmbeddingModelEnvironment = new OptionalEmbeddingModelEnvironment();

    public static EmbeddingApplicationSettings getInstance() {
        return JIPipe.getSettings().getById(ID, EmbeddingApplicationSettings.class);
    }

    @SetJIPipeDocumentation(name = "Override embedding model", description = "Allows to overwrite the embedding model (semantic search etc.)")
    @JIPipeParameter("embedding-model")
    public OptionalEmbeddingModelEnvironment getOverrideEmbeddingModelEnvironment() {
        return overrideEmbeddingModelEnvironment;
    }

    @JIPipeParameter("embedding-model")
    public void setOverrideEmbeddingModelEnvironment(OptionalEmbeddingModelEnvironment overrideEmbeddingModelEnvironment) {
        this.overrideEmbeddingModelEnvironment = overrideEmbeddingModelEnvironment;
    }

    /**
     * The effective embedding model: the override when enabled and valid, the
     * default artifact-derived model otherwise.
     *
     * @return the embedding model environment
     */
    public EmbeddingModelEnvironment getEmbeddingModelEnvironment() {
        if (overrideEmbeddingModelEnvironment.isEnabled() && overrideEmbeddingModelEnvironment.getContent().isValid()) {
            return new EmbeddingModelEnvironment(overrideEmbeddingModelEnvironment.getContent());
        } else {
            EmbeddingModelEnvironment environment = new EmbeddingModelEnvironment();
            environment.setLoadFromArtifact(true);
            environment.setArtifactQuery(new JIPipeArtifactQueryParameter(AIPlugin.DEFAULT_EMBEDDING_ARTIFACT));
            return environment;
        }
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
        return JIPipe.RESOURCES.getIcon16("actions/brain.png");
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public Icon getIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/brain.png");
    }

    @Override
    public String getName() {
        return "Embedding";
    }

    @Override
    public String getDescription() {
        return "Settings for the embedding model used by AI features (semantic search etc.)";
    }
}
