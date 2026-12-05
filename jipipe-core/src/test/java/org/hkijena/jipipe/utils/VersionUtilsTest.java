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

package org.hkijena.jipipe.utils;

import org.hkijena.jipipe.api.JIPipeBuildInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the version resolution order (stamp preferred, manifest fallback)
 * and the comparison behavior without channel markers (work item #1372,
 * plan tasks 4.1 and 4.6).
 */
class VersionUtilsTest {

    @AfterEach
    void restoreBuildInfo() {
        JIPipeBuildInfo.setForTests(null);
    }

    private static void stamp(String version, String channel) {
        Properties properties = new Properties();
        properties.setProperty("build.version", version);
        properties.setProperty("build.channel", channel);
        JIPipeBuildInfo.setForTests(new JIPipeBuildInfo(properties));
    }

    @Test
    void stampIsPreferredOverManifest() {
        stamp("6.1.2402", "volvox");
        assertEquals("6.1.2402", VersionUtils.getJIPipeVersion());
    }

    @Test
    void devStampFallsBackToManifestResolution() {
        stamp("dev", "dev");
        // in a test build the manifest is absent, so the fallback applies
        assertEquals(VersionUtils.FALLBACK_VERSION, VersionUtils.getJIPipeVersion());
    }

    @Test
    void noStampAtAllFallsBackToManifestResolution() {
        // An empty build info is the "no stamp anywhere" condition; the
        // ambient filtered resource carries a real stamp in release CI
        // builds, so the condition must be established explicitly.
        JIPipeBuildInfo.setForTests(new JIPipeBuildInfo(new Properties()));
        assertEquals(VersionUtils.FALLBACK_VERSION, VersionUtils.getJIPipeVersion());
    }

    @Test
    void comparisonIsNumericWithoutMarkerHandling() {
        // plan task 4.6: no 'v' marker exists; ordering is plain numeric
        assertTrue(VersionUtils.compareVersions("6.0.2402", "6.0.2401") > 0);
        assertEquals(0, VersionUtils.compareVersions("6.1.2402", "6.1.2402"));
        assertTrue(VersionUtils.compareVersions("7.0.1", "6.999.999") > 0);
        // x.y compares greater than an older x.y.z line
        assertTrue(VersionUtils.compareVersions("6.1", "6.0.2402") > 0);
        // the Development sentinel stays equal to everything (existing contract)
        assertEquals(0, VersionUtils.compareVersions("Development", "6.0.0"));
    }
}
