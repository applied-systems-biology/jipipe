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

package org.hkijena.jipipe.api.acp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One way to obtain an agent from the catalog. The registry expresses a
 * distribution per kind (an {@code npx} or {@code uvx} package, or a
 * {@code binary} download per platform); this record carries all three as
 * optional fields so a single type covers every agent.
 * <ul>
 * <li>{@link #kind} is {@code "npx"}, {@code "uvx"}, or {@code "binary"}.</li>
 * <li>For {@code npx}/{@code uvx}: {@link #packageName} (e.g.
 *     {@code agoragentic-mcp@1.3.0}) and {@link #args} (e.g. {@code --acp});
 *     {@link #env} carries optional environment variables (uvx only).</li>
 * <li>For {@code binary}: {@link #platforms} maps a platform key
 *     (e.g. {@code linux-x86_64}) to its {@link AcpAgentBinary};
 *     {@link #packageName}/{@link #args}/{@link #env} are empty.</li>
 * </ul>
 * Null collection fields are normalized to empty in the compact constructor.
 */
public record AcpAgentDistribution(String kind,
                                   String packageName,
                                   List<String> args,
                                   Map<String, String> env,
                                   Map<String, AcpAgentBinary> platforms) {
    public AcpAgentDistribution {
        args = args == null ? List.of() : List.copyOf(args);
        env = env == null ? null : Map.copyOf(env);
        platforms = platforms == null ? new LinkedHashMap<>() : Map.copyOf(platforms);
    }

    /**
     * @return whether this is a package-based distribution (npx or uvx)
     */
    public boolean isPackage() {
        return "npx".equals(kind) || "uvx".equals(kind);
    }

    /**
     * @return whether this is a per-platform binary distribution
     */
    public boolean isBinary() {
        return "binary".equals(kind);
    }
}
