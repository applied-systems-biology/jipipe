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

import org.hkijena.jipipe.utils.StringUtils;

/**
 * The application identity: how this JIPipe presents itself in window
 * titles, the splash screen and its profile directory (work item #1372).
 *
 * <p>Versions are plain {@code MAJOR.MINOR.CI_PIPELINE_IID}; there is no
 * channel marker. The channel is conveyed by the display mode and the
 * product name. The default display mode is {@code stable} for a stamped
 * build (so an un-updated launcher keeps working) and {@code dev} for an
 * unstamped build.
 */
public final class JIPipeApplicationIdentity {

    /**
     * The display mode.
     */
    public enum DisplayMode {
        /**
         * Stable channel (the stable launcher passes this). Window title is
         * the plain product name; the profile directory keys on x.y.
         */
        STABLE,
        /**
         * Rolling channel (the volvox launcher passes this). Window title
         * carries x.y; the profile directory keys on x.y.
         */
        VOLVOX,
        /**
         * Explicit version installation. Window title and profile directory
         * carry the full version.
         */
        EXPLICIT,
        /**
         * Developer build without a stamp.
         */
        DEV
    }

    private static volatile JIPipeApplicationIdentity instance;

    private final DisplayMode displayMode;

    private JIPipeApplicationIdentity(DisplayMode displayMode) {
        this.displayMode = displayMode;
    }

    /**
     * Returns the current identity, deriving the default display mode from
     * the build stamp and the {@code jipipe.display.mode} system property
     * (which lets CLI entry points and tests set the mode without running
     * the GUI command).
     *
     * @return the identity
     */
    public static JIPipeApplicationIdentity current() {
        if (instance == null) {
            synchronized (JIPipeApplicationIdentity.class) {
                if (instance == null) {
                    instance = new JIPipeApplicationIdentity(defaultDisplayMode());
                }
            }
        }
        return instance;
    }

    private static DisplayMode defaultDisplayMode() {
        String property = System.getProperty("jipipe.display.mode");
        if (!StringUtils.isNullOrEmpty(property)) {
            return parseMode(property);
        }
        return JIPipeBuildInfo.get().isDev() ? DisplayMode.DEV : DisplayMode.STABLE;
    }

    /**
     * Parses a display mode name; unknown values fail with a descriptive
     * exception.
     *
     * @param value the mode name (case insensitive)
     * @return the mode
     */
    public static DisplayMode parseMode(String value) {
        try {
            return DisplayMode.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Unknown display mode '" + value + "' (allowed: stable, volvox, explicit, dev)", e);
        }
    }

    /**
     * Applies the display mode (from the {@code --display-mode} launch
     * argument). Must be called before the first profile directory access.
     *
     * @param mode the display mode
     */
    public static void apply(DisplayMode mode) {
        synchronized (JIPipeApplicationIdentity.class) {
            instance = new JIPipeApplicationIdentity(mode);
        }
    }

    /**
     * Replaces the identity for tests; production code uses
     * {@link #apply(DisplayMode)}.
     *
     * @param mode the display mode
     */
    public static void setForTests(DisplayMode mode) {
        apply(mode);
    }

    /**
     * Drops the current identity so the next {@link #current()} re-derives
     * the default.
     */
    public static void resetForTests() {
        synchronized (JIPipeApplicationIdentity.class) {
            instance = null;
        }
    }

    /**
     * @return the display mode
     */
    public DisplayMode getDisplayMode() {
        return displayMode;
    }

    /**
     * @return the full version label ({@code dev} for dev builds)
     */
    public String getVersion() {
        return JIPipeBuildInfo.get().getVersion();
    }

    /**
     * @return the x.y part of the version, or {@code dev}
     */
    public String getMajorMinorVersion() {
        String version = getVersion();
        if ("dev".equals(version)) {
            return "dev";
        }
        int firstDot = version.indexOf('.');
        int secondDot = version.indexOf('.', firstDot + 1);
        return secondDot < 0 ? version : version.substring(0, secondDot);
    }

    /**
     * @return the window title per the display mode table
     */
    public String getWindowTitle() {
        return switch (displayMode) {
            case STABLE -> "JIPipe";
            case VOLVOX -> "JIPipe " + getMajorMinorVersion();
            case EXPLICIT -> "JIPipe " + getVersion();
            case DEV -> "JIPipe dev";
        };
    }

    /**
     * @return the splash screen label per the display mode table
     */
    public String getSplashLabel() {
        return switch (displayMode) {
            case STABLE, VOLVOX, EXPLICIT -> "JIPipe " + getVersion();
            case DEV -> "JIPipe dev";
        };
    }

    /**
     * @return the profile directory key: x.y for the launcher modes, the
     * full version for explicit installs, {@code dev} for dev builds
     */
    public String getProfileKey() {
        return switch (displayMode) {
            case STABLE, VOLVOX -> getMajorMinorVersion();
            case EXPLICIT -> getVersion();
            case DEV -> "dev";
        };
    }
}
