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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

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

    /**
     * The node ids cited in the skill bodies, asserted against the generated
     * full-registry dump {@code utils/taxonomy-research/registry.json}
     * (a wrong node id in a skill is worse than no hint). When a skill gains
     * a new node id, add it here; the appearance check in
     * {@link #citedNodeIdsExistInTheNodeRegistry()} fails when a listed id is
     * no longer cited anywhere, so the list cannot rot in that direction.
     */
    private static final List<String> CITED_NODE_IDS = List.of(
            // jipipe-pipelines
            "jipipe:compartment-output",
            "path-to-annotation-simple",
            "image-properties-to-annotation",
            "annotate-split-by-annotation",
            "annotation-merge",
            "annotate-data-with-table-values",
            // jipipe-data-tables
            "ij1-roi-statistics",
            "ij3d-measure-roi3d",
            "trackmate-measure-spots",
            "table-remove-columns",
            "table-add-annotation-columns",
            "table-apply-expression-per-row-v2",
            "table-filter-2",
            "table-sort",
            "table-integrate-columns",
            "table-merge-tables",
            "data-to-annotation-table",
            "iji-export-table-v2",
            "iji-export-table-as-xlsx-v2",
            // jipipe-image-analysis
            "import-imagej-bioformats",
            "import-folder-list",
            "folder-list-files",
            "ij1-blur-gaussian2d",
            "ij1-blur-median2d",
            "ij1-contrast-histogram-enhancer",
            "ij1-background-rollingball2d",
            "ij1-contrast-illumination-correction2d",
            "ij1-dimensions-extended-depth-of-focus",
            "ij1-threshold-auto2d",
            "ij1-morph-binary-fillholes2d",
            "ij1-morph-operation2d",
            "ij1-analyze-find-particles2d",
            "ij1-binary-connected-component-labeling-3d",
            "ij1-morph-operation3d",
            "ij3d-labels-to-roi",
            "ij1-labels-to-mask",
            "ij1-colocalization-coloc2",
            "ij1-roi-set-properties",
            "ij1-roi-to-rgb",
            "ij1-color-blend-images",
            "ij1-calibration-copy-physical-dimensions",
            "iji-export-image-v2",
            "ij3d-roi-convert-to-rgb",
            // jipipe-machine-learning
            "import-cellpose-4.x-pretrained-segmentation-model",
            "import-cellpose-3.x-pretrained-segmentation-model",
            "import-cellpose-2.x-pretrained-model",
            "import-cellpose-3.x-pretrained-denoise-model",
            "cellpose-segmentation-inference-4.x",
            "cellpose-segmentation-inference-3.x",
            "cellpose-inference-2.x",
            "cellpose-denoise-inference-3.x",
            "ij1-roi-filter-statistics",
            "ij1-roi-to-mask",
            "ij1-roi-from-mask",
            "import-imagej-imgplus-from-file",
            "import-imagej-roi-from-file",
            "distribute-data",
            "annotate-with-data",
            "cellpose-segmentation-training-4.x",
            "cellpose-segmentation-training-3.x",
            // jipipe-scripting
            "cpython-script-iterating",
            // jipipe-visualization
            "ij3d-roi-change-properties",
            "ij1-set-lut-from-color-map",
            "export-data-by-parameter-v2");

    /**
     * The enumeration below is the whole check: this test walks the pinned ids
     * and loads each resource, so it cannot see an orphan skill directory
     * under {@code context/skills/} that is not in the provisioner's
     * SKILL_IDS. The drift between this list and the provisioner's constant
     * is closed by {@link #provisionerSkillIdsMatchTheShipSet()}: extending
     * one side without the other fails there.
     */
    @Test
    void shipsExactlyTheSevenSkills() throws IOException {
        Set<String> seen = new TreeSet<>();
        for (String id : EXPECTED_IDS) {
            resource(SKILL_RESOURCE_PREFIX + id + "/SKILL.md");
            assertTrue(seen.add(id), "duplicate skill id " + id);
        }
        assertEquals(EXPECTED_IDS.size(), seen.size(), "the ship set must contain exactly the seven pinned ids");
    }

    /**
     * The parity pin: the provisioner's SKILL_IDS and this test's
     * EXPECTED_IDS are two hand-ordered lists that must stay the same list
     * (both orderings are load-bearing, so the comparison is order-sensitive).
     */
    @Test
    void provisionerSkillIdsMatchTheShipSet() {
        assertEquals(EXPECTED_IDS, AcpAgentContextProvisioner.SKILL_IDS,
                "the provisioner's SKILL_IDS must be exactly the pinned ship set, in the same order");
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

    /**
     * Pin of the content facts: every node id the skills cite must exist in
     * the generated full-registry dump. The dump lives at
     * {@code utils/taxonomy-research/registry.json} in the repository root;
     * tests run with the module directory as the working directory, so the
     * repository-root location is reached via the parent path (with a fallback
     * to the repository-root working directory). Node ids are maintained as
     * the curated {@link #CITED_NODE_IDS} list instead of being extracted:
     * the skill prose also contains operation ids, KDB domain ids, and plain
     * dashed words, and an over-broad extraction would be flaky.
     */
    @Test
    void citedNodeIdsExistInTheNodeRegistry() throws IOException {
        Path registry = Paths.get("..", "utils", "taxonomy-research", "registry.json");
        if (!Files.isRegularFile(registry)) {
            registry = Paths.get("utils", "taxonomy-research", "registry.json");
        }
        assertTrue(Files.isRegularFile(registry),
                "the node registry dump must exist at utils/taxonomy-research/registry.json");
        Set<String> registered = new HashSet<>();
        JsonNode nodes = new ObjectMapper().readTree(Files.readAllBytes(registry)).get("nodes");
        for (JsonNode node : nodes) {
            registered.add(node.get("id").asText());
        }
        StringBuilder allSkillBodies = new StringBuilder();
        for (String id : EXPECTED_IDS) {
            allSkillBodies.append(bodyAfterFrontmatter(resource(SKILL_RESOURCE_PREFIX + id + "/SKILL.md")));
        }
        String cited = allSkillBodies.toString();
        for (String id : CITED_NODE_IDS) {
            assertTrue(registered.contains(id), "node id cited in a skill is not in the registry: " + id);
            assertTrue(cited.contains(id), "pinned node id is no longer cited in any skill: " + id);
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
     * The discovery-route pin: every provisioned skill states where its agent
     * finds skills (the convention's own skill root) and the MCP
     * {@code list_skills} fallback, as a final {@code Discovery: } line of the
     * body. The note comes from the convention, so each agent's skills name
     * that agent's own root (claude's skills name .claude/skills, opencode's
     * name .opencode/skills, never the other way around).
     */
    @Test
    void provisionedSkillNamesItsDiscoveryRoute(@TempDir Path dir) throws IOException {
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.CLAUDE);
        for (String id : EXPECTED_IDS) {
            List<String> lines = discoveryLines(dir, AcpAgentConventions.CLAUDE, id);
            assertEquals(1, lines.size(), id + ": exactly one Discovery line in the claude skill");
            assertTrue(lines.get(0).startsWith("Discovery: "),
                    id + ": the discovery line must carry the 'Discovery: ' prefix");
            assertTrue(lines.get(0).contains(AcpAgentConventions.CLAUDE_SKILLS),
                    id + ": the claude skill must name " + AcpAgentConventions.CLAUDE_SKILLS);
            assertTrue(lines.get(0).contains("list_skills"),
                    id + ": the claude skill must name the MCP list_skills fallback");
        }
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.OPENCODE);
        for (String id : EXPECTED_IDS) {
            List<String> lines = discoveryLines(dir, AcpAgentConventions.OPENCODE, id);
            assertEquals(1, lines.size(), id + ": exactly one Discovery line in the opencode skill");
            assertTrue(lines.get(0).contains(AcpAgentConventions.OPENCODE_SKILLS),
                    id + ": the opencode skill must name " + AcpAgentConventions.OPENCODE_SKILLS);
            assertTrue(lines.get(0).contains("list_skills"),
                    id + ": the opencode skill must name the MCP list_skills fallback");
        }
    }

    /**
     * The Review Focus 1 pin: for each convention, the set of files
     * provisioned into a fresh directory equals exactly the convention's
     * instruction file plus {@code <skillRoot>/<id>/SKILL.md} for all seven
     * skill ids - presence and absence, so a convention never leaks another
     * agent's instruction file or skill root (no CLAUDE.md for opencode, no
     * .opencode for claude, gemini, or generic).
     */
    @Test
    void perAgentMatrixWritesExactlyItsOwnFiles() throws IOException {
        for (AcpAgentConventions conventions : List.of(AcpAgentConventions.OPENCODE,
                AcpAgentConventions.CLAUDE, AcpAgentConventions.GEMINI, AcpAgentConventions.GENERIC)) {
            Path dir = Files.createTempDirectory("jipipe-acp-matrix");
            dir.toFile().deleteOnExit();
            AcpAgentContextProvisioner.provision(dir, conventions);
            Set<String> expected = new HashSet<>();
            expected.add(conventions.instructionFile());
            for (String id : EXPECTED_IDS) {
                expected.add(conventions.skillRoot() + "/" + id + "/" + "SKILL.md");
            }
            Set<String> actual = new HashSet<>();
            try (Stream<Path> stream = Files.walk(dir)) {
                for (Path file : stream.filter(Files::isRegularFile).toList()) {
                    actual.add(dir.relativize(file).toString().replace('\\', '/'));
                }
            }
            assertEquals(expected, actual,
                    conventions.instructionFile() + " / " + conventions.skillRoot()
                            + ": the provisioned files must be exactly the convention's own");
        }
    }

    private static List<String> discoveryLines(Path dir, AcpAgentConventions conventions, String id)
            throws IOException {
        String content = Files.readString(
                dir.resolve(conventions.skillRoot()).resolve(id).resolve("SKILL.md"), StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>();
        for (String line : content.lines().toList()) {
            if (line.strip().startsWith("Discovery: ")) {
                lines.add(line);
            }
        }
        return lines;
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
