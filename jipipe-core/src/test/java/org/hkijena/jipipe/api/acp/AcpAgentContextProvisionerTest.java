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
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the {@link AcpAgentContextProvisioner} contracts: the agents block is
 * upserted into the launched agent's instruction file between the managed
 * markers (created when absent, appended when the markers are missing, spliced
 * in place when present), the seven skills are written to the agent's own skill
 * root (and to none of the others), the project's user paths are rendered into
 * the managed block (sorted by key, omitted when none), provisioning is
 * byte-stable, readable back by the {@link AcpAgentSkillCatalog}, and never
 * throws (failures are logged, the session open must not be blocked).
 */
class AcpAgentContextProvisionerTest {

    private static final String BEGIN = AcpAgentContextProvisioner.BEGIN_MARKER;
    private static final String END = AcpAgentContextProvisioner.END_MARKER;

    @Test
    void skillIdsMatchTheShipSet() {
        assertEquals(List.of("jipipe-pipelines", "jipipe-data-tables", "jipipe-image-analysis",
                        "jipipe-machine-learning", "jipipe-scripting", "jipipe-visualization", "jipipe-app"),
                AcpAgentContextProvisioner.SKILL_IDS, "SKILL_IDS must be exactly the pinned ship set");
    }

    @Test
    void provisionsOnlyTheLaunchedAgentsInstructionFile(@TempDir Path dir) throws IOException {
        AcpAgentContextProvisioner.provision(dir);
        String content = Files.readString(dir.resolve(AcpAgentConventions.AGENTS_MD));
        assertEquals(1, count(content, BEGIN), "exactly one begin marker");
        assertEquals(1, count(content, END), "exactly one end marker");
        int begin = content.indexOf(BEGIN);
        int end = content.indexOf(END);
        assertTrue(begin >= 0 && begin < end, "the markers must order begin before end");
        assertTrue(content.substring(begin, end).strip().length() > BEGIN.length(),
                "the block between the markers must be non-empty");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.CLAUDE_MD)),
                "the generic fallback must not write CLAUDE.md");
    }

    @Test
    void preservesUserContentAndAppendsWhenUnmarked(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("AGENTS.md"), "# My rules\nUse tabs.\n");
        AcpAgentContextProvisioner.provision(dir);
        String content = Files.readString(dir.resolve("AGENTS.md"));
        assertTrue(content.startsWith("# My rules\nUse tabs.\n"), "the user text must be unchanged at the top");
        assertTrue(content.indexOf("# My rules") < content.indexOf(BEGIN),
                "the user text must appear before the managed block");
        assertTrue(content.contains(BEGIN) && content.contains(END), "the markers must be present");
    }

    @Test
    void replacesTheBlockInPlace(@TempDir Path dir) throws IOException {
        AcpAgentConventions conventions = AcpAgentConventions.OPENCODE;
        Path instruction = dir.resolve(conventions.instructionFile());
        Files.writeString(instruction, "# My rules\nUse tabs.\n");
        AcpAgentContextProvisioner.provision(dir, conventions, "agents block one\n");
        AcpAgentContextProvisioner.provision(dir, conventions, "agents block two\n");
        String content = Files.readString(instruction);
        assertEquals(1, count(content, BEGIN), "exactly one block after re-provisioning");
        assertEquals(1, count(content, END), "exactly one block after re-provisioning");
        assertTrue(content.contains("agents block two"), "the newest block content must win");
        assertFalse(content.contains("agents block one"), "the old block content must be gone");
        assertTrue(content.startsWith("# My rules\nUse tabs.\n"), "the user text must survive the splice");
    }

    @Test
    void writesSevenSkillsToTheGenericRoot(@TempDir Path dir) {
        AcpAgentContextProvisioner.provision(dir);
        assertSkillsProvisioned(dir, AcpAgentConventions.GENERIC);
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.OPENCODE_SKILLS)),
                "the generic fallback must not write .opencode/skills");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.CLAUDE_SKILLS)),
                "the generic fallback must not write .claude/skills");
    }

    @Test
    void switchingConventionsLeavesThePreviousAgentsFilesUntouched(@TempDir Path dir) throws IOException {
        // The spec pins a cross-convention rule: when a session's agent
        // convention changes (the user switches from opencode to Claude in the
        // same project), the previous agent's managed files STAY (the user's to
        // delete) but are NEVER re-written by the new agent's provisioning.
        // Every per-agent test above provisions into a fresh directory, so no
        // test covered this today.
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.GENERIC);
        // Record the bytes of every file under the generic skill root (as a
        // content hash, so a re-write, delete, or add all show up as a
        // difference), plus the generic instruction file and its AGENTS.md
        // block content.
        Map<Path, String> genericFiles = snapshotBytes(dir.resolve(AcpAgentConventions.AGENTS_SKILLS));
        assertFalse(genericFiles.isEmpty(), "the generic provisioning must have written skill files");
        Path genericInstruction = dir.resolve(AcpAgentConventions.GENERIC.instructionFile());
        assertTrue(Files.isRegularFile(genericInstruction), "the generic instruction file must exist");
        String genericBlock = blockContent(Files.readString(genericInstruction));

        // Switch conventions: provision the CLAUDE agent into the SAME directory.
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.CLAUDE);

        // (a) Every previously recorded byte-stream is unchanged: the generic
        // skill files are never re-written or deleted, and the AGENTS.md block
        // (and its user content) is untouched by the claude run.
        assertEquals(genericFiles, snapshotBytes(dir.resolve(AcpAgentConventions.AGENTS_SKILLS)),
                "the previous agent's skill files must be byte-identical after switching conventions");
        String genericAfter = Files.readString(genericInstruction);
        assertEquals(genericBlock, blockContent(genericAfter),
                "the previous agent's instruction block must be untouched after switching conventions");

        // (b) The CLAUDE convention's own files now exist.
        assertSkillsProvisioned(dir, AcpAgentConventions.CLAUDE);
        assertTrue(Files.isRegularFile(dir.resolve(AcpAgentConventions.CLAUDE.instructionFile())),
                "the claude instruction file must exist after switching conventions");
    }

    @Test
    void isByteStable(@TempDir Path dir) throws IOException {
        AcpAgentContextProvisioner.provision(dir);
        List<Path> files = sortedFiles(dir);
        assertFalse(files.isEmpty());
        List<byte[]> first = hashes(files);
        AcpAgentContextProvisioner.provision(dir);
        assertEquals(files, sortedFiles(dir), "the second run must not add or remove files");
        List<byte[]> second = hashes(sortedFiles(dir));
        for (int i = 0; i < files.size(); i++) {
            assertTrue(java.util.Arrays.equals(first.get(i), second.get(i)),
                    files.get(i) + " must be byte-identical after re-provisioning");
        }
    }

    @Test
    void provisionedSkillsAreReadableByTheSkillCatalog(@TempDir Path dir) {
        AcpAgentContextProvisioner.provision(dir);
        List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
        assertEquals(AcpAgentContextProvisioner.SKILL_IDS.size(), skills.size(),
                "the skill catalog must read back every provisioned skill");
        for (String id : AcpAgentContextProvisioner.SKILL_IDS) {
            assertTrue(skills.stream().anyMatch(skill -> skill.id().equals(id) && skill.name().equals(id)),
                    id + " must be listed with its name equal to the id");
            assertTrue(AcpAgentSkillCatalog.body(dir, id).orElseThrow().contains("# " + id),
                    id + " must have a readable body");
        }
    }

    @Test
    void neverThrowsOnUnwritableDirectory(@TempDir Path dir) throws IOException {
        // A regular file blocks the directory below it: createDirectories for
        // the blocked path fails, the provisioner catches, warns, and returns.
        Path blocker = dir.resolve("file");
        Files.writeString(blocker, "x");
        Path blocked = blocker.resolve("sub");
        assertDoesNotThrow(() -> AcpAgentContextProvisioner.provision(blocked));
        assertDoesNotThrow(() -> AcpAgentContextProvisioner.provision(null));
    }

    @Test
    void normalizesLineEndingsButKeepsUserText(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("AGENTS.md"), "# My rules\r\nUse tabs.\r\n");
        AcpAgentContextProvisioner.provision(dir);
        String content = Files.readString(dir.resolve("AGENTS.md"));
        assertFalse(content.contains("\r"), "the file must use LF line endings after provisioning");
        assertTrue(content.startsWith("# My rules\nUse tabs.\n"), "the user text must be intact");
        assertTrue(content.contains(BEGIN) && content.contains(END), "the markers must be present");
    }

    @Test
    void opencodeWritesOnlyItsOwnFiles(@TempDir Path dir) {
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.OPENCODE);
        assertTrue(Files.isRegularFile(dir.resolve(AcpAgentConventions.OPENCODE.instructionFile())),
                "the opencode instruction file must exist");
        assertSkillsProvisioned(dir, AcpAgentConventions.OPENCODE);
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.CLAUDE_MD)),
                "opencode must not receive CLAUDE.md");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.CLAUDE_SKILLS)),
                "opencode must not receive .claude/skills");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.AGENTS_SKILLS)),
                "opencode must not receive .agents/skills");
    }

    @Test
    void claudeWritesOnlyItsOwnFiles(@TempDir Path dir) {
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.CLAUDE);
        assertTrue(Files.isRegularFile(dir.resolve(AcpAgentConventions.CLAUDE.instructionFile())),
                "the claude instruction file must exist");
        assertSkillsProvisioned(dir, AcpAgentConventions.CLAUDE);
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.AGENTS_MD)),
                "claude must not receive AGENTS.md");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.OPENCODE_SKILLS)),
                "claude must not receive .opencode/skills");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.AGENTS_SKILLS)),
                "claude must not receive .agents/skills");
    }

    @Test
    void geminiWritesInteropSkills(@TempDir Path dir) {
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.GEMINI);
        assertTrue(Files.isRegularFile(dir.resolve(AcpAgentConventions.GEMINI.instructionFile())),
                "the gemini instruction file must exist");
        assertSkillsProvisioned(dir, AcpAgentConventions.GEMINI);
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.CLAUDE_MD)),
                "gemini must not receive CLAUDE.md");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.OPENCODE_SKILLS)),
                "gemini must not receive .opencode/skills");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.CLAUDE_SKILLS)),
                "gemini must not receive .claude/skills");
    }

    @Test
    void genericFallbackWritesInteropSkills(@TempDir Path dir) {
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.GENERIC);
        assertTrue(Files.isRegularFile(dir.resolve(AcpAgentConventions.GENERIC.instructionFile())),
                "the generic instruction file must exist");
        assertSkillsProvisioned(dir, AcpAgentConventions.GENERIC);
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.CLAUDE_MD)),
                "the generic fallback must not receive CLAUDE.md");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.OPENCODE_SKILLS)),
                "the generic fallback must not receive .opencode/skills");
        assertFalse(Files.exists(dir.resolve(AcpAgentConventions.CLAUDE_SKILLS)),
                "the generic fallback must not receive .claude/skills");
    }

    @Test
    void existingUpsertContractsStillHold(@TempDir Path dir) throws IOException {
        AcpAgentConventions conventions = AcpAgentConventions.OPENCODE;
        Path instruction = dir.resolve(conventions.instructionFile());

        // File absent: the instruction file is created with exactly one managed block
        AcpAgentContextProvisioner.provision(dir, conventions);
        String content = Files.readString(instruction);
        assertEquals(1, count(content, BEGIN), "exactly one begin marker");
        assertEquals(1, count(content, END), "exactly one end marker");
        int begin = content.indexOf(BEGIN);
        int end = content.indexOf(END);
        assertTrue(begin >= 0 && begin < end, "the markers must order begin before end");

        // Unmarked: the user content is kept and the block is appended below
        Files.writeString(instruction, "# My rules\nUse tabs.\n");
        AcpAgentContextProvisioner.provision(dir, conventions);
        content = Files.readString(instruction);
        assertTrue(content.startsWith("# My rules\nUse tabs.\n"), "the user text must be unchanged at the top");
        assertTrue(content.indexOf("# My rules") < content.indexOf(BEGIN),
                "the user text must appear before the managed block");

        // Marked: the tampered block is replaced in place, the user text survives
        String tampered = content.substring(0, content.indexOf(BEGIN) + BEGIN.length())
                + "\nTAMPERED BLOCK\n" + END + "\n";
        Files.writeString(instruction, tampered);
        AcpAgentContextProvisioner.provision(dir, conventions);
        content = Files.readString(instruction);
        assertEquals(1, count(content, BEGIN), "exactly one block after re-provisioning");
        assertEquals(1, count(content, END), "exactly one block after re-provisioning");
        assertFalse(content.contains("TAMPERED BLOCK"), "the tampered block content must be gone");
        assertTrue(content.startsWith("# My rules\nUse tabs.\n"), "the user text must survive the splice");

        // CRLF: the line endings are normalized to LF, the user text is intact
        Files.writeString(instruction, "# CRLF rules\r\nSecond line\r\n");
        AcpAgentContextProvisioner.provision(dir, conventions);
        content = Files.readString(instruction);
        assertFalse(content.contains("\r"), "the file must use LF line endings after provisioning");
        assertTrue(content.startsWith("# CRLF rules\nSecond line\n"), "the user text must be intact");
        assertTrue(content.contains(BEGIN) && content.contains(END), "the markers must be present");

        // Byte-stable: a second provisioning neither adds nor changes a file
        AcpAgentContextProvisioner.provision(dir, conventions);
        List<Path> files = sortedFiles(dir);
        assertFalse(files.isEmpty());
        List<byte[]> first = hashes(files);
        AcpAgentContextProvisioner.provision(dir, conventions);
        assertEquals(files, sortedFiles(dir), "the second run must not add or remove files");
        List<byte[]> second = hashes(sortedFiles(dir));
        for (int i = 0; i < files.size(); i++) {
            assertTrue(java.util.Arrays.equals(first.get(i), second.get(i)),
                    files.get(i) + " must be byte-identical after re-provisioning");
        }

        // No-throw: a null or an unwritable directory is logged and skipped
        Path blocker = dir.resolve("file");
        Files.writeString(blocker, "x");
        Path blocked = blocker.resolve("sub");
        assertDoesNotThrow(() -> AcpAgentContextProvisioner.provision(blocked, conventions));
        assertDoesNotThrow(() -> AcpAgentContextProvisioner.provision(null, conventions));
    }

    @Test
    void rendersTheUserPathsSectionIntoTheManagedBlock(@TempDir Path dir, @TempDir Path datasets) throws IOException {
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.GENERIC, Map.of("datasets", datasets));
        String block = blockContent(Files.readString(dir.resolve(AcpAgentConventions.AGENTS_MD)));
        assertTrue(block.contains("## User paths"), "the managed block must contain the user paths section");
        assertTrue(block.contains("datasets"), "the section must name the user path key");
        assertTrue(block.contains("`" + datasets.toAbsolutePath() + "`"),
                "the section must contain the user path's absolute path");
    }

    @Test
    void userPathsEntriesAreSortedByKeyRegardlessOfMapOrder(@TempDir Path dir, @TempDir Path alpha, @TempDir Path zeta) throws IOException {
        Map<String, Path> unordered = new java.util.LinkedHashMap<>();
        unordered.put("zeta", zeta);
        unordered.put("alpha", alpha);
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.GENERIC, unordered);
        String block = blockContent(Files.readString(dir.resolve(AcpAgentConventions.AGENTS_MD)));
        assertTrue(block.indexOf("alpha") >= 0 && block.indexOf("alpha") < block.indexOf("zeta"),
                "the entries must be sorted by key for byte-stable provisioning");
    }

    @Test
    void userPathsSectionIsOmittedWhenNoPathsAreGiven(@TempDir Path dir) throws IOException {
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.GENERIC, Map.of());
        String block = blockContent(Files.readString(dir.resolve(AcpAgentConventions.AGENTS_MD)));
        assertFalse(block.contains("## User paths"), "no section when the project has no user paths");

        // The legacy overloads without a user paths argument keep the stable
        // output of a project without user paths.
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.OPENCODE);
        String opencodeBlock = blockContent(Files.readString(dir.resolve(AcpAgentConventions.OPENCODE.instructionFile())));
        assertFalse(opencodeBlock.contains("## User paths"));
    }

    @Test
    void provisioningWithUserPathsIsByteStable(@TempDir Path dir, @TempDir Path datasets) throws IOException {
        Map<String, Path> userPaths = Map.of("datasets", datasets);
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.GENERIC, userPaths);
        List<Path> files = sortedFiles(dir);
        assertFalse(files.isEmpty());
        List<byte[]> first = hashes(files);
        AcpAgentContextProvisioner.provision(dir, AcpAgentConventions.GENERIC, userPaths);
        assertEquals(files, sortedFiles(dir), "the second run must not add or remove files");
        List<byte[]> second = hashes(sortedFiles(dir));
        for (int i = 0; i < files.size(); i++) {
            assertTrue(java.util.Arrays.equals(first.get(i), second.get(i)),
                    files.get(i) + " must be byte-identical after re-provisioning with user paths");
        }
    }

    private static void assertSkillsProvisioned(Path dir, AcpAgentConventions conventions) {
        for (String id : AcpAgentContextProvisioner.SKILL_IDS) {
            assertTrue(Files.isRegularFile(dir.resolve(conventions.skillRoot()).resolve(id).resolve("SKILL.md")),
                    conventions.skillRoot() + "/" + id + "/SKILL.md must exist");
        }
    }

    /**
     * Records the full byte-stream of every regular file under a directory
     * (relative path to the content, hex-encoded so the value is comparable).
     * A re-write, delete, or add of a previous agent's file all show up as a
     * difference against a later snapshot of the same directory.
     */
    private static Map<Path, String> snapshotBytes(Path root) throws IOException {
        Map<Path, String> snapshot = new java.util.HashMap<>();
        if (Files.isDirectory(root)) {
            try (Stream<Path> stream = Files.walk(root)) {
                for (Path file : stream.filter(Files::isRegularFile).toList()) {
                    snapshot.put(root.relativize(file),
                            MessageDigests.sha256Hex(Files.readAllBytes(file)));
                }
            }
        }
        return snapshot;
    }

    /**
     * The content between the managed markers (the upserted agents block).
     */
    private static String blockContent(String content) {
        int begin = content.indexOf(BEGIN);
        int end = content.indexOf(END);
        if (begin < 0 || end < 0 || end < begin) {
            return "";
        }
        return content.substring(begin, end + END.length());
    }

    private static int count(String content, String needle) {
        int count = 0;
        int index = 0;
        while ((index = content.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static List<Path> sortedFiles(Path dir) throws IOException {
        try (Stream<Path> stream = Files.walk(dir)) {
            return stream.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static List<byte[]> hashes(List<Path> files) throws IOException {
        List<byte[]> hashes = new java.util.ArrayList<>();
        for (Path file : files) {
            hashes.add(MessageDigests.sha256(Files.readAllBytes(file)));
        }
        return hashes;
    }

    /**
     * Small SHA-256 helper so the byte-stability test needs no external dependency.
     */
    private static final class MessageDigests {
        private static byte[] sha256(byte[] input) {
            return MessageDigests.digest(input);
        }

        /**
         * The hex form of the full byte-stream's SHA-256, a value-comparable
         * encoding of the bytes for snapshot equality.
         */
        private static String sha256Hex(byte[] input) {
            StringBuilder hex = new StringBuilder();
            for (byte b : digest(input)) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        }

        private static byte[] digest(byte[] input) {
            try {
                return java.security.MessageDigest.getInstance("SHA-256").digest(input);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
