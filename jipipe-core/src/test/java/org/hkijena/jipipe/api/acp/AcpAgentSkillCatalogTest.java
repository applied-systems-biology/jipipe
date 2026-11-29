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

import org.hkijena.jipipe.api.acp.AcpAgentSkillCatalog.AcpAgentSkill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the {@link AcpAgentSkillCatalog} contracts: skills are discovered from
 * the union of the convention roots ({@code <contextDir>/.opencode/skills},
 * {@code <contextDir>/.claude/skills}, {@code <contextDir>/.agents/skills}),
 * sorted by id, with id collisions resolved to the first root; the body is
 * everything after the closing {@code ---} line, trimmed; a missing context
 * directory, a missing skills directory, an unknown id, a path-traversal id,
 * and a malformed frontmatter all fail closed (empty list / empty Optional,
 * never a throw).
 */
class AcpAgentSkillCatalogTest {

    @Test
    void listsProvisionedSkillsAndReadsBodies(@TempDir Path dir) throws IOException {
        writeSkill(dir, AcpAgentConventions.OPENCODE_SKILLS, "jipipe-pipelines", "jipipe-pipelines", "Build and edit the graph");
        writeSkill(dir, AcpAgentConventions.OPENCODE_SKILLS, "jipipe-app", "jipipe-app", "Drive the app");
        List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
        assertEquals(List.of("jipipe-app", "jipipe-pipelines"), skills.stream().map(AcpAgentSkill::id).toList());
        assertTrue(AcpAgentSkillCatalog.body(dir, "jipipe-app").orElseThrow().contains("Drive the app"));
    }

    /**
     * Every convention root the provisioner writes must also be a root the
     * MCP catalog reads back: the skills' discovery note names
     * {@code list_skills} as the fallback route, so a root the catalog does
     * not read would leave that agent with an empty catalog exactly when
     * native discovery fails (the Kiro/Windsurf regression).
     */
    @Test
    void everyConventionRootIsReadableByTheMcpCatalog(@TempDir Path dir) throws IOException {
        List<AcpAgentConventions> conventions = List.of(AcpAgentConventions.OPENCODE, AcpAgentConventions.CLAUDE,
                AcpAgentConventions.GEMINI, AcpAgentConventions.KIRO, AcpAgentConventions.WINDSURF,
                AcpAgentConventions.GENERIC);
        for (AcpAgentConventions convention : conventions) {
            // One isolated context dir per convention: a shared dir would let
            // an earlier iteration's roots satisfy the later assertions.
            Path context = dir.resolve("ctx-" + convention.skillRoot().replace('/', '-'));
            AcpAgentContextProvisioner.provision(context, convention);
            List<String> listed = AcpAgentSkillCatalog.list(context).stream().map(AcpAgentSkill::id).toList();
            assertEquals(AcpAgentContextProvisioner.SKILL_IDS.stream().sorted().toList(), listed,
                    "the MCP catalog must read back the root of the " + convention.skillRoot() + " convention");
        }
    }

    @Test
    void unknownIdAndMissingDirectoryFailClosed(@TempDir Path dir) {
        assertTrue(AcpAgentSkillCatalog.list(dir).isEmpty());
        assertTrue(AcpAgentSkillCatalog.body(dir, "nope").isEmpty());
        // Path traversal is not a skill id: it must resolve inside the skills root
        assertTrue(AcpAgentSkillCatalog.body(dir, "../escape").isEmpty());
        // A Windows drive-relative id must not leave the skills root either.
        // On Linux this is a literal (nonexistent) in-root directory name, so the
        // assertion pins absence here; on Windows the containment check rejects
        // the id before any I/O.
        assertTrue(AcpAgentSkillCatalog.body(dir, "C:Users").isEmpty());
    }

    @Test
    void malformedFrontmatterIsSkipped(@TempDir Path dir) throws IOException {
        writeSkill(dir, AcpAgentConventions.OPENCODE_SKILLS, "good", "good", "Fine");
        // No frontmatter block at all
        writeRaw(dir, AcpAgentConventions.OPENCODE_SKILLS, "broken", "no frontmatter here\n");
        // Frontmatter without a name key
        writeRaw(dir, AcpAgentConventions.OPENCODE_SKILLS, "no-name", "---\ndescription: Missing a name\n---\n\nBody.\n");
        List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
        assertEquals(List.of("good"), skills.stream().map(AcpAgentSkill::id).toList());
        assertTrue(AcpAgentSkillCatalog.body(dir, "broken").isEmpty());
        assertTrue(AcpAgentSkillCatalog.body(dir, "no-name").isEmpty());
    }

