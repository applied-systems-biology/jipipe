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
 * the agent-skills survey). A future skill edit that grows a non-portable
 * field or an oversized description fails here instead of degrading every
 * provisioned agent's discovery.
 * <p>
 * The parser is deliberately strict about the writer's own dialect: the
 * provisioner writes single-line, unquoted {@code key: value} pairs, and
 * anything beyond that (duplicate keys, quoted values, block scalars) is
 * rejected instead of being silently misread - the agents parse real YAML,
 * where the same documents mean something else.
 */
class AcpAgentSkillFrontmatterTest {

    /** The largest description the standard's consumers accept. */
    private static final int MAX_DESCRIPTION_LENGTH = 1024;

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
            // The allowlist IS the contract: only the portable fields the
            // standard defines for every agent. Anything else (an agent-only
            // field, a typo'd key) must fail here, not drift in.
            assertEquals(new java.util.LinkedHashSet<>(java.util.List.of("name", "description")),
                    frontmatter.keySet(),
                    "the skill " + id + " carries non-portable frontmatter fields");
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
     * A duplicated frontmatter key is invalid YAML (the agents' parsers
     * reject or silently drop such documents): the guard must refuse it
     * instead of accepting the last value.
     */
    @Test
    void duplicateFrontmatterKeysAreRejected() {
        String skill = "---\nname: jipipe-x\ndescription: one\ndescription: two\n---\n\nbody";
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> frontmatterOf("jipipe-x", skill));
        assertTrue(e.getMessage().contains("description"),
                "the error must name the duplicated key, got: " + e.getMessage());
    }

    /**
     * Quoted values are unwrapped before the checks: a quoted description
     * must not get its quotes miscounted against the length budget, and a
     * quoted name must still match the skill id.
     */
    @Test
    void quotedFrontmatterValuesAreUnwrapped() {
        String skill = "---\nname: \"jipipe-x\"\ndescription: 'Load when the user builds a graph.'\n---\n\nbody";
        Map<String, String> frontmatter = frontmatterOf("jipipe-x", skill);
        assertEquals("jipipe-x", frontmatter.get("name"));
        assertEquals("Load when the user builds a graph.", frontmatter.get("description"));
    }

    /**
     * Block and folded scalars ({@code |}, {@code >}) are multi-line YAML
     * the simple line parser cannot read: they are rejected instead of
     * silently truncating the frontmatter.
     */
    @Test
    void blockScalarsAreRejected() {
        String skill = "---\nname: jipipe-x\ndescription: |\n  multi line\n---\n\nbody";
        assertThrows(IllegalArgumentException.class, () -> frontmatterOf("jipipe-x", skill));
    }

    /**
     * Parses the YAML frontmatter of a SKILL.md document: the block between
     * the first line ({@code ---}) and the next {@code ---} line, one
     * single-line {@code key: value} pair per line (the provisioner's own
     * dialect - the agents' real YAML parsers read more, and this guard
     * refuses what it cannot read exactly).
     */
    private static Map<String, String> frontmatterOf(String id, String skill) {
        String[] lines = skill.split("\n", -1);
        assertTrue(lines.length >= 3 && "---".equals(lines[0].trim()),
                "the skill " + id + " must start with a YAML frontmatter block");
        Map<String, String> fields = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if ("---".equals(line.trim())) {
                return fields;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("the skill " + id + " has a malformed frontmatter line: " + line);
            }
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            // Block and folded scalars are multi-line YAML this line parser
            // cannot read: refuse them instead of silently truncating.
            if (!value.isEmpty() && (value.startsWith("|") || value.startsWith(">"))) {
                throw new IllegalArgumentException("the skill " + id + " uses a block scalar in '" + key
                        + "'; the guard reads single-line values only");
            }
            // Duplicate keys are invalid YAML (agents reject or drop the
            // document): refuse instead of accepting the last value.
            if (fields.put(key, unwrap(value)) != null) {
                throw new IllegalArgumentException("duplicate frontmatter key '" + key + "' in the skill " + id);
            }
        }
        throw new IllegalArgumentException("the skill " + id + " has no frontmatter end marker");
    }

    /**
     * Strips ONE pair of matching surrounding quotes ({@code "} or {@code '})
     * from a frontmatter value, so quoted values are checked by their real
     * content (the agents' YAML parsers unwrap them the same way).
     */
    private static String unwrap(String value) {
        if (value.length() >= 2
                && ((value.startsWith("\"") && value.endsWith("\""))
                || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}
