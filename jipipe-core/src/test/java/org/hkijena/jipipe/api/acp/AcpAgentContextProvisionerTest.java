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
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the {@link AcpAgentContextProvisioner} contracts: the agents block is
 * upserted into AGENTS.md and CLAUDE.md between the managed markers (created
 * when absent, appended when the markers are missing, spliced in place when
 * present), the seven skills are written to both skill roots, provisioning is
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
    void createsAgentsAndClaudeMdWhenAbsent(@TempDir Path dir) throws IOException {
        AcpAgentContextProvisioner.provision(dir);
        for (String fileName : List.of("AGENTS.md", "CLAUDE.md")) {
            String content = Files.readString(dir.resolve(fileName));
            assertEquals(1, count(content, BEGIN), fileName + ": exactly one begin marker");
            assertEquals(1, count(content, END), fileName + ": exactly one end marker");
            int begin = content.indexOf(BEGIN);
            int end = content.indexOf(END);
            assertTrue(begin >= 0 && begin < end, fileName + ": the markers must order begin before end");
            assertTrue(content.substring(begin, end).strip().length() > BEGIN.length(),
                    fileName + ": the block between the markers must be non-empty");
        }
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
        Files.writeString(dir.resolve("AGENTS.md"), "# My rules\nUse tabs.\n");
        AcpAgentContextProvisioner.provision(dir, "agents block one\n");
        AcpAgentContextProvisioner.provision(dir, "agents block two\n");
        String content = Files.readString(dir.resolve("AGENTS.md"));
        assertEquals(1, count(content, BEGIN), "exactly one block after re-provisioning");
        assertEquals(1, count(content, END), "exactly one block after re-provisioning");
        assertTrue(content.contains("agents block two"), "the newest block content must win");
        assertFalse(content.contains("agents block one"), "the old block content must be gone");
        assertTrue(content.startsWith("# My rules\nUse tabs.\n"), "the user text must survive the splice");
    }

    @Test
    void writesSevenSkillsToBothLocations(@TempDir Path dir) {
        AcpAgentContextProvisioner.provision(dir);
        for (String id : AcpAgentContextProvisioner.SKILL_IDS) {
            assertTrue(Files.isRegularFile(dir.resolve(".opencode").resolve("skills").resolve(id).resolve("SKILL.md")),
                    ".opencode/skills/" + id + "/SKILL.md must exist");
            assertTrue(Files.isRegularFile(dir.resolve(".claude").resolve("skills").resolve(id).resolve("SKILL.md")),
                    ".claude/skills/" + id + "/SKILL.md must exist");
        }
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
            try {
                return java.security.MessageDigest.getInstance("SHA-256").digest(input);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
