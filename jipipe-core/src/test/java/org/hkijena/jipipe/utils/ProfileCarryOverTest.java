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
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the profile carry-over that initializes a stable/volvox profile from
 * the profile of a previous build (work item #1443): the 6.0.0 snapshots all
 * wrote into a full-version directory ({@code 6.0.0}), while stable and
 * volvox key their profile on {@code x.y} ({@code 6.0}) - the carry-over must
 * copy the snapshot profile into the keyed profile, repair a profile that a
 * broken build already created, and run at most once per profile.
 * <p>
 * The test JVM's profile base is redirected to a temporary directory by the
 * {@code jipipe.override.user.dir.base} system property (see
 * {@code TestProfileIsolationLauncherSessionListener}).
 */
class ProfileCarryOverTest {

    private static final String DARK_SETTINGS = "{\"$schema\":2,\"sheet:org.hkijena.jipipe\":{\"theme\":\"dark\"}}";
    private static final String BRIGHT_SETTINGS = "{\"$schema\":2,\"sheet:org.hkijena.jipipe\":{\"theme\":\"bright\"}}";

    private final List<Path> createdBases = new ArrayList<>();

    private String sessionOverrideProperty;

    @BeforeEach
    void rememberSessionIsolation() {
        // The launcher session listener installs the test profile base as
        // this property; this class overwrites it per test, so remember the
        // session's value and restore it afterwards.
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

    @Test
    void stableBootstrapCarriesTheSnapshotProfileIntoTheXYProfile() throws Exception {
        Path base = withSnapshotProfile();
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.0.0", "stable");

        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));

        Path targetSettings = base.resolve("6.0").resolve("settings.json");
        assertTrue(Files.isRegularFile(targetSettings), "the snapshot settings must be carried into the 6.0 profile");
        assertTrue(Files.readString(targetSettings).contains("dark"));
        // The source profile is never modified
        assertTrue(Files.readString(base.resolve("6.0.0").resolve("settings.json")).contains("dark"));
        // The carry-over is recorded, so it does not run again
        assertTrue(Files.isRegularFile(base.resolve("6.0").resolve(PathUtils.PROFILE_CARRY_OVER_MARKER)));
        assertTrue(Files.readString(base.resolve("6.0").resolve(PathUtils.PROFILE_CARRY_OVER_MARKER))
                .contains("carried-from=6.0.0"));
    }

    @Test
    void volvoxCarriesTheSnapshotProfileIntoTheXYProfileNotTheFullVersionDir() throws Exception {
        Path base = withSnapshotProfile();
        setIdentity(JIPipeApplicationIdentity.DisplayMode.VOLVOX, "6.0.2417", "volvox");

        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));

        assertTrue(Files.readString(base.resolve("6.0").resolve("settings.json")).contains("dark"),
                "the snapshot settings must land in the 6.0 profile that the app actually reads");
        assertFalse(Files.exists(base.resolve("6.0.2417")),
                "the carry-over must not create a full-version directory");
    }

    @Test
    void brokenProfileCreatedByAnEarlierBuildIsRepaired() throws Exception {
        Path base = withSnapshotProfile();
        // What the broken builds left behind: an app-created profile with
        // default settings and first-run directories
        Path broken = base.resolve("6.0");
        Files.createDirectories(broken.resolve("examples"));
        Files.writeString(broken.resolve("settings.json"), BRIGHT_SETTINGS);
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.0.0", "stable");

        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));

        assertTrue(Files.readString(broken.resolve("settings.json")).contains("dark"),
                "the user's snapshot settings must replace the app-written defaults");
        assertTrue(Files.isDirectory(broken.resolve("examples")),
                "existing first-run directories are kept");
    }

    @Test
    void carryOverRunsOnlyOncePerProfile() throws Exception {
        Path base = withSnapshotProfile();
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.0.0", "stable");
        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));

        // The user customizes the settings after the carry-over
        Files.writeString(base.resolve("6.0").resolve("settings.json"), BRIGHT_SETTINGS);

        assertFalse(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT),
                "the carry-over must not run a second time");
        assertTrue(Files.readString(base.resolve("6.0").resolve("settings.json")).contains("bright"),
                "the customized settings must not be overwritten by a second carry-over");
    }

    @Test
    void explicitProfilesOfTheSameLineAreNotCarried() throws Exception {
        Path base = withSnapshotProfile();
        writeProfile(base, "6.0.1000", BRIGHT_SETTINGS);
        setIdentity(JIPipeApplicationIdentity.DisplayMode.VOLVOX, "6.0.2417", "volvox");

        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));

        assertTrue(Files.readString(base.resolve("6.0").resolve("settings.json")).contains("dark"),
                "the z=0 snapshot profile is the carry-over source, not a same-line explicit install");
    }

    @Test
    void launcherProfileOfThePreviousLineWinsTheVersionTie() throws Exception {
        Path base = withSnapshotProfile();
        writeProfile(base, "6.0", BRIGHT_SETTINGS);
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.1.2404", "stable");

        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));

        // "6.0" and "6.0.0" compare as the same version; the launcher-keyed
        // profile of the previous line is the more recently written one
        assertTrue(Files.readString(base.resolve("6.1").resolve("settings.json")).contains("bright"));
    }

    @Test
    void theCarryOverMarkerIsRenewedNotCopied() throws Exception {
        Path base = withSnapshotProfile();
        writeProfile(base, "6.0", BRIGHT_SETTINGS);
        Files.writeString(base.resolve("6.0").resolve(PathUtils.PROFILE_CARRY_OVER_MARKER), "carried-from=5.3.0\n");
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.1.2404", "stable");

        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));

        // The stale marker of the source profile must not claim the new one
        String marker = Files.readString(base.resolve("6.1").resolve(PathUtils.PROFILE_CARRY_OVER_MARKER));
        assertTrue(marker.contains("carried-from=6.0"), "the marker must describe this carry-over, but was: " + marker);
    }

    @Test
    void nonNumericProfileDirectoriesAreIgnored() throws Exception {
        Path base = withSnapshotProfile();
        writeProfile(base, "dev", BRIGHT_SETTINGS);
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.0.0", "stable");

        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));

        assertTrue(Files.readString(base.resolve("6.0").resolve("settings.json")).contains("dark"));
    }

    @Test
    void devBuildsDoNotCarryOverProfiles() throws Exception {
        Path base = withSnapshotProfile();
        setIdentity(JIPipeApplicationIdentity.DisplayMode.DEV, "dev", "dev");

        assertFalse(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT));
        assertFalse(Files.exists(base.resolve("dev").resolve("settings.json")),
                "the dev profile stays isolated from the snapshot profile");
    }

    @Test
    void populatedProfileIsNotOverwrittenByTheLegacyProfile() throws Exception {
        // A 5.x user whose legacy profile was already migrated by an earlier
        // build: the current profile is populated but carries no marker yet.
        // The static 5.x snapshot must not overwrite it.
        Path base = withFreshBase();
        writeProfile(base, "6.0", BRIGHT_SETTINGS);
        Path legacyProfile = Files.createTempDirectory("jipipe-carry-over-legacy-");
        createdBases.add(legacyProfile);
        legacySettingsFixture(legacyProfile);
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.0.0", "stable");

        assertFalse(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT, legacyProfile),
                "a populated profile must not be overwritten by the legacy 5.x profile");
        assertTrue(Files.readString(base.resolve("6.0").resolve("settings.json")).contains("bright"));
        assertTrue(Files.isRegularFile(base.resolve("6.0").resolve(PathUtils.PROFILE_CARRY_OVER_MARKER)),
                "the decision is still recorded");
    }

    @Test
    void legacyProfileIsCarriedIntoAnEmptyProfile() throws Exception {
        Path base = withFreshBase();
        Path legacyProfile = Files.createTempDirectory("jipipe-carry-over-legacy-");
        createdBases.add(legacyProfile);
        legacySettingsFixture(legacyProfile);
        setIdentity(JIPipeApplicationIdentity.DisplayMode.STABLE, "6.0.0", "stable");

        assertTrue(PathUtils.runProfileCarryOver(JIPipeProgressInfo.SILENT, legacyProfile));
        assertTrue(Files.readString(base.resolve("6.0").resolve("settings.json")).contains("dark"));
        assertTrue(Files.readString(base.resolve("6.0").resolve(PathUtils.PROFILE_CARRY_OVER_MARKER))
                .contains("carried-from=legacy"));
    }

    /**
     * Writes a settings.json directly into the given legacy profile
     * directory (the legacy profile is a directory, not a name inside a
     * base).
     */
    private static void legacySettingsFixture(Path legacyProfile) throws IOException {
        Files.writeString(legacyProfile.resolve("settings.json"), DARK_SETTINGS);
    }

    /**
     * Creates a fresh profile base that holds the profile of the 6.0.0
     * snapshot era: a full-version directory that every build wrote into.
     */
    private Path withSnapshotProfile() throws Exception {
        Path base = withFreshBase();
        writeProfile(base, "6.0.0", DARK_SETTINGS);
        return base;
    }

    private static void writeProfile(Path base, String name, String settingsJson) throws IOException {
        Path profile = base.resolve(name);
        Files.createDirectories(profile);
        Files.writeString(profile.resolve("settings.json"), settingsJson);
    }

    private Path withFreshBase() throws Exception {
        Path base = Files.createTempDirectory("jipipe-profile-carry-over-");
        createdBases.add(base);
        System.setProperty("jipipe.override.user.dir.base", base.toAbsolutePath().toString());
        return base;
    }

    private static void setIdentity(JIPipeApplicationIdentity.DisplayMode mode, String version, String channel) {
        Properties properties = new Properties();
        properties.setProperty("build.version", version);
        properties.setProperty("build.channel", channel);
        JIPipeBuildInfo.setForTests(new JIPipeBuildInfo(properties));
        JIPipeApplicationIdentity.setForTests(mode);
    }
}
