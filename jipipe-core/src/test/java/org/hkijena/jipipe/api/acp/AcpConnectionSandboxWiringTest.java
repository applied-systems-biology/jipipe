package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import com.agentclientprotocol.sdk.error.AcpProtocolException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wires the {@link AcpFileSystemSandbox} into the {@link AcpConnection} file
 * system handlers, tested on a connection that is never initialized: the
 * package-private {@code readTextFile}/{@code writeTextFile} decision methods
 * are exercised directly, so no live agent process is needed. A connection
 * built from a missing-executable launch config stays in the NEW state, which
 * is exactly what these tests need (the fs decision logic does not touch the
 * SDK client).
 * <p>
 * Decision flow, as the handlers see it: a missing guard or a guard that
 * rejects the path is answered -32602 by the guard (the {@code AcpConnection}
 * answers it as an invalid-params error); a guard that passes but has no
 * sandbox behind it is answered with a {@link SandboxViolationException}
 * (also -32602 when the handler maps it).
 */
class AcpConnectionSandboxWiringTest {

    /** Builds a never-initialized connection (missing executable keeps it NEW). */
    private static AcpConnection newUninitializedConnection() {
        AcpLaunchConfig cfg = AcpLaunchConfig.opencode("/nonexistent/acp-agent-bin --acp");
        cfg.setId("test:uninitialized");
        return new AcpConnection("test:uninitialized", AcpTransportFactory.create(cfg));
    }

    private static AcpProtocolException assertInvalidParams(Executable action) {
        AcpProtocolException e = assertThrows(AcpProtocolException.class, action);
        assertEquals(AcpErrorCodes.INVALID_PARAMS, e.getCode());
        return e;
    }

    @Test
    void noSandboxIsFailClosed(@TempDir Path root) {
        AcpConnection c = newUninitializedConnection();
        // Nothing registered for the session: the guard is absent, so -32602.
        assertInvalidParams(() -> c.readTextFile("s1", root.resolve("a.txt").toString(), null, null));
    }

    @Test
    void sandboxAllowsFilesInsideTheRoot(@TempDir Path root) throws Exception {
        AcpConnection c = newUninitializedConnection();
        Files.writeString(root.resolve("a.txt"), "line1\nline2\nline3");
        c.registerSessionSandbox("s1", new AcpFileSystemSandbox(root, List.of()));
        assertEquals("line2\n", c.readTextFile("s1", root.resolve("a.txt").toString(), 2, 1));
    }

    @Test
    void sandboxRejectsEscapingPaths(@TempDir Path root, @TempDir Path outside) throws Exception {
        AcpConnection c = newUninitializedConnection();
        c.registerSessionSandbox("s1", new AcpFileSystemSandbox(root, List.of()));
        Path secret = outside.resolve("secret.txt");
        Files.writeString(secret, "secret");
        // The guard is sandbox::isAllowed, so the escaping path is rejected there: -32602.
        assertInvalidParams(() -> c.readTextFile("s1", secret.toString(), null, null));
    }

    @Test
    void sandboxAllowsWritesInsideTheRoot(@TempDir Path root) throws Exception {
        AcpConnection c = newUninitializedConnection();
        c.registerSessionSandbox("s1", new AcpFileSystemSandbox(root, List.of()));
        Path file = root.resolve("out.txt");
        c.writeTextFile("s1", file.toString(), "hello");
        assertEquals("hello", Files.readString(file));
    }

    @Test
    void sandboxRejectsWritesOutsideTheRoot(@TempDir Path root, @TempDir Path outside) throws Exception {
        AcpConnection c = newUninitializedConnection();
        c.registerSessionSandbox("s1", new AcpFileSystemSandbox(root, List.of()));
        Path target = outside.resolve("evil.txt");
        assertInvalidParams(() -> c.writeTextFile("s1", target.toString(), "nope"));
        assertFalse(Files.exists(target));
    }

    @Test
    void guardWithoutSandboxIsFailClosed(@TempDir Path root) throws Exception {
        AcpConnection c = newUninitializedConnection();
        Files.writeString(root.resolve("a.txt"), "x");
        // A permissive guard with no sandbox behind it: the guard passes, the
        // missing sandbox is then answered with a violation (-32602).
        c.registerSessionPathGuard("s1", p -> true);
        SandboxViolationException e = assertThrows(SandboxViolationException.class,
                () -> c.readTextFile("s1", root.resolve("a.txt").toString(), null, null));
        assertEquals(AcpErrorCodes.INVALID_PARAMS, e.getCode());
    }

    @Test
    void unregistrationDropsTheSandbox(@TempDir Path root) throws Exception {
        AcpConnection c = newUninitializedConnection();
        Files.writeString(root.resolve("a.txt"), "x");
        c.registerSessionSandbox("s1", new AcpFileSystemSandbox(root, List.of()));
        assertEquals("x\n", c.readTextFile("s1", root.resolve("a.txt").toString(), null, null));
        c.unregisterSession("s1");
        // Both the guard and the sandbox are gone, so -32602 again.
        assertInvalidParams(() -> c.readTextFile("s1", root.resolve("a.txt").toString(), null, null));
    }
}
