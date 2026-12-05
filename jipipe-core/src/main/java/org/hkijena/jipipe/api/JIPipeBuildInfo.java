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

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * The build stamp of this JIPipe build (work item #1372).
 *
 * <p>The stamp is generated at build time by Maven resource filtering from
 * {@code -Djipipe.build.version} and {@code -Djipipe.build.channel} into
 * {@code org/hkijena/jipipe/build-info.properties}. A build without a stamp
 * (a plain developer build) reports the {@code dev} version and channel.
 * The patch component of a stamped version is the publishing pipeline's
 * {@code CI_PIPELINE_IID}; it is never committed to a POM.
 */
public final class JIPipeBuildInfo {

    /**
     * The resource the Maven build filters the stamp into.
     */
    public static final String RESOURCE_PATH = "/org/hkijena/jipipe/build-info.properties";

    private static volatile JIPipeBuildInfo instance;

    private final String version;
    private final String channel;

    /**
     * Creates a build info from explicit properties. Missing or empty values
     * mean {@code dev}.
     *
     * @param properties the properties ({@code build.version}, {@code build.channel})
     */
    public JIPipeBuildInfo(Properties properties) {
        String version = properties.getProperty("build.version");
        String channel = properties.getProperty("build.channel");
        this.version = (version == null || version.isBlank()) ? "dev" : version.trim();
        this.channel = (channel == null || channel.isBlank()) ? "dev" : channel.trim();
    }

    /**
     * Loads the build stamp from the filtered classpath resource. A missing
     * resource means a build without a stamp ({@code dev}).
     *
     * @return the build info
     */
    public static JIPipeBuildInfo loadFromResources() {
        Properties properties = new Properties();
        try (InputStream stream = JIPipeBuildInfo.class.getResourceAsStream(RESOURCE_PATH)) {
            if (stream != null) {
                properties.load(stream);
            }
        } catch (IOException e) {
            // a broken resource means no stamp; stay with dev
        }
        return new JIPipeBuildInfo(properties);
    }

    /**
     * Returns the build info of the current process, loading it from the
     * classpath on first access.
     *
     * @return the build info
     */
    public static JIPipeBuildInfo get() {
        if (instance == null) {
            synchronized (JIPipeBuildInfo.class) {
                if (instance == null) {
                    instance = loadFromResources();
                }
            }
        }
        return instance;
    }

    /**
     * Replaces the process-wide build info. Intended for tests; production
     * code never calls this.
     *
     * @param info the new build info or null to reload from resources
     */
    public static void setForTests(JIPipeBuildInfo info) {
        synchronized (JIPipeBuildInfo.class) {
            instance = info;
        }
    }

    /**
     * @return the stamped version, or {@code dev}
     */
    public String getVersion() {
        return version;
    }

    /**
     * @return the stamped channel ({@code stable} or {@code volvox}), or {@code dev}
     */
    public String getChannel() {
        return channel;
    }

    /**
     * @return true if this build carries no real stamp
     */
    public boolean isDev() {
        return "dev".equals(version) || "dev".equals(channel);
    }
}
