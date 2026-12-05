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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests the application identity: display-mode rendering, the default
 * mode rules, and the profile keying shape (work item #1372, plan task
 * 4.3; the profile directory itself is plan task 4.5).
 */
class JIPipeApplicationIdentityTest {

    @AfterEach
    void restoreIdentity() {
        JIPipeApplicationIdentity.resetForTests();
        JIPipeBuildInfo.setForTests(null);
    }

    private static void setStamp(String version, String channel) {
        Properties properties = new Properties();
        properties.setProperty("build.version", version);
        properties.setProperty("build.channel", channel);
        JIPipeBuildInfo.setForTests(new JIPipeBuildInfo(properties));
    }

    @Test
    void stableModeRendersPlainProductTitle() {
        setStamp("6.1.2404", "stable");
        JIPipeApplicationIdentity.setForTests(JIPipeApplicationIdentity.DisplayMode.STABLE);
        JIPipeApplicationIdentity identity = JIPipeApplicationIdentity.current();
        assertEquals("JIPipe", identity.getWindowTitle());
        assertEquals("JIPipe 6.1.2404", identity.getSplashLabel());
        assertEquals("6.1", identity.getProfileKey());
    }

    @Test
    void volvoxModeRendersXYTitleAndFullSplash() {
        setStamp("6.1.2402", "volvox");
        JIPipeApplicationIdentity.setForTests(JIPipeApplicationIdentity.DisplayMode.VOLVOX);
        JIPipeApplicationIdentity identity = JIPipeApplicationIdentity.current();
        assertEquals("JIPipe 6.1", identity.getWindowTitle());
        assertEquals("JIPipe 6.1.2402", identity.getSplashLabel());
        assertEquals("6.1", identity.getProfileKey());
    }

    @Test
    void explicitModeRendersFullVersionEverywhere() {
        setStamp("6.1.2404", "volvox");
        JIPipeApplicationIdentity.setForTests(JIPipeApplicationIdentity.DisplayMode.EXPLICIT);
        JIPipeApplicationIdentity identity = JIPipeApplicationIdentity.current();
        assertEquals("JIPipe 6.1.2404", identity.getWindowTitle());
        assertEquals("JIPipe 6.1.2404", identity.getSplashLabel());
        assertEquals("6.1.2404", identity.getProfileKey());
    }

    @Test
    void devModeRendersDev() {
        JIPipeApplicationIdentity.setForTests(JIPipeApplicationIdentity.DisplayMode.DEV);
        JIPipeApplicationIdentity identity = JIPipeApplicationIdentity.current();
        assertEquals("JIPipe dev", identity.getWindowTitle());
        assertEquals("JIPipe dev", identity.getSplashLabel());
        assertEquals("dev", identity.getProfileKey());
    }

    @Test
    void stampedBuildDefaultsToStableMode() {
        setStamp("6.1.2404", "stable");
        JIPipeApplicationIdentity.resetForTests();
        assertEquals(JIPipeApplicationIdentity.DisplayMode.STABLE,
                JIPipeApplicationIdentity.current().getDisplayMode());
    }

    @Test
    void unstampedBuildDefaultsToDevMode() {
        // An empty build info = unstamped; the ambient filtered resource
        // may carry a real stamp in release CI builds.
        JIPipeBuildInfo.setForTests(new JIPipeBuildInfo(new Properties()));
        JIPipeApplicationIdentity.resetForTests();
        assertEquals(JIPipeApplicationIdentity.DisplayMode.DEV,
                JIPipeApplicationIdentity.current().getDisplayMode());
    }

    @Test
    void systemPropertyOverridesDefaultMode() {
        setStamp("6.1.2404", "stable");
        JIPipeApplicationIdentity.resetForTests();
        System.setProperty("jipipe.display.mode", "volvox");
        try {
            assertEquals(JIPipeApplicationIdentity.DisplayMode.VOLVOX,
                    JIPipeApplicationIdentity.current().getDisplayMode());
        } finally {
            System.clearProperty("jipipe.display.mode");
        }
    }

    @Test
    void profileKeyIgnoresIidForLauncherModes() {
        // two consecutive volvox builds share one profile directory
        setStamp("6.1.2402", "volvox");
        JIPipeApplicationIdentity.setForTests(JIPipeApplicationIdentity.DisplayMode.VOLVOX);
        String first = JIPipeApplicationIdentity.current().getProfileKey();
        setStamp("6.1.2403", "volvox");
        JIPipeApplicationIdentity.setForTests(JIPipeApplicationIdentity.DisplayMode.VOLVOX);
        assertEquals(first, JIPipeApplicationIdentity.current().getProfileKey());
    }
}
