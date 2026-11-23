package org.hkijena.jipipe.api.acp;

import org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AcpMcpPromptGeneratorTest {
    @Test
    void httpPromptContainsEndpointAndToken() {
        String p = AcpMcpPromptGenerator.http("http://127.0.0.1:8781/mcp", "secret");
        assertTrue(p.contains("http://127.0.0.1:8781/mcp"));
        assertTrue(p.contains("secret"));
        assertTrue(p.contains("Authorization"));
    }

    @Test
    void launchJsonRequestNamesTheAgent() {
        assertTrue(AcpMcpPromptGenerator.acpLaunchJson("OpenCode v2").contains("OpenCode v2"));
    }

    @Test
    void httpPromptOmitsAuthorizationWithoutToken() {
        String p = AcpMcpPromptGenerator.http("http://127.0.0.1:8781/mcp", null);
        assertTrue(p.contains("http://127.0.0.1:8781/mcp"));
        assertFalse(p.contains("Authorization"));
        // The blank token is treated the same as null: no auth sentence.
        String blank = AcpMcpPromptGenerator.http("http://127.0.0.1:8781/mcp", "   ");
        assertFalse(blank.contains("Authorization"));
    }

    @Test
    void stdioPromptCarriesCommandArrayAndTokenFileButNotTheToken() {
        List<String> command = List.of(
                "/opt/java/bin/java", "-cp", "/lib/a.jar:/lib/b.jar",
                "org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain",
                "--url", "http://127.0.0.1:8781/mcp");
        String p = AcpMcpPromptGenerator.stdio(command, "/home/user/.jipipe/mcp/token");
        // Every element of the launch command array is present...
        for (String element : command) {
            assertTrue(p.contains(element), "missing command element: " + element);
        }
        // ...and the command is presented as a JSON array of the form
        // {"command": ..., "args": [...]} (config files take arrays).
        assertTrue(p.contains("\"command\""));
        assertTrue(p.contains("\"args\""));
        // ...while the token is referenced by its FILE: the presented command
        // array itself carries --token-file <path> (the agent runs the command
        // exactly as shown), and the raw token never appears in the prompt.
        assertTrue(p.contains("--token-file"));
        assertTrue(p.contains("/home/user/.jipipe/mcp/token"));
        // The presented array ends with the token-file argument pair: the
        // command element before the path is the flag.
        int flagIndex = p.indexOf("--token-file");
        int pathIndex = p.indexOf("/home/user/.jipipe/mcp/token");
        assertTrue(flagIndex >= 0 && pathIndex > flagIndex,
                "expected --token-file before its path, got " + flagIndex + " / " + pathIndex);
    }

    @Test
    void stdioPromptOmitsTokenFileSentenceWhenNull() {
        List<String> command = List.of(
                "java", "-cp", "a.jar",
                "org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain",
                "--url", "http://127.0.0.1:8781/mcp");
        String p = AcpMcpPromptGenerator.stdio(command, null);
        assertTrue(p.contains("org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain"));
        assertFalse(p.contains("token-file"));
    }

    @Test
    void combinedPromptNamesBothTransportsAndLetsTheAgentChoose() {
        List<String> command = List.of("java", "-jar", "proxy.jar", "--url", "http://127.0.0.1:8781/mcp");
        String p = AcpMcpPromptGenerator.combined("http://127.0.0.1:8781/mcp", command, "secret", "/home/user/.jipipe/mcp/token");
        // Both options present, HTTP preferred (named first), agent chooses.
        assertTrue(p.contains("streamable HTTP"));
        assertTrue(p.contains("http://127.0.0.1:8781/mcp"));
        assertTrue(p.contains("Authorization: Bearer secret"));
        assertTrue(p.contains("stdio"));
        assertTrue(p.contains("--token-file"));
        assertTrue(p.contains("/home/user/.jipipe/mcp/token"));
        assertTrue(p.contains("list_operations"));
        assertTrue(p.toLowerCase().contains("choose") || p.toLowerCase().contains("pick"),
                "the prompt tells the agent to pick a transport: " + p);
        assertTrue(p.indexOf("streamable HTTP") < p.indexOf("stdio child process"),
                "HTTP is the preferred (first) option");
    }

    @Test
    void combinedPromptOmitsAbsentSecrets() {
        List<String> command = List.of("java", "-jar", "proxy.jar");
        String p = AcpMcpPromptGenerator.combined("http://127.0.0.1:8781/mcp", command, "  ", null);
        assertFalse(p.contains("Bearer"));
        assertFalse(p.contains("--token-file"));
    }

    /**
     * The copyable launch command (ruling 3) is self-contained: the java
     * binary of the running JVM, a curated classpath, the proxy main class,
     * and the endpoint. The huge classpath must not leak into the prompt as
     * shell text, so the builder is the single source for both the prompt's
     * command array and any spawn.
     */
    @Test
    void buildLaunchCommandIsSelfContained() {
        List<String> command = MCPStdioProxyMain.buildLaunchCommand("http://127.0.0.1:8781/mcp");
        String javaHome = System.getProperty("java.home");
        assertEquals(javaHome + java.io.File.separator + "bin" + java.io.File.separator + "java",
                command.get(0));
        assertTrue(command.contains("-cp"));
        int cpIndex = command.indexOf("-cp");
        assertTrue(cpIndex + 1 < command.size());
        assertFalse(command.get(cpIndex + 1).isBlank());
        assertTrue(command.contains("org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain"));
        assertTrue(command.contains("--url"));
        int urlIndex = command.indexOf("--url");
        assertEquals("http://127.0.0.1:8781/mcp", command.get(urlIndex + 1));
    }
}
