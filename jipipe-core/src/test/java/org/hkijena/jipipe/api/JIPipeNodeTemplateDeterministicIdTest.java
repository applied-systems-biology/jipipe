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

package org.hkijena.jipipe.api;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the deterministic plugin-template UUID contract of #1469: the
 * derivation is a pure function of the template's stable content (name,
 * description, data), so the search entry id "node-template:&lt;uuid&gt;" is
 * stable across launches and matches the prebuilt embedding bundle's keys.
 */
class JIPipeNodeTemplateDeterministicIdTest {

    @BeforeAll
    static void boot() {
        JIPipe.ensureInstance();
    }

    private static JIPipeNodeTemplate template(String name, String description, String data) {
        JIPipeNodeTemplate t = new JIPipeNodeTemplate();
        t.setName(name);
        t.setDescription(new HTMLText(description));
        t.setData(data);
        return t;
    }

    @Test
    void derivationIsPureAndContentSensitive() {
        JIPipeNodeTemplate a = template("Name A", "Desc", "{\"nodes\": []}");
        JIPipeNodeTemplate a2 = template("Name A", "Desc", "{\"nodes\": []}");
        JIPipeNodeTemplate b = template("Name A", "Desc", "{\"nodes\": [1]}");
        UUID derived = JIPipeNodeTemplate.deterministicPluginTemplateUUID(a);
        assertThat(derived)
                .isEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(a2))
                .isNotEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(b))
                .isNotNull();
    }
}
