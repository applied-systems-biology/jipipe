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

import com.agentclientprotocol.sdk.spec.AcpSchema;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Runs the terminal-type auth method of an agent: the protocol's answer to a
 * login the agent cannot do over the connection. The agent binary is started
 * AGAIN as a separate process (the same command and arguments the launch
 * config uses, plus the method's {@code args} and {@code env}), the user logs
 * in there interactively, and an exit status of zero means the login
 * succeeded. The caller then reconnects (a fresh connection through the
 * {@link AcpConnectionManager#restart}) and initializes again.
 * <p>
 * Engine level (no Swing): stdout and stderr are merged and streamed
 * line by line to the consumer, so a dialog can show the login output. The
 * run is bounded: a process that outlives {@link #TIMEOUT_SECONDS} is killed
 * and the run reports a non-zero exit code.
 * <p>
 * Blocking: call it from a worker thread, never the event dispatch thread.
 */
public final class AcpTerminalLoginRunner {

    /**
     * How long the login process may run before it is killed.
     */
    public static final int TIMEOUT_SECONDS = 300;

    /**
     * The reported exit code when the process was killed at the timeout (or
     * the run was interrupted): never a success.
     */
    public static final int EXIT_CODE_TIMEOUT = -1;

    private AcpTerminalLoginRunner() {
    }

    /**
     * Runs the login process and blocks until it ends (or the timeout kills
     * it). The command is the launch config's command and arguments plus the
     * method's {@code args}; the process environment is the launch config's
     * environment (inheriting this JVM's environment like the launch config
     * says), with the method's {@code env} entries added on top, overriding
     * same-named launch config entries (the protocol's rule).
     *
     * @param config     the agent's launch config (command and arguments)
     * @param method     the terminal-type auth method (args and env)
     * @param outputLine the consumer of the merged stdout/stderr lines; called
     *                   from the reader thread this method spawns, so the
     *                   consumer must be thread-safe and must not block long
     * @return the process exit code, or {@link #EXIT_CODE_TIMEOUT} when the
     *         process was killed at the timeout
     * @throws IllegalArgumentException when the config has no command
     */
    public static int run(AcpLaunchConfig config, AcpSchema.AuthMethodTerminal method, Consumer<String> outputLine) {
        if (config == null) {
            throw new IllegalArgumentException("Config must not be null");
        }
        if (config.getCommand() == null || config.getCommand().isBlank()) {
            throw new IllegalArgumentException("Config must have a command");
        }
        List<String> command = new ArrayList<>();
        command.add(config.getCommand());
        command.addAll(config.getArgs());
        if (method != null && method.args() != null) {
            command.addAll(method.args());
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        // One merged stream: a login banner may print on either stream, and
        // the dialog shows one output pane.
        builder.redirectErrorStream(true);
        if (!config.isInheritEnvironment()) {
            builder.environment().clear();
        }
        builder.environment().putAll(config.getEnv());
        if (method != null && method.env() != null) {
            builder.environment().putAll(method.env());
        }
        Process process;
        try {
            process = builder.start();
        } catch (Exception e) {
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            accept(outputLine, "Cannot start the login process: " + detail);
            return EXIT_CODE_TIMEOUT;
        }
        // The reader runs beside the wait so a chatty login cannot deadlock
        // the run (a full pipe would block the process on write).
        Thread reader = new Thread(() -> readLines(process, outputLine), "ACP terminal login reader");
        reader.setDaemon(true);
        reader.start();
        boolean finished;
        try {
            finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            accept(outputLine, "The login was interrupted");
            return EXIT_CODE_TIMEOUT;
        }
        if (!finished) {
            process.destroyForcibly();
            accept(outputLine, "The login process was ended at the " + TIMEOUT_SECONDS + " seconds bound");
            return EXIT_CODE_TIMEOUT;
        }
        try {
            reader.join(5_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return process.exitValue();
    }

    private static void readLines(Process process, Consumer<String> outputLine) {
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                accept(outputLine, line);
            }
        } catch (Exception e) {
            // The process was killed or the stream broke: the remaining
            // output is uninteresting, the exit code carries the result.
        }
    }

    private static void accept(Consumer<String> consumer, String line) {
        try {
            consumer.accept(line);
        } catch (Exception e) {
            // A broken consumer must not kill the run; the process keeps
            // going and the exit code is still reported.
        }
    }
}
