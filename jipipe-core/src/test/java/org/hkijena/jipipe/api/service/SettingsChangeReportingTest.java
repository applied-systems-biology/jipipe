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

package org.hkijena.jipipe.api.service;

import org.hkijena.jipipe.api.service.components.JIPipeSettingsServiceComponent;
import org.hkijena.jipipe.api.service.components.JIPipeSettingsServiceComponent.SettingsChangedEvent;
import org.hkijena.jipipe.api.settings.JIPipeSettingKey;
import org.hkijena.jipipe.api.settings.SettingsBinding;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the <b>change reporting</b> contract of
 * {@link JIPipeSettingsServiceComponent} for locations that start existing
 * <em>after</em> the settings document was materialized (issue #1485): a
 * first-time sheet block (seeded when its bridge attaches - the "configure
 * authors for the first time" scenario) and a key registered late must both
 * deliver change events when written. Before the fix, such locations
 * scheduled their save (so the value reached settings.json) but never fired
 * a change event, so UI subscribers (such as the author status control) kept
 * their stale content until the next restart.
 */
class SettingsChangeReportingTest {

    @TempDir
    Path tempDir;

    private final List<JIPipeSettingsServiceComponent> components = new ArrayList<>();

    private JIPipeSettingsServiceComponent component() {
        JIPipeSettingsServiceComponent c = JIPipeSettingsServiceComponent.forTesting(tempDir);
        components.add(c);
        return c;
    }

    @AfterEach
    void disposeComponents() {
        for (JIPipeSettingsServiceComponent c : components) {
            c.dispose();
        }
    }

    /**
     * Change events are delivered on the Swing EDT when a display is present
     * (inline only in headless runs): pump the EDT once, deterministically.
     */
    private static void pumpEdt() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
        });
    }

    /**
     * The sheet-bridge path: the document materializes empty (a fresh
     * profile), the sheet's block is seeded when the bridge attaches, and a
     * later sheet edit must report a whole-block change event.
     */
    @Test
    void sheetBlockAppearingAfterMaterializationDeliversChangeEvents() throws Exception {
        JIPipeSettingsServiceComponent c = component();
        List<SettingsChangedEvent> events = new ArrayList<>();
        c.getChangedEventEmitter().subscribeLambda((emitter, event) -> events.add(event));

        JIPipeSettingsServiceComponentTest.ProbeSheet sheet = new JIPipeSettingsServiceComponentTest.ProbeSheet();
        c.attachSheet(sheet);
        c.saveNowForTesting(); // consume the attach/seed bookkeeping
        events.clear();

        sheet.setTheme("Dark");
        pumpEdt();

        assertTrue(events.stream().anyMatch(event -> "sheet:probe-sheet".equals(event.getPath())),
                "an edit of a sheet block that was seeded after the document was materialized must deliver a change event");
    }

    /**
     * The binding path: a key registered (and observed) after the document
     * was materialized must deliver a change event when its binding writes.
     */
    @Test
    void keyRegisteredAfterMaterializationDeliversChangeEvents() throws Exception {
        JIPipeSettingsServiceComponent c = component();
        List<SettingsChangedEvent> events = new ArrayList<>();
        c.getChangedEventEmitter().subscribeLambda((emitter, event) -> events.add(event));

        JIPipeSettingKey<Boolean> key = JIPipeSettingKey.bool("registry:late-block", "flag", Boolean.class)
                .defaultValue(false)
                .scope(SettingsScope.APPLICATION);
        c.registerKey(key);
        SettingsBinding<Boolean> binding = c.bind(key);

        binding.set(true);
        pumpEdt();

        assertTrue(events.stream().anyMatch(event -> "registry:late-block/flag".equals(event.getPath())),
                "a write to a key registered after the document was materialized must deliver a change event");
    }
}
