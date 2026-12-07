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

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeApplicationIdentity;
import org.hkijena.jipipe.api.JIPipeBuildInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests the profile directory keying by display mode and the carry-over
 * from older profiles (work item #1372, plan task 4.5). The test JVM's
 * profile base is redirected to a temporary directory by the
 * TestProfileIsolationLauncherSessionListener.
 */
class PathUtilsProfileKeyingTest {

    private final java.util.List<Path> createdBases = new java.util.ArrayList<>();

    private String sessionOverrideProperty;

    @BeforeEach
    void rememberSessionIsolation() {
        // The launcher session listener installs the test profile base as
        // this property; this class overwrites it per test, so remember the
        // session's value and restore it afterwards. Clearing it instead
        // (the old behavior) disabled the suite's profile isolation for the
        // rest of the JVM and broke TestProfileIsolationGuardTest when the
        // class order placed this test first (CI failure 2026-12-05).
        sessionOverrideProperty = System.getProperty("jipipe.override.user.dir.base");
    }

    @AfterEach
    void restoreIdentity() throws Exception {
        JIPipeApplicationIdentity.resetForTests();
        JIPipeBuildInfo.setForTests(null);
        if (sessionOverrideProperty != null) {
            System.setProperty("jipipe.override.user.dir.base", sessionOverrideProperty);
        } else {
            System.clearProperty("jipipe.override.user.dir.base");
        }
        // The initialization settings carry their own user-dir override that
        // shadows the property; reset it as well.
        if (JIPipe.getInstance() != null) {
            JIPipe.getInstance().getInitializationSettings().setOverrideUserDirBase(null);
        }
        for (Path base : createdBases) {
            try (var stream = Files.walk(base)) {
                stream.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // best-effort temp cleanup
                    }
                });
            }
        }
        createdBases.clear();
    }

    private static void setIdentity(JIPipeApplicationIdentity.DisplayMode mode,
                                    String version, String channel) {
        Properties properties = new Properties();
        properties.setProperty("build.version", version);
        properties.setProperty("build.channel", channel);
        JIPipeBuildInfo.setForTests(new JIPipeBuildInfo(properties));
        JIPipeApplicationIdentity.setForTests(mode);
    }

    @Test
    void devModeKeysOnDev() {
        setIdentity(JIPipeApplicationIdentity.DisplayMode.DEV, "dev", "dev");
        assertEquals("dev", PathUtils.getJIPipeUserDir().getFileName().toString());
    }

    @Test
    void stableModeKeysOnXY() {
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.1.2404", "stable");
        assertEquals("6.1", PathUtils.getJIPipeUserDir().getFileName().toString());
    }

    @Test
    void volvoxModeKeysOnXY() {
        setIdentity(JIPipeApplicationIdentity.DisplayMode.VOLVOX, "6.1.2402", "volvox");
        assertEquals("6.1", PathUtils.getJIPipeUserDir().getFileName().toString());
    }

    @Test
    void explicitModeKeysOnFullVersion() {
        setIdentity(JIPipeApplicationIdentity.DisplayMode.EXPLICIT, "6.1.2404", "stable");
        assertEquals("6.1.2404", PathUtils.getJIPipeUserDir().getFileName().toString());
    }

    @Test
    void carryOverPicksTheNewestOlderProfile() throws Exception {
        Path base = withFreshBase();
        Files.createDirectories(base.resolve("6.0.0"));
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.1.2402", "stable");
        // no 6.1 profile exists yet; the 6.0.0 profile is the newest older one
        assertEquals("6.0.0",
                PathUtils.getJIPipeUserDir(true).getFileName().toString());
    }

    @Test
    void carryOverPicksTheSnapshotProfileOfTheSameLine() throws Exception {
        // The 6.0.0 snapshots all wrote into the full-version directory
        // (work item #1443); a stable 6.0.0 build keys on '6.0', and the
        // equal-version snapshot profile must still be picked
        Path base = withFreshBase();
        Files.createDirectories(base.resolve("6.0.0"));
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.0.0", "stable");
        assertEquals("6.0.0",
                PathUtils.getJIPipeUserDir(true).getFileName().toString());
    }

    @Test
    void carryOverSkipsNonNumericDirectories() throws Exception {
        Path base = withFreshBase();
        Files.createDirectories(base.resolve("dev"));
        Files.createDirectories(base.resolve("6.0.0"));
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.1.2402", "stable");
        // 'dev' is not a version; picking it would throw in compareVersions
        assertEquals("6.0.0",
                PathUtils.getJIPipeUserDir(true).getFileName().toString());
    }

    @Test
    void carryOverIgnoresExplicitProfileOfSameLine() throws Exception {
        Path base = withFreshBase();
        Files.createDirectories(base.resolve("6.1.1000"));
        setIdentity(JIPipeApplicationIdentity.DisplayMode.VOLVOX, "6.1.2402", "volvox");
        // an explicit 6.1.1000 install is NEWER-keyed than 6.1; it must not
        // be carried over into the volvox profile
        assertEquals("6.1",
                PathUtils.getJIPipeUserDir(true).getFileName().toString());
    }

    /**
     * Points the profile base at a fresh temporary directory so a test does
     * not see directories created by sibling tests in the same JVM.
     */
    private Path withFreshBase() throws Exception {
        Path base = Files.createTempDirectory("jipipe-profile-keying-");
        createdBases.add(base);
        System.setProperty("jipipe.override.user.dir.base", base.toAbsolutePath().toString());
        return base;
    }
}
