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
 * {@code <contextDir>/.opencode/skills/<id>/SKILL.md} and sorted by id; the body is
 * everything after the closing {@code ---} line, trimmed; a missing context
 * directory, a missing skills directory, an unknown id, and a malformed
 * frontmatter all fail closed (empty list / empty Optional, never a throw).
 */
class AcpAgentSkillCatalogTest {

    @Test
    void listsProvisionedSkillsAndReadsBodies(@TempDir Path dir) throws IOException {
        writeSkill(dir, "jipipe-pipelines", "jipipe-pipelines", "Build and edit the graph");
        writeSkill(dir, "jipipe-app", "jipipe-app", "Drive the app");
        List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
        assertEquals(List.of("jipipe-app", "jipipe-pipelines"), skills.stream().map(AcpAgentSkill::id).toList());
        assertTrue(AcpAgentSkillCatalog.body(dir, "jipipe-app").orElseThrow().contains("Drive the app"));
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
        writeSkill(dir, "good", "good", "Fine");
        // No frontmatter block at all
        writeRaw(dir, "broken", "no frontmatter here\n");
        // Frontmatter without a name key
        writeRaw(dir, "no-name", "---\ndescription: Missing a name\n---\n\nBody.\n");
        List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
        assertEquals(List.of("good"), skills.stream().map(AcpAgentSkill::id).toList());
        assertTrue(AcpAgentSkillCatalog.body(dir, "broken").isEmpty());
        assertTrue(AcpAgentSkillCatalog.body(dir, "no-name").isEmpty());
    }

    /**
     * Writes a skill in the layout the provisioner (task 6) uses: the id is the
     * directory name under {@code .opencode/skills}, the file carries the YAML
     * frontmatter with single-line {@code name:} and {@code description:} values.
     */
    private static void writeSkill(Path dir, String id, String name, String description) throws IOException {
        writeRaw(dir, id, "---\nname: " + name + "\ndescription: " + description
                + "\n---\n\n# " + name + "\n\n" + description + ".\n");
    }

    private static void writeRaw(Path dir, String id, String content) throws IOException {
        Path skillDir = dir.resolve(".opencode").resolve("skills").resolve(id);
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), content);
    }
}
