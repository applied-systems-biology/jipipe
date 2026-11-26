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
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.operations.SkillOperations;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cross-task integration gate: the agent context provisioner (the
 * provisioning task) and the skill operations (the MCP layer task) meeting.
 * A project whose workspace base is a temporary directory gets its context
 * provisioned; the {@code list_skills} and {@code load_skill} operations
 * then serve the result through an {@link AutomationContext}. The per-task
 * tests cannot see this seam: SkillOperationsTest writes skills by hand, and
 * the provisioner tests never execute the operations.
 */
public class ProvisionedSkillsServedOverMcpTest {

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

    @Test
    void provisionedSkillsAreServedByListAndLoad(@TempDir Path workDir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDir);
        Path contextDirectory = AcpAgentContextDirectories.contextDirectory(project);
        AcpAgentContextProvisioner.provision(contextDirectory);

        JsonNode listed = new SkillOperations.ListSkills().execute(createContext(project),
                mapper.createObjectNode());
        Set<String> servedIds = new HashSet<>();
        listed.forEach(skill -> servedIds.add(skill.get("id").asText()));
        assertEquals(AcpAgentContextProvisioner.SKILL_IDS.size(), listed.size(),
                "list_skills must serve one entry per provisioned skill");
        assertEquals(new HashSet<>(AcpAgentContextProvisioner.SKILL_IDS), servedIds,
                "list_skills must serve exactly the provisioned skills");

        // One body round-trips exactly: the provisioner wrote the classpath
        // SKILL.md plus the generic convention's discovery line, the catalog
        // parses it back, the operation serves that body (frontmatter
        // stripped, the same parse the catalog applies).
        String roundTripId = "jipipe-scripting";
        JsonNode loaded = new SkillOperations.LoadSkill().execute(createContext(project),
                mapper.createObjectNode().put("id", roundTripId));
        assertEquals(roundTripId, loaded.get("id").asText());
        assertEquals(provisionedBody(roundTripId), loaded.get("body").asText(),
                "the served body must be the provisioned skill body");
    }

    /**
     * The body the single-arg provisioning seam writes: the classpath SKILL.md
     * body (the provisioner appends the convention's discovery line below it)
     * plus the {@code Discovery: } line of the generic convention, trimmed (the
     * same shape the catalog serves).
     */
    private static String provisionedBody(String id) throws IOException {
        return (resourceBody(id)
                + "\nDiscovery: " + AcpAgentConventions.GENERIC.discoveryNote()).strip();
    }

    /**
     * The body of the classpath SKILL.md: everything after the closing
     * {@code ---} line, trimmed (the same shape the catalog serves).
     */
    private static String resourceBody(String id) throws IOException {
        try (InputStream is = ProvisionedSkillsServedOverMcpTest.class.getResourceAsStream(
                "/org/hkijena/jipipe/api/acp/context/skills/" + id + "/SKILL.md")) {
            assertNotNull(is, "missing classpath resource for " + id);
            List<String> lines = new String(is.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            for (int i = 1; i < lines.size(); i++) {
                if (lines.get(i).strip().equals("---")) {
                    return String.join("\n", lines.subList(i + 1, lines.size())).strip();
                }
            }
            throw new IOException(id + ": the shipped SKILL.md has no closing frontmatter marker");
        }
    }
}
