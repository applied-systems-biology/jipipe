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
import org.hkijena.jipipe.api.acp.AcpAgentContextProvisioner;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationToolScope;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code initialize_project} and {@code list_supported_agents}
 * operations: provisioning through the same call the ACP session open makes,
 * the managed-block refresh (the instructions-update contract), the per-agent
 * conventions, the unsaved-project guard, the agent registry read-back, the
 * required-agent schema, and the gate decision's initialization exemption.
 */
class ProjectInitializationOperationsTest {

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

    private static JsonNode initialize(JIPipeProject project, String agent) {
        return new ProjectInitializationOperations.InitializeProject()
                .execute(createContext(project), mapper.createObjectNode().put("agent", agent));
    }

    private static List<String> readLines(Path file) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8);
    }

    /**
     * Replaces the managed block content between the markers, keeping the
     * markers and everything outside them (the "stale instructions" state a
     * JIPipe update fixes on the next initialization).
     */
    private static void replaceManagedBlock(Path file, String content) throws IOException {
        List<String> lines = readLines(file);
        int begin = lines.indexOf(AcpAgentContextProvisioner.BEGIN_MARKER);
        int end = lines.indexOf(AcpAgentContextProvisioner.END_MARKER);
        assertTrue(begin >= 0 && end > begin, "the provisioned file must carry the markers");
        lines.subList(begin + 1, end).clear();
        lines.addAll(begin + 1, List.of(content.split("\n", -1)));
        Files.write(file, (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void freshProvisionWritesInstructionFileAndSkills(@TempDir Path workDir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDir);

        JsonNode result = initialize(project, "generic");

        Path agentsMd = workDir.resolve("AGENTS.md");
        assertTrue(Files.exists(agentsMd), "the generic convention writes AGENTS.md");
        String content = Files.readString(agentsMd, StandardCharsets.UTF_8);
        assertTrue(content.contains(AcpAgentContextProvisioner.BEGIN_MARKER));
        assertTrue(content.contains(AcpAgentContextProvisioner.END_MARKER));
        assertTrue(content.contains("## JIPipe project context"), "the managed block is the agents-block content");

        Path skillRoot = workDir.resolve(".agents/skills");
        for (String id : AcpAgentContextProvisioner.SKILL_IDS) {
            assertTrue(Files.exists(skillRoot.resolve(id).resolve("SKILL.md")), id);
        }

        assertEquals("generic", result.get("agent").asText());
        assertTrue(Path.of(result.get("project_directory").asText()).startsWith(workDir.toAbsolutePath()),
                "project_directory must be the work directory");
        assertTrue(Path.of(result.get("instruction_file").asText()).startsWith(workDir.toAbsolutePath()));
        assertTrue(result.get("instruction_file").asText().endsWith("AGENTS.md"));
        assertTrue(Path.of(result.get("skill_root").asText()).startsWith(workDir.toAbsolutePath()));
        List<String> skills = new ArrayList<>();
        result.get("skills").forEach(skill -> skills.add(skill.asText()));
        assertEquals(AcpAgentContextProvisioner.SKILL_IDS, skills);
        assertTrue(result.get("message").asText().contains(workDir.toAbsolutePath().toString()),
                "the message must tell the agent where to work");
    }

    @Test
    void staleManagedBlockIsReplaced(@TempDir Path workDir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDir);
        Files.write(workDir.resolve("AGENTS.md"),
                "USER-NOTE\n".getBytes(StandardCharsets.UTF_8));

        initialize(project, "generic");
        replaceManagedBlock(workDir.resolve("AGENTS.md"), "STALE-CONTENT");
        initialize(project, "generic");

        String content = Files.readString(workDir.resolve("AGENTS.md"), StandardCharsets.UTF_8);
        assertFalse(content.contains("STALE-CONTENT"), "the stale block content must be replaced");
        assertTrue(content.contains("load the 2-3 skills your request touches"),
                "the current agents-block content must be in place");
        assertTrue(content.contains("USER-NOTE"), "user content outside the block survives");
    }

    @Test
    void agentChoosesTheConventions(@TempDir Path workDir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDir);

        JsonNode result = initialize(project, "claude");

        assertTrue(Files.exists(workDir.resolve("CLAUDE.md")), "the claude convention writes CLAUDE.md");
        assertFalse(Files.exists(workDir.resolve("AGENTS.md")), "no other agent's files are written");
        Path skillRoot = workDir.resolve(".claude/skills");
        for (String id : AcpAgentContextProvisioner.SKILL_IDS) {
            assertTrue(Files.exists(skillRoot.resolve(id).resolve("SKILL.md")), id);
        }
        assertEquals("claude", result.get("agent").asText());
        assertTrue(result.get("instruction_file").asText().endsWith("CLAUDE.md"));
    }

    @Test
    void unsavedProjectFailsWithSaveFirstError() {
        JIPipeProject project = new JIPipeProject();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> initialize(project, "generic"));
        assertTrue(e.getMessage().contains("not saved"), "the error must ask to save first: " + e.getMessage());
    }

    @Test
    void noProjectOpenFailsWithOpenFirstError() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> initialize(null, "generic"));
        assertTrue(e.getMessage().contains("No project is open"), "the error must ask to open a project first: "
                + e.getMessage());
    }

    @Test
    void provisioningFailureFailsTheOperation(@TempDir Path workDir) throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase()
                .contains("linux"), "directory write-protection semantics are POSIX-specific");
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDir);
        initialize(project, "generic");
        // Simulate a broken provision (the provisioner swallows I/O failures):
        // remove the managed content and lock the directory.
        Files.delete(workDir.resolve("AGENTS.md"));
        Files.delete(workDir.resolve(".agents/skills/jipipe-app/SKILL.md"));
        File directory = workDir.toFile();
        assertTrue(directory.setWritable(false), "test setup: the directory must be lockable");
        try {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> initialize(project, "generic"));
            assertTrue(e.getMessage().contains("Initialization failed"),
                    "the error must report the failed write: " + e.getMessage());
        } finally {
            directory.setWritable(true);
        }
    }

    @Test
    void listSupportedAgentsIsInstanceGlobal() {
        assertEquals(AutomationToolScope.INSTANCE_GLOBAL,
                new ProjectInitializationOperations.ListSupportedAgents().getToolScope(),
                "the lookup must be callable without a project (the redirect names it)");
        assertEquals(AutomationToolScope.PROJECT_BOUND,
                new ProjectInitializationOperations.InitializeProject().getToolScope(),
                "initialization targets a project");
    }

    @Test
    void listSupportedAgentsReturnsTheRegistry() {
        JsonNode listed = new ProjectInitializationOperations.ListSupportedAgents()
                .execute(createContext(new JIPipeProject()), mapper.createObjectNode());

        assertEquals(6, listed.size());
        Set<String> ids = new HashSet<>();
        listed.forEach(entry -> {
            ids.add(entry.get("id").asText());
            assertFalse(entry.get("name").asText().isBlank(), "display name");
            assertFalse(entry.get("instruction_file").asText().isBlank(), "instruction file");
            assertFalse(entry.get("skill_root").asText().isBlank(), "skill root");
        });
        assertTrue(ids.contains("generic"));
        assertTrue(ids.contains("opencode"));
        for (JsonNode entry : listed) {
            if (entry.get("id").asText().equals("claude")) {
                assertEquals("CLAUDE.md", entry.get("instruction_file").asText());
            }
            if (entry.get("id").asText().equals("generic")) {
                assertEquals(".agents/skills", entry.get("skill_root").asText());
            }
        }
    }

    @Test
    void schemaRequiresAgentWithTheSupportedEnum() {
        JsonNode schema = new ProjectInitializationOperations.InitializeProject().getSchemaSpec().toJsonSchema();
        List<String> required = new ArrayList<>();
        schema.get("required").forEach(entry -> required.add(entry.asText()));
        assertTrue(required.contains("agent"), "the agent parameter is required");
        List<String> enumValues = new ArrayList<>();
        schema.get("properties").get("agent").get("enum").forEach(entry -> enumValues.add(entry.asText()));
        assertEquals(List.of("opencode", "claude", "gemini", "kiro", "windsurf", "generic"), enumValues);

        JsonNode redirect = ProjectInitializationOperations.initializationRequiredResult("My Project");
        assertTrue(redirect.get("initialization_required").asBoolean());
        assertEquals("initialize_project", redirect.get("next").asText());
        assertEquals("My Project", redirect.get("project").asText(), "the redirect must name the project");
        assertTrue(redirect.get("message").asText().contains("My Project"),
                "the message must tell the agent which project is uninitialized");
    }

    @Test
    void gateDecisionExemptsInitializationItself() {
        assertFalse(ProjectInitializationOperations.isInitializationRequired(
                true, AutomationToolScope.PROJECT_BOUND, "initialize_project", "k", Set.of()),
                "the init operation must never be gated");
        assertTrue(ProjectInitializationOperations.isInitializationRequired(
                true, AutomationToolScope.PROJECT_BOUND, "query_graph", "k", Set.of()));
        assertFalse(ProjectInitializationOperations.isInitializationRequired(
                true, AutomationToolScope.PROJECT_BOUND, "query_graph", "k", Set.of("k")),
                "an initialized project passes");
        assertFalse(ProjectInitializationOperations.isInitializationRequired(
                false, AutomationToolScope.PROJECT_BOUND, "query_graph", "k", Set.of()),
                "enforcement off passes");
        assertFalse(ProjectInitializationOperations.isInitializationRequired(
                true, AutomationToolScope.INSTANCE_GLOBAL, "list_supported_agents", "k", Set.of()),
                "registry-global operations are never gated (the redirect names them)");
        assertFalse(ProjectInitializationOperations.isInitializationRequired(
                true, null, "query_graph", "k", Set.of()),
                "an unknown operation is not gated (it fails with its own error)");
    }
}
