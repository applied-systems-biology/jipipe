package org.hkijena.jipipe.api.project.jipx;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntryType;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The deferred container-level test from the Task 8 review: the parts-table
 * rebuild in {@link JIPipeLocalProjectWorkspace#materializeFromModel} must
 * emit the {@code ai-sessions} part directly after {@code compartments} and
 * directly before {@code jipipe:doc:parameters} when the project holds
 * sessions, prune the part and its manifest entry when the list is empty,
 * and keep the {@code PART_KEYS} write order.
 * <p>
 * Coverage note: this drives the real workspace against a disposable
 * directory (the narrowest seam that produces the container's manifest, the
 * same code path a real {@code .jipx} save goes through). A live
 * {@link JIPipeProject} without a file serializes its optional parts as
 * empty objects (verified with a scratch run), so a bare project's manifest
 * lists the optional keys; the assertions check the position of
 * {@code ai-sessions} against its two fixed neighbors, which is exactly the
 * order contract the save guarantees.
 */
class JIPipeXAISessionsPartOrderTest {

    private static final String AI_SESSIONS = JIPipeAISessionsPart.PART_KEY;
    private static final String SESSION_PATH = JIPipeAISessionsPart.sessionPartPath("s1");

    @BeforeAll
    static void init() {
        JIPipe.ensureInstance();
    }

    @Test
    void emitsAiSessionsPartBetweenCompartmentsAndDocParameters(@TempDir Path dir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        AcpSessionRecord record = AcpSessionRecord.create("s1", "OpenCode", "acp:agent:opencode", "/proj");
        record.setTranscript(List.of(new AcpTranscriptEntry(
                "e1", "m1", AcpTranscriptEntryType.USER_MESSAGE, "hi",
                null, null, null, List.of(), null, null, null, null)));
        project.setAiSessions(List.of(record));

        JIPipeLocalProjectWorkspace workspace = new JIPipeLocalProjectWorkspace(dir, project);
        workspace.materializeFromModel(JIPipeProgressInfo.SILENT);

        Map<String, String> parts = readParts(dir);
        // The per-session part file exists at its default path and
        // round-trips the session through the part's own reader/writer.
        Path partFile = dir.resolve(SESSION_PATH);
        assertTrue(partFile.toFile().exists(), "the per-session part file must be written");
        AcpSessionRecord readBack = JIPipeAISessionsPart.readRecord(Files.readAllBytes(partFile));
        assertEquals("s1", readBack.getId());
        assertEquals(1, readBack.getTranscript().size());
        // The manifest entry exists at the per-session path and key, directly
        // after compartments and directly before jipipe:doc:parameters.
        assertEquals(JIPipeAISessionsPart.sessionPartKey("s1"), parts.get(SESSION_PATH),
                "the manifest must list the per-session part at its default path");
        List<String> order = parts.keySet().stream().toList();
        int aiIndex = order.indexOf(SESSION_PATH);
        assertEquals(order.indexOf("project/compartments.json") + 1, aiIndex,
                "ai-sessions must sit directly after compartments in the parts table");
        assertEquals(order.indexOf("project/jipipe-doc-parameters.json") - 1, aiIndex,
                "ai-sessions must sit directly before jipipe:doc:parameters in the parts table");
        assertPartsOrderWithinPartKeys(parts);
        // The legacy single-file part is never written anymore.
        assertFalse(dir.resolve("project/ai-sessions.json").toFile().exists(),
                "the legacy single-file part must not be written");
    }

    @Test
    void prunesAiSessionsPartAndManifestEntryWhenNoSessions(@TempDir Path dir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        project.setAiSessions(List.of());

        JIPipeLocalProjectWorkspace workspace = new JIPipeLocalProjectWorkspace(dir, project);
        workspace.materializeFromModel(JIPipeProgressInfo.SILENT);

        Map<String, String> parts = readParts(dir);
        assertFalse(parts.keySet().stream().anyMatch(k -> k.startsWith(JIPipeAISessionsPart.SESSION_KEY_PREFIX)),
                "an empty session list must prune the per-session manifest entries");
        assertFalse(parts.containsKey(SESSION_PATH),
                "an empty session list must prune the per-session manifest path");
        assertFalse(dir.resolve(SESSION_PATH).toFile().exists(),
                "an empty session list must not write a per-session part file");
        assertFalse(dir.resolve("project/ai-sessions").toFile().exists()
                        && !listJsonFiles(dir.resolve("project/ai-sessions")).isEmpty(),
                "an empty session list must not leave session files behind");
        // The remaining parts table never violates the PART_KEYS order.
        assertPartsOrderWithinPartKeys(parts);
    }

    /**
     * The emitted part sequence (in manifest order) must respect the
     * PART_KEYS order: no part may appear before an earlier PART_KEYS part.
     * A per-session key counts at the ai-sessions position.
     */
    private static void assertPartsOrderWithinPartKeys(Map<String, String> parts) {
        List<String> partKeys = JIPipeProjectParts.PART_KEYS;
        List<String> emitted = parts.values().stream().toList();
        int previous = -1;
        for (String emittedKey : emitted) {
            int index = partKeys.indexOf(emittedKey);
            if (index < 0 && emittedKey.startsWith(JIPipeAISessionsPart.SESSION_KEY_PREFIX)) {
                index = partKeys.indexOf(AI_SESSIONS);
            }
            if (index < 0) {
                continue; // a non-PART_KEYS entry (unknown merge) is not constrained
            }
            assertTrue(index > previous,
                    "part '" + emittedKey + "' must not precede an earlier PART_KEYS part in the parts table");
            previous = index;
        }
    }

    private static List<Path> listJsonFiles(Path directory) throws IOException {
        if (!directory.toFile().isDirectory()) {
            return List.of();
        }
        try (var stream = Files.list(directory)) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".json")).toList();
        }
    }

    private static Map<String, String> readParts(Path dir) throws IOException {
        ObjectMapper mapper = JsonUtils.getObjectMapper();
        JsonNode manifest = mapper.readTree(dir.resolve(JIPipeXManifest.MANIFEST_FILE_NAME).toFile());
        // The manifest is a LinkedHashMap on the write side (insertion order
        // is the parts-table order); reading it back through the Jackson tree
        // preserves that order.
        Map<String, String> parts = new LinkedHashMap<>();
        manifest.get("parts").fields().forEachRemaining(e -> parts.put(e.getKey(), e.getValue().asText()));
        return parts;
    }
}
