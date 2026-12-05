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

package org.hkijena.jipipe.api;

import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Tests the build stamp ({@link JIPipeBuildInfo}): the filtered
 * build-info.properties resource, the dev fallback, and the test hook
 * (work item #1372, plan task 4.1).
 */
class JIPipeBuildInfoTest {

    @Test
    void explicitPropertiesAreExposed() {
        Properties properties = new Properties();
        properties.setProperty("build.version", "6.1.2402");
        properties.setProperty("build.channel", "volvox");
        JIPipeBuildInfo info = new JIPipeBuildInfo(properties);
        assertEquals("6.1.2402", info.getVersion());
        assertEquals("volvox", info.getChannel());
        assertEquals(false, info.isDev());
    }

    @Test
    void emptyPropertiesMeanDev() {
        JIPipeBuildInfo info = new JIPipeBuildInfo(new Properties());
        assertEquals("dev", info.getVersion());
        assertEquals("dev", info.getChannel());
        assertEquals(true, info.isDev());
    }

    @Test
    void filteredResourceIsPresentAndParsesConsistently() {
        // The Maven build filters build-info.properties into the classpath;
        // its values follow the build's -Djipipe.build.* flags (dev for
        // plain builds, the x.y.IID stamp plus channel for release CI), so
        // only presence and internal consistency are pinned here.
        JIPipeBuildInfo info = JIPipeBuildInfo.loadFromResources();
        assertNotNull(info);
        assertEquals("dev".equals(info.getVersion()), info.isDev());
    }

    @Test
    void testHookOverridesAndRestores() {
        JIPipeBuildInfo before = JIPipeBuildInfo.get();
        try {
            Properties properties = new Properties();
            properties.setProperty("build.version", "6.2.9999");
            properties.setProperty("build.channel", "stable");
            JIPipeBuildInfo.setForTests(new JIPipeBuildInfo(properties));
            assertEquals("6.2.9999", JIPipeBuildInfo.get().getVersion());
            assertEquals("stable", JIPipeBuildInfo.get().getChannel());
        } finally {
            JIPipeBuildInfo.setForTests(before);
        }
        assertEquals(before.getVersion(), JIPipeBuildInfo.get().getVersion());
    }
}
