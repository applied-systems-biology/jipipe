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

package org.hkijena.jipipe.api.project;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.OptionalJIPipeAuthorMetadata;
import org.hkijena.jipipe.plugins.settings.application.JIPipeProjectAuthorsApplicationSettings;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Tests the contracts the metadata reload of feature #1416 depends on:
 * the JSON comparison the workbench's settings-sheet commit guard uses, and
 * the events the auto-save author merge fires.
 */
public class JIPipeProjectMetadataEventsTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    @Test
    void metadataJsonSerializationReflectsActualChanges() {
        // The workbench's settings-sheet commit guard compares the metadata's
        // JSON against a snapshot of the last clean state: the JSON must be
        // stable (same values, same JSON) and must change with every change
        JIPipeProjectMetadata metadata = new JIPipeProjectMetadata();
        String before = JsonUtils.toJsonString(metadata);

        metadata.setName("Changed");
        assertNotEquals(before, JsonUtils.toJsonString(metadata));

        metadata.setName("New project");
        assertEquals(before, JsonUtils.toJsonString(metadata),
                "restoring the same values must restore the same JSON (the guard's no-op detection)");

        metadata.setSummary(new org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText("Different"));
        assertNotEquals(before, JsonUtils.toJsonString(metadata));
    }

    @Test
    void addAuthorsFromGlobalList_firesEventsOnlyOnActualMerge() {
        JIPipeProjectAuthorsApplicationSettings settings = JIPipeProjectAuthorsApplicationSettings.getInstance();
        // The test mutates the application settings singleton: save and restore
        boolean savedAutoAdd = settings.isAutomaticallyAddToProjects();
        List<OptionalJIPipeAuthorMetadata> savedAuthors = new ArrayList<>(settings.getProjectAuthors());
        try {
            settings.setAutomaticallyAddToProjects(true);
            settings.getProjectAuthors().clear();
            OptionalJIPipeAuthorMetadata entry = new OptionalJIPipeAuthorMetadata();
            entry.setEnabled(true);
            entry.getContent().setFirstName("Test");
            entry.getContent().setLastName("Author");
            settings.getProjectAuthors().add(entry);

            JIPipeProject project = new JIPipeProject();
            List<JIPipeProjectMetadata.MetadataChangedEvent> metadataEvents = new ArrayList<>();
            List<JIPipeProjectMetadata.AuthorsChangedEvent> authorEvents = new ArrayList<>();
            project.getMetadata().getMetadataChangedEventEmitter()
                    .subscribeLambda((emitter, event) -> metadataEvents.add(event));
            project.getMetadata().getAuthorsChangedEventEmitter()
                    .subscribeLambda((emitter, event) -> authorEvents.add(event));

            // The merge adds the global author: both events fire exactly once
            project.addAuthorsFromGlobalList();
            assertEquals(1, metadataEvents.size());
            assertEquals(1, authorEvents.size());
            assertEquals(1, project.getMetadata().getAuthors().size());

            // A second merge that changes nothing fires nothing (the auto-save
            // anti-spam contract, feature #753)
            project.addAuthorsFromGlobalList();
            assertEquals(1, metadataEvents.size());
            assertEquals(1, authorEvents.size());
        } finally {
            settings.getProjectAuthors().clear();
            settings.getProjectAuthors().addAll(savedAuthors);
            settings.setAutomaticallyAddToProjects(savedAutoAdd);
        }
    }
}