    @Test
    void readsSkillsFromEveryConventionRoot(@TempDir Path dir) throws IOException {
        writeSkill(dir, AcpAgentConventions.OPENCODE_SKILLS, "opencode-only", "opencode-only", "Only in the opencode root");
        writeSkill(dir, AcpAgentConventions.CLAUDE_SKILLS, "claude-only", "claude-only", "Only in the claude root");
        writeSkill(dir, AcpAgentConventions.AGENTS_SKILLS, "agents-only", "agents-only", "Only in the agents root");
        // A malformed skill in the claude root must not hide the valid skills
        writeRaw(dir, AcpAgentConventions.CLAUDE_SKILLS, "broken-claude", "no frontmatter here\n");

        List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
        assertEquals(List.of("agents-only", "claude-only", "opencode-only"),
                skills.stream().map(AcpAgentSkill::id).toList());
        assertTrue(AcpAgentSkillCatalog.body(dir, "opencode-only").orElseThrow()
                .contains("Only in the opencode root"));
        assertTrue(AcpAgentSkillCatalog.body(dir, "claude-only").orElseThrow()
                .contains("Only in the claude root"));
        assertTrue(AcpAgentSkillCatalog.body(dir, "agents-only").orElseThrow()
                .contains("Only in the agents root"));
    }

    @Test
    void duplicatesAcrossRootsResolveToTheFirstRoot(@TempDir Path dir) throws IOException {
        writeSkill(dir, AcpAgentConventions.OPENCODE_SKILLS, "shared", "shared", "From the opencode root");
        writeSkill(dir, AcpAgentConventions.CLAUDE_SKILLS, "shared", "shared", "From the claude root");
        writeSkill(dir, AcpAgentConventions.AGENTS_SKILLS, "shared", "shared", "From the agents root");

        List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
        assertEquals(List.of("shared"), skills.stream().map(AcpAgentSkill::id).toList());
        assertEquals("From the opencode root", skills.get(0).description());
        // The body is resolved through the same first-root-wins rule
        assertTrue(AcpAgentSkillCatalog.body(dir, "shared").orElseThrow()
                .contains("From the opencode root"));
    }

    @Test
    void malformedEarlierRootFallsThroughToTheWellFormedLaterRoot(@TempDir Path dir) throws IOException {
        // The opencode root (first in ALL_SKILL_ROOTS order) holds a MALFORMED
        // shadowed skill: a multi-line name: value the single-line parser must
        // reject (the value's first line is blank, the rest is a continuation
        // line the parser never reads).
        writeRaw(dir, AcpAgentConventions.OPENCODE_SKILLS, "shadowed",
                "---\nname:\nShadowed\ndescription: Malformed in the opencode root\n---\n\n"
                        + "Body from the malformed opencode root.\n");
        // The claude root (second) holds a well-formed shadowed skill.
        writeSkill(dir, AcpAgentConventions.CLAUDE_SKILLS, "shadowed", "shadowed",
                "Well-formed in the claude root");

        // list() advertises exactly one shadowed entry, from the well-formed
        // claude root: its name and description, not the malformed opencode one.
        List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
        assertEquals(List.of("shadowed"), skills.stream().map(AcpAgentSkill::id).toList());
        assertEquals("shadowed", skills.get(0).name());
        assertEquals("Well-formed in the claude root", skills.get(0).description());
        // body() resolves through the SAME first-well-formed-root rule: the
        // claude root's body is served, never the malformed opencode one.
        // This is the list/body agreement the load_skill route serves.
        String body = AcpAgentSkillCatalog.body(dir, "shadowed").orElseThrow();
        assertTrue(body.contains("Well-formed in the claude root"),
                "the body must come from the well-formed claude root");
        assertTrue(!body.contains("Body from the malformed opencode root"),
                "the body must not come from the malformed opencode root");
    }

    @Test
    void pathTraversalIsRefusedInEveryRoot(@TempDir Path dir) throws IOException {
        writeSkill(dir, AcpAgentConventions.OPENCODE_SKILLS, "safe", "safe", "Safe");
        // Directories where "../escape" would land from each skills root,
        // each carrying a well-formed skill that must stay out of reach
        for (String root : AcpAgentConventions.ALL_SKILL_ROOTS) {
            Files.createDirectories(dir.resolve(root));
            Path escape = dir.resolve(root).resolve("..").resolve("escape");
            Files.createDirectories(escape);
            Files.writeString(escape.resolve("SKILL.md"),
                    "---\nname: escape\ndescription: Out\n---\n\nEscaped.\n");
        }

        assertEquals(List.of("safe"), AcpAgentSkillCatalog.list(dir).stream().map(AcpAgentSkill::id).toList());
        assertTrue(AcpAgentSkillCatalog.body(dir, "../escape").isEmpty());
    }

    /**
     * Writes a skill in the layout the provisioner uses: the id is the
     * directory name under the given root, the file carries the YAML
     * frontmatter with single-line {@code name:} and {@code description:} values.
     */
    private static void writeSkill(Path dir, String root, String id, String name, String description) throws IOException {
        writeRaw(dir, root, id, "---\nname: " + name + "\ndescription: " + description
                + "\n---\n\n# " + name + "\n\n" + description + ".\n");
    }

    private static void writeRaw(Path dir, String root, String id, String content) throws IOException {
        Path skillDir = dir.resolve(root).resolve(id);
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), content);
    }
}
