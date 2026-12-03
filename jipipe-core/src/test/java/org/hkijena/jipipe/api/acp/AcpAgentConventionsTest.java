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

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the {@link AcpAgentConventions} table: each launched agent resolves to
 * exactly its own instruction file and skill root (by registry id, bare or
 * with the {@code acp:agent:} prefix, then by command basename), unknown agents
 * and null configs fall back to the generic interop convention, and every
 * convention names the MCP {@code list_skills} fallback in its discovery note.
 */
class AcpAgentConventionsTest {

    private static AcpLaunchConfig config(String id, String command) {
        AcpLaunchConfig config = new AcpLaunchConfig();
        config.setId(id);
        config.setCommand(command);
        return config;
    }

    @Test
    void opencodeGetsAgentsMdAndOpencodeSkills() {
        AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("opencode", "/usr/bin/opencode"));
        assertEquals("AGENTS.md", c.instructionFile());
        assertEquals(".opencode/skills", c.skillRoot());
    }

    @Test
    void claudeGetsClaudeMdAndClaudeSkills() {
        AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("claude-acp", "/x/claude-agent-acp"));
        assertEquals("CLAUDE.md", c.instructionFile());
        assertEquals(".claude/skills", c.skillRoot());
    }

    @Test
    void geminiGetsAgentsMdAndInteropSkills() {
        AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("gemini", "/x/gemini"));
        assertEquals("AGENTS.md", c.instructionFile());
        assertEquals(".agents/skills", c.skillRoot());
    }

    @Test
    void unknownAgentAndNullConfigFallBackToGeneric() {
        assertEquals(AcpAgentConventions.GENERIC, AcpAgentConventions.forLaunchConfig(config("some-agent", "/x/some-agent")));
        assertEquals(AcpAgentConventions.GENERIC, AcpAgentConventions.forLaunchConfig(null));
    }

    @Test
    void debugAgentResolvesToGeneric() {
        // the JIPipe-internal debug agent id: not a registry id, and its launch
        // command is the java executable, so it must land on the generic
        // fallback (durable pin of the static reasoning behind that ruling)
        assertEquals(AcpAgentConventions.GENERIC,
                AcpAgentConventions.forLaunchConfig(config("acp:debug-agent", "/usr/bin/java")));
    }

    @Test
    void commandBasenameResolvesWhenTheIdIsCustom() {
        // an agent the user installed by hand: no registry id, but a recognisable command
        assertEquals(".claude/skills", AcpAgentConventions.forLaunchConfig(config("my-claude", "/opt/claude-agent-acp")).skillRoot());
    }

    @Test
    void prefixedRegistryIdResolvesToTheOpencodeConvention() {
        // the id AcpAgentInstaller gives installed agents: the bare registry id
        // with the acp:agent: prefix
        AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("acp:agent:opencode", "/usr/bin/opencode"));
        assertEquals("AGENTS.md", c.instructionFile());
        assertEquals(".opencode/skills", c.skillRoot());
    }

    @Test
    void everyConventionNamesItsDiscoveryRoute() {
        for (AcpAgentConventions c : List.of(AcpAgentConventions.OPENCODE, AcpAgentConventions.CLAUDE,
                AcpAgentConventions.GEMINI, AcpAgentConventions.KIRO, AcpAgentConventions.WINDSURF,
                AcpAgentConventions.GENERIC)) {
            assertFalse(c.discoveryNote().isBlank());
            assertTrue(c.discoveryNote().contains("list_skills"), "the MCP fallback is always named: " + c);
        }
    }

    @Test
    void codexCursorCopilotGooseAndAmpGetTheInteropConvention() {
        for (String id : new String[]{"codex-acp", "cursor", "github-copilot-cli", "goose", "amp-acp"}) {
            AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config(id, "/usr/bin/" + id));
            assertEquals(AcpAgentConventions.GENERIC, c, id);
        }
    }

    @Test
    void interopAgentsResolveByBasenameWhenTheIdIsCustom() {
        for (String base : new String[]{"codex", "cursor", "goose", "copilot", "amp"}) {
            AcpAgentConventions c = AcpAgentConventions.forLaunchConfig(config("my-agent", "/opt/" + base));
            assertEquals(AcpAgentConventions.GENERIC, c, base);
        }
    }

    @Test
    void kiroGetsItsOwnSkillRoot() {
        assertEquals("AGENTS.md", AcpAgentConventions.forLaunchConfig(config("kiro", "/usr/bin/kiro")).instructionFile());
        assertEquals(".kiro/skills", AcpAgentConventions.forLaunchConfig(config("kiro", "/usr/bin/kiro")).skillRoot());
        assertEquals(".kiro/skills", AcpAgentConventions.forLaunchConfig(config("my-kiro", "/opt/kiro-cli")).skillRoot());
    }

    @Test
    void windsurfGetsItsOwnSkillRoot() {
        assertEquals(".windsurf/skills",
                AcpAgentConventions.forLaunchConfig(config("my-windsurf", "/opt/windsurf")).skillRoot());
    }

    @Test
    void legacyOpencodeRegistryIdResolvesToTheOpencodeConvention() {
        assertEquals(".opencode/skills",
                AcpAgentConventions.forLaunchConfig(config("opencode-v2", "/usr/bin/opencode")).skillRoot());
    }

    @Test
    void supportedAgentsResolveTheirConventions() {
        for (AcpAgentConventions.SupportedAgent agent : AcpAgentConventions.SUPPORTED_AGENTS) {
            assertEquals(agent.conventions(), AcpAgentConventions.forSupportedAgentId(agent.id()),
                    agent.id() + " must resolve its own conventions");
        }
    }

    @Test
    void supportedAgentIdsAreStable() {
        assertEquals(List.of("opencode", "claude", "gemini", "kiro", "windsurf", "generic"),
                AcpAgentConventions.SUPPORTED_AGENTS.stream().map(AcpAgentConventions.SupportedAgent::id).toList());
    }

    @Test
    void unknownSupportedAgentIdFailsWithTheList() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AcpAgentConventions.forSupportedAgentId("does-not-exist"));
        assertTrue(e.getMessage().contains("generic"), "the error must name the supported ids");
    }
}
