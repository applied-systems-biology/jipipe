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

package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.acp.AcpAgentContextDirectories;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the skill discovery operations against a project whose agent skills
 * are provisioned under the ACP context directory (the project's workspace
 * base directory, the agent cwd) - a different tree than the work directory
 * root. An implementation that reads the work directory finds nothing, so the
 * tests pin the shared context-directory resolution.
 */
public class SkillOperationsTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
    }

    /**
     * Writes a skill in the provisioning layout, under the given context
     * directory (as the Task 6 provisioner does).
     */
    private static void writeSkill(Path contextDir, String id, String name, String description) throws IOException {
        Path skillDir = contextDir.resolve(".opencode").resolve("skills").resolve(id);
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), "---\nname: " + name
                + "\ndescription: " + description + "\n---\n\n# " + name + "\n\n" + description + ".\n");
    }

    @Test
    void listSkillsReadsTheAgentContextDirectory(@TempDir Path workDir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDir);
        Path contextDirectory = AcpAgentContextDirectories.contextDirectory(project);
        assertTrue(contextDirectory.equals(workDir),
                "the context directory must be the project folder (the work directory), "
                        + "never the JIPX workspace folder");
        writeSkill(contextDirectory, "ws-skill", "ws-skill", "Found via the context directory");

        JsonNode result = new SkillOperations.ListSkills().execute(createContext(project), mapper.createObjectNode());

        assertEquals(1, result.size());
        assertEquals("ws-skill", result.get(0).get("id").asText());
        assertEquals("ws-skill", result.get(0).get("name").asText());
        assertEquals("Found via the context directory", result.get(0).get("description").asText());
    }

    @Test
    void loadSkillReturnsBodyAndRefusesUnknownIds(@TempDir Path workDir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDir);
        Path contextDirectory = AcpAgentContextDirectories.contextDirectory(project);
        writeSkill(contextDirectory, "ws-skill", "ws-skill", "Found via the context directory");

        JsonNode result = new SkillOperations.LoadSkill().execute(createContext(project),
                mapper.createObjectNode().put("id", "ws-skill"));
        assertEquals("ws-skill", result.get("id").asText());
        assertTrue(result.get("body").asText().contains("Found via the context directory"));

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> new SkillOperations.LoadSkill().execute(createContext(project),
                        mapper.createObjectNode().put("id", "nope")));
        assertTrue(exception.getMessage().contains("ws-skill"),
                "the unknown-id error must name the available ids: " + exception.getMessage());
    }
}
