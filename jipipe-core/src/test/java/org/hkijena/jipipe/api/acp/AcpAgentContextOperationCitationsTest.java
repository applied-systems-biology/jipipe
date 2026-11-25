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

import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The operation-citation gate of the shipped agent context resources: every
 * snake_case operation id the skills or the agents block cite must be a
 * registered automation operation. The final review wave found the drift
 * this test closes: jipipe-scripting cited a {@code query_knowledge}
 * operation the registry never had (it serves {@code search_knowledge} and
 * {@code get_knowledge_entry}), and no test read the citations against the
 * live registry. The extraction is intentionally narrow: full lowercase
 * snake_case tokens only, since the prose's other identifiers are CamelCase
 * or hyphenated.
 */
class AcpAgentContextOperationCitationsTest {

    private static final String SKILL_RESOURCE_PREFIX =
            "/org/hkijena/jipipe/api/acp/context/skills/";

    /**
     * A lowercase snake_case token: the shape every operation id has.
     */
    private static final Pattern OPERATION_TOKEN =
            Pattern.compile("\\b[a-z][a-z0-9]*(?:_[a-z0-9]+)+\\b");

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    @Test
    void citedOperationIdsAreRegistered() throws IOException {
        Set<String> registered = JIPipe.getAutomation().getOperationRegistry().getIds();
        Set<String> cited = new TreeSet<>();
        cited.addAll(tokensOf(resource("/org/hkijena/jipipe/api/acp/context/agents-block.md")));
        for (String id : AcpAgentContextProvisioner.SKILL_IDS) {
            cited.addAll(tokensOf(resource(SKILL_RESOURCE_PREFIX + id + "/SKILL.md")));
        }
        Set<String> unknown = new TreeSet<>(cited);
        unknown.removeAll(registered);
        assertTrue(unknown.isEmpty(),
                "the agent context resources cite operation ids the registry does not have: " + unknown);
    }

    private static Set<String> tokensOf(String content) {
        Set<String> tokens = new HashSet<>();
        Matcher matcher = OPERATION_TOKEN.matcher(content);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    private static String resource(String path) throws IOException {
        try (InputStream is = AcpAgentContextOperationCitationsTest.class.getResourceAsStream(path)) {
            assertNotNull(is, "missing classpath resource " + path);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
