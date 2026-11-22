package org.hkijena.jipipe.plugins.nodejs;

import org.hkijena.jipipe.plugins.nodejs.setup.NodeJsEnvironmentFromSystemSetupTool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NodeJsResolutionTest {

    private static void makeExecutable(Path file) throws Exception {
        var perms = new HashSet<>(Files.getPosixFilePermissions(file));
        perms.add(PosixFilePermission.OWNER_EXECUTE);
        Files.setPosixFilePermissions(file, perms);
    }

    @Test
    void detectNodeExecutablesFindsExecutableInSearchDirs(@TempDir Path dir) throws Exception {
        Path node = dir.resolve("node");
        Files.writeString(node, "#!/bin/sh\n");
        makeExecutable(node);
        assertEquals(List.of(node.toAbsolutePath().normalize()),
                NodeJsEnvironmentFromSystemSetupTool.detectNodeExecutables(List.of(dir)));
    }

    @Test
    void detectNodeExecutablesRejectsNonExecutable(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("node"), "data");
        assertEquals(List.of(), NodeJsEnvironmentFromSystemSetupTool.detectNodeExecutables(List.of(dir)));
    }

    @Test
    void resolveNpxDerivesSiblingOfNode(@TempDir Path dir) throws Exception {
        Path bin = dir.resolve("bin");
        Files.createDirectories(bin);
        Files.writeString(bin.resolve("node"), "#!/bin/sh\n");
        Files.writeString(bin.resolve("npx"), "#!/bin/sh\n");
        NodeJsEnvironment env = new NodeJsEnvironment();
        env.setExecutablePath(bin.resolve("node"));
        assertEquals(bin.resolve("npx"), env.resolveNpx());

        Path bin2 = dir.resolve("bin2");
        Files.createDirectories(bin2);
        NodeJsEnvironment withoutSibling = new NodeJsEnvironment();
        withoutSibling.setExecutablePath(bin2.resolve("node"));
        assertNull(withoutSibling.resolveNpx());

        NodeJsEnvironment withoutNode = new NodeJsEnvironment();
        withoutNode.setExecutablePath(dir.resolve("does-not-exist").resolve("node"));
        assertNull(withoutNode.resolveNpx());
    }

    @Test
    void resolveChainPrefersOverrideThenSystem(@TempDir Path dir) throws Exception {
        Path bin = dir.resolve("bin");
        Files.createDirectories(bin);
        Files.writeString(bin.resolve("node"), "#!/bin/sh\n");
        Files.writeString(bin.resolve("npx"), "#!/bin/sh\n");

        OptionalNodeJsEnvironment override = new OptionalNodeJsEnvironment();
        NodeJsEnvironment content = new NodeJsEnvironment();
        content.setExecutablePath(bin.resolve("node"));
        override.setContent(content);
        override.setEnabled(true);
        assertEquals(bin.resolve("npx"), NodeJsEnvironments.resolveNpx(override, List.of(dir)));

        // A disabled override falls through to the system detection: the search
        // dir holds a node executable whose npx sibling is derived.
        override.setEnabled(false);
        Path looseNode = dir.resolve("node");
        Files.writeString(looseNode, "#!/bin/sh\n");
        makeExecutable(looseNode);
        Files.writeString(dir.resolve("npx"), "#!/bin/sh\n");
        assertEquals(dir.resolve("npx"), NodeJsEnvironments.resolveNpx(override, List.of(dir)));

        // Nothing resolvable: an empty search dir and no override content.
        Path empty = dir.resolve("empty");
        Files.createDirectories(empty);
        override.setContent(new NodeJsEnvironment());
        assertNull(NodeJsEnvironments.resolveNpx(override, List.of(empty)));
    }
}
