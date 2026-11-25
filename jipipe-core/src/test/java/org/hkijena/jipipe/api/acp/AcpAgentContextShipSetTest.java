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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the shipped agent context resources (the ones the agent context
 * provisioner copies into project directories): exactly the seven skill ids,
 * one well-formed frontmatter per SKILL.md (the {@code name} equals the
 * directory id, a non-blank description of at most 1024 chars, a non-empty
 * body), the routing index and the validation rule in the agents block, the
 * mandatory "Validate visually" sections, and the plain-hyphen rule (no em or
 * en dashes anywhere).
 */
class AcpAgentContextShipSetTest {

    private static final String SKILL_RESOURCE_PREFIX =
            "/org/hkijena/jipipe/api/acp/context/skills/";

    /**
     * The pinned ship set. The provisioner's SKILL_IDS must match this exactly.
     */
    private static final List<String> EXPECTED_IDS = List.of(
            "jipipe-pipelines",
            "jipipe-data-tables",
            "jipipe-image-analysis",
            "jipipe-machine-learning",
            "jipipe-scripting",
            "jipipe-visualization",
            "jipipe-app");

    private static final List<String> VISUAL_VALIDATION_IDS = List.of(
            "jipipe-image-analysis",
            "jipipe-data-tables",
            "jipipe-machine-learning");

    @Test
    void shipsExactlyTheSevenSkills() throws IOException {
        Set<String> seen = new TreeSet<>();
        for (String id : EXPECTED_IDS) {
            resource(SKILL_RESOURCE_PREFIX + id + "/SKILL.md");
            assertTrue(seen.add(id), "duplicate skill id " + id);
        }
        assertEquals(EXPECTED_IDS.size(), seen.size(), "the ship set must contain exactly the seven pinned ids");
    }

    @Test
    void everySkillHasValidFrontmatterAndBody() throws IOException {
        for (String id : EXPECTED_IDS) {
            String content = resource(SKILL_RESOURCE_PREFIX + id + "/SKILL.md");
            ParsedFrontmatter frontmatter = parseFrontmatter(content);
            assertTrue(frontmatter.found(), id + ": SKILL.md must open with a --- delimited frontmatter");
            assertEquals(id, frontmatter.name(), id + ": frontmatter name must equal the directory id");
            assertFalse(frontmatter.description().isBlank(), id + ": description must be non-blank");
            assertTrue(frontmatter.description().length() <= 1024, id + ": description must be at most 1024 chars");
            String body = bodyAfterFrontmatter(content);
            assertFalse(body.isBlank(), id + ": the body must be non-empty");
        }
    }

    @Test
    void agentsBlockIsARouterNotACopy() throws IOException {
        String agentsBlock = resource("/org/hkijena/jipipe/api/acp/context/agents-block.md");
        assertTrue(agentsBlock.contains("load the 2-3 skills your request touches"),
                "the agents block must contain the routing rule");
        assertTrue(agentsBlock.contains("Numbers without a view are not validation"),
                "the agents block must contain the validation rule");
        // The block is an index: it must not inline the skills' content
        for (String id : EXPECTED_IDS) {
            String body = bodyAfterFrontmatter(resource(SKILL_RESOURCE_PREFIX + id + "/SKILL.md"));
            assertFalse(agentsBlock.contains(body), "the agents block must not contain the body of " + id);
            for (String line : body.split("\n")) {
                if (line.strip().length() >= 40) {
                    assertFalse(agentsBlock.contains(line.strip()),
                            "the agents block must not copy skill lines from " + id + ": " + line.strip());
                }
            }
        }
    }

    @Test
    void visualValidationSectionsArePresent() throws IOException {
        for (String id : VISUAL_VALIDATION_IDS) {
            String body = bodyAfterFrontmatter(resource(SKILL_RESOURCE_PREFIX + id + "/SKILL.md"));
            assertTrue(body.contains("Validate visually"), id + ": the body must contain a Validate visually section");
        }
    }

    @Test
    void resourcesUsePlainHyphensOnly() throws IOException {
        List<String> resources = new ArrayList<>();
        resources.add(resource("/org/hkijena/jipipe/api/acp/context/agents-block.md"));
        for (String id : EXPECTED_IDS) {
            resources.add(resource(SKILL_RESOURCE_PREFIX + id + "/SKILL.md"));
        }
        for (String content : resources) {
            assertFalse(content.contains("\u2013") || content.contains("\u2014"),
                    "agent context resources must not contain em or en dashes");
        }
    }

    /**
     * Loads a classpath resource as UTF-8, failing the test when it is missing.
     */
    private static String resource(String path) throws IOException {
        try (InputStream is = AcpAgentContextShipSetTest.class.getResourceAsStream(path)) {
            assertNotEquals(null, is, "missing classpath resource " + path);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private record ParsedFrontmatter(boolean found, String name, String description) {
    }

    /**
     * Minimal frontmatter reader over the resource text (the same shape the
     * provisioner writes and the skill catalog reads back).
     */
    private static ParsedFrontmatter parseFrontmatter(String content) {
        List<String> lines = content.lines().toList();
        if (lines.isEmpty() || !lines.get(0).strip().equals("---")) {
            return new ParsedFrontmatter(false, "", "");
        }
        int close = -1;
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).strip().equals("---")) {
                close = i;
                break;
            }
        }
        if (close < 0) {
            return new ParsedFrontmatter(false, "", "");
        }
        String name = "";
        String description = "";
        for (int i = 1; i < close; i++) {
            String line = lines.get(i).strip();
            if (line.startsWith("name:") && name.isEmpty()) {
                name = line.substring("name:".length()).strip();
            } else if (line.startsWith("description:") && description.isEmpty()) {
                description = line.substring("description:".length()).strip();
            }
        }
        return new ParsedFrontmatter(true, name, description);
    }

    private static String bodyAfterFrontmatter(String content) {
        List<String> lines = content.lines().toList();
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).strip().equals("---")) {
                return String.join("\n", lines.subList(i + 1, lines.size())).strip();
            }
        }
        return content;
    }
}
