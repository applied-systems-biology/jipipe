package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The terminal-login runner gate: the runner launches the agent command with
 * the launch config's command and args PLUS the terminal method's args and
 * env, streams the merged output lines to the consumer, and reports the exit
 * code. The debug agent's terminal-login leg (JIPIPE_DEBUG_AGENT_LOGIN=1)
 * echoes what reached the process and exits 0.
 */
class AcpTerminalLoginRunnerTest {

    @Test
    void runsTheAgentCommandWithMethodArgsAndEnv(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(tempUserDir);
        // The terminal method is built through its JSON binding (the wire
        // shape an initialize answer carries), so no production constructor
        // exists only for tests. Its env switches the debug agent into its
        // terminal-login leg and carries the marker the assertion reads back.
        AcpSchema.AuthMethod method = new ObjectMapper().readValue(
                "{\"type\":\"terminal\",\"id\":\"terminal-login\",\"name\":\"Terminal login\","
                        + "\"description\":\"Sign in from the terminal\","
                        + "\"args\":[\"--login-probe\",\"second probe arg\"],"
                        + "\"env\":{\"JIPIPE_DEBUG_AGENT_LOGIN\":\"1\","
                        + "\"JIPIPE_DEBUG_AGENT_LOGIN_MARK\":\"marker-value\"}}",
                AcpSchema.AuthMethod.class);
        assertInstanceOf(AcpSchema.AuthMethodTerminal.class, method,
                "a method with type terminal reads as the terminal method");
        AcpSchema.AuthMethodTerminal terminal = (AcpSchema.AuthMethodTerminal) method;

        List<String> lines = new CopyOnWriteArrayList<>();
        int exitCode = AcpTerminalLoginRunner.run(config, terminal, lines::add);

        assertEquals(0, exitCode, "the login process exits 0");
        assertTrue(lines.stream().anyMatch(line -> line.contains("login-arg: --login-probe")),
                "the method args reached the process: " + lines);
        assertTrue(lines.stream().anyMatch(line -> line.contains("second probe arg")),
                "an argument with a space travels as one argument: " + lines);
        assertTrue(lines.stream().anyMatch(line -> line.contains("login-env: marker-value")),
                "the method env reached the process: " + lines);
        assertTrue(lines.stream().anyMatch(line -> line.contains("login-ok")),
                "the process signals its success: " + lines);
    }

    /**
     * The stdin-write gate: the runner hands out a {@link LoginProcess}
     * whose {@code writeLine} feeds the login process's stdin while it runs
     * (an interactive login asks for a token, a URL confirmation). The debug
     * agent's login leg with {@code JIPIPE_DEBUG_AGENT_LOGIN_STDIN=1} reads
     * one line from stdin and echoes it back, so the round trip is asserted
     * headlessly with no platform coupling.
     */
    @Test
    void writesALineToTheLoginProcessStdin(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(tempUserDir);
        AcpSchema.AuthMethod method = new ObjectMapper().readValue(
                "{\"type\":\"terminal\",\"id\":\"terminal-login\",\"name\":\"Terminal login\","
                        + "\"description\":\"Sign in from the terminal\","
                        + "\"args\":[],"
                        + "\"env\":{\"JIPIPE_DEBUG_AGENT_LOGIN\":\"1\","
                        + "\"JIPIPE_DEBUG_AGENT_LOGIN_STDIN\":\"1\"}}",
                AcpSchema.AuthMethod.class);
        AcpSchema.AuthMethodTerminal terminal = (AcpSchema.AuthMethodTerminal) method;

        List<String> lines = new CopyOnWriteArrayList<>();
        AcpTerminalLoginRunner.LoginProcess login = AcpTerminalLoginRunner.start(config, terminal, lines::add);
        login.writeLine("paste-token-12345");
        int exitCode = login.waitFor();

        assertEquals(0, exitCode, "the login process exits 0");
        assertFalse(login.endedAtTimeout(), "the login was not killed at the timeout");
        assertTrue(lines.stream().anyMatch(line -> line.contains("login-stdin: paste-token-12345")),
                "the written line (with its newline) reached the process stdin: " + lines);
    }
}
