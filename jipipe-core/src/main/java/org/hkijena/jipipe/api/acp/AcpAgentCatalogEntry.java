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
import java.util.Map;

/**
 * One agent of the ACP registry catalog.
 * <p>
 * The registry's {@code distribution} object is keyed by kind ({@code npx},
 * {@code uvx}, {@code binary}); this entry keeps them as a map so an agent
 * with several distribution kinds (the registry allows it) loses nothing.
 * Unknown and absent fields are null-tolerant: a field the registry does not
 * fill (e.g. {@code repository}) is simply null.
 *
 * @param id             the registry id (stable; the launch config id is
 *                       {@code acp:agent:<id>})
 * @param name           the display name
 * @param version        the agent's version
 * @param description    the description (may be null)
 * @param repository     the repository URL (may be null)
 * @param iconUrl        the icon URL (may be null)
 * @param distributions  kind ({@code npx}, {@code uvx}, {@code binary}) to
 *                       distribution, in registry order; never null
 */
public record AcpAgentCatalogEntry(String id,
                                   String name,
                                   String version,
                                   String description,
                                   String repository,
                                   String iconUrl,
                                   Map<String, AcpAgentDistribution> distributions) {
    public AcpAgentCatalogEntry {
        distributions = distributions == null ? new LinkedHashMap<>() : Map.copyOf(distributions);
    }

    /**
     * @return the preferred distribution kind of this agent: {@code binary}
     *         when present, else {@code npx}, else {@code uvx}, else the
     *         first declared kind, else null when the agent has no
     *         distribution
     */
    public String distributionKind() {
        if (distributions.containsKey("binary")) {
            return "binary";
        }
        if (distributions.containsKey("npx")) {
            return "npx";
        }
        if (distributions.containsKey("uvx")) {
            return "uvx";
        }
        return distributions.isEmpty() ? null : distributions.keySet().iterator().next();
    }

    /**
     * Whether this entry matches a search query: a blank query (null, empty,
     * or whitespace-only) matches everything; otherwise the query must occur
     * (case-insensitively) in this entry's name - falling back to the id when
     * the name is null - or in its id.
     *
     * @param query the search query, may be null or blank (matches all)
     * @return true when this entry matches the query
     */
    public boolean matchesSearchQuery(String query) {
        if (query == null || query.isBlank()) {
            return true;
        }
        String needle = query.strip().toLowerCase();
        String displayName = name != null ? name : id;
        return displayName.toLowerCase().contains(needle) || id.toLowerCase().contains(needle);
    }

    /**
     * @param kind the distribution kind ({@code npx}, {@code uvx}, {@code binary})
     * @return the distribution of that kind, or null when the agent does not
     *         declare one
     */
    public AcpAgentDistribution distribution(String kind) {
        return distributions.get(kind);
    }
}
