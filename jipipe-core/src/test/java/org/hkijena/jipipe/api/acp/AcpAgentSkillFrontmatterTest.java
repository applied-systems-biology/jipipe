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

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the shipped SKILL.md files to the SKILL.md standard the agents rely
 * on: only the portable frontmatter fields (name, description), the name
 * matching the skill id, and a description that stays inside the
 * 1024-character budget agents cap their skill catalogs with (trigger style;
 * the agent-skills survey). A future skill edit that grows an agent-only
 * field or an oversized description fails here instead of degrading every
 * provisioned agent's discovery.
 */
class AcpAgentSkillFrontmatterTest {

    /** The largest description the standard's consumers accept. */
    private static final int MAX_DESCRIPTION_LENGTH = 1024;

    /** Frontmatter fields that are agent-specific and must not ship in the shared set. */
    private static final java.util.List<String> AGENT_ONLY_FIELDS =
            java.util.List.of("allowed-tools", "paths", "user-invocable", "metadata");

    @Test
    void everyShippedSkillFollowsTheStandard() throws IOException {
        assertFalse(AcpAgentContextProvisioner.SKILL_IDS.isEmpty(), "the ship set must not be empty");
        for (String id : AcpAgentContextProvisioner.SKILL_IDS) {
            String resource = AcpAgentContextProvisioner.SKILL_RESOURCE_PREFIX + id + "/SKILL.md";
            String skill;
            try (InputStream stream = getClass().getResourceAsStream(resource)) {
                assertNotNull(stream, "the shipped skill " + id + " must exist at " + resource);
                skill = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            Map<String, String> frontmatter = frontmatterOf(id, skill);
            for (String field : AGENT_ONLY_FIELDS) {
                assertFalse(frontmatter.containsKey(field),
                        "the skill " + id + " carries the agent-only frontmatter field '" + field + "'");
            }
            assertEquals(id, frontmatter.get("name"),
                    "the skill " + id + " must declare its own id as its name");
            String description = frontmatter.get("description");
            assertNotNull(description, "the skill " + id + " must carry a description");
            assertFalse(description.isBlank(), "the skill " + id + " must not carry a blank description");
            assertTrue(description.length() <= MAX_DESCRIPTION_LENGTH,
                    "the description of " + id + " is " + description.length()
                            + " characters; the standard's budget is " + MAX_DESCRIPTION_LENGTH);
        }
    }

    /**
     * Parses the YAML frontmatter of a SKILL.md document: the block between
     * the first line ({@code ---}) and the next {@code ---} line, one
     * {@code key: value} pair per line.
     */
    private static Map<String, String> frontmatterOf(String id, String skill) {
        String[] lines = skill.split("\n", -1);
        assertTrue(lines.length >= 3 && "---".equals(lines[0].trim()),
                "the skill " + id + " must start with a YAML frontmatter block");
        Map<String, String> fields = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            if ("---".equals(lines[i].trim())) {
                return fields;
            }
            int colon = lines[i].indexOf(':');
            assertTrue(colon > 0, "the skill " + id + " has a malformed frontmatter line: " + lines[i]);
            fields.put(lines[i].substring(0, colon).trim(), lines[i].substring(colon + 1).trim());
        }
        return fail("the skill " + id + " has no frontmatter end marker");
    }
}
