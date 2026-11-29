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

package org.hkijena.jipipe.api.project.jipx;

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
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The split ai-sessions storage: one file per session under
 * {@code project/ai-sessions/}, one manifest entry per file, the legacy
 * single-file part migrated away on save, and stale files of deleted
 * sessions pruned. Drives the real workspace, the same seam a real
 * {@code .jipx} save goes through.
 */
class JIPipeXAISessionsSplitStorageTest {

    @BeforeAll
    static void init() {
        JIPipe.ensureInstance();
    }

    private static AcpSessionRecord record(String id, String text) {
        AcpSessionRecord r = AcpSessionRecord.create(id, "OpenCode", "acp:agent:opencode", "/proj");
        r.setTranscript(List.of(new AcpTranscriptEntry(
                "e1", "m1", AcpTranscriptEntryType.USER_MESSAGE, text,
                null, null, null, List.of(), null, null, null, null)));
        return r;
    }

    private static Map<String, String> readPartsTable(Path dir) throws IOException {
        return JIPipeXManifest.fromJsonNode(JsonUtils.getObjectMapper()
                        .readTree(Files.readAllBytes(dir.resolve(JIPipeXManifest.MANIFEST_FILE_NAME))))
                .getParts();
    }

    private static List<Path> sessionFiles(Path dir) throws IOException {
        Path sessions = dir.resolve("project/ai-sessions");
        if (!sessions.toFile().isDirectory()) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(sessions)) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted().collect(Collectors.toList());
        }
    }

    @Test
    void writesOneFilePerSession(@TempDir Path dir) throws IOException {
        JIPipeProject project = new JIPipeProject();
        project.setAiSessions(List.of(record("s1", "first"), record("s2", "second")));

        JIPipeLocalProjectWorkspace workspace = new JIPipeLocalProjectWorkspace(dir, project);
        workspace.materializeFromModel(JIPipeProgressInfo.SILENT);

        List<Path> files = sessionFiles(dir);
        assertEquals(2, files.size(), "one file per session: " + files);
        AcpSessionRecord first = JIPipeAISessionsPart.readRecord(Files.readAllBytes(
                dir.resolve(JIPipeAISessionsPart.sessionPartPath("s1"))));
        assertEquals("s1", first.getId());
        assertEquals("first", first.getTranscript().get(0).text());
        AcpSessionRecord second = JIPipeAISessionsPart.readRecord(Files.readAllBytes(
                dir.resolve(JIPipeAISessionsPart.sessionPartPath("s2"))));
        assertEquals("second", second.getTranscript().get(0).text());
        // The manifest lists both per-session entries (in list order) and no
        // legacy single-file entry.
        Map<String, String> parts = readPartsTable(dir);
        assertEquals(JIPipeAISessionsPart.sessionPartKey("s1"),
                parts.get(JIPipeAISessionsPart.sessionPartPath("s1")));
        assertEquals(JIPipeAISessionsPart.sessionPartKey("s2"),
                parts.get(JIPipeAISessionsPart.sessionPartPath("s2")));
        // The manifest preserves the record list order (s1 before s2, both
        // at the ai-sessions position): filter by the part-key VALUE (the
        // parts table maps path to key).
        List<String> sessionKeyOrder = parts.entrySet().stream()
                .filter(e -> e.getValue().startsWith(JIPipeAISessionsPart.SESSION_KEY_PREFIX))
                .map(Map.Entry::getKey)
                .toList();
        assertEquals(List.of(JIPipeAISessionsPart.sessionPartPath("s1"),
                JIPipeAISessionsPart.sessionPartPath("s2")), sessionKeyOrder);
        assertFalse(parts.containsKey(JIPipeAISessionsPart.PART_KEY),
                "the legacy single-file key must not be written");
        assertFalse(dir.resolve("project/ai-sessions.json").toFile().exists(),
                "the legacy single-file part must not be written");
    }

    /**
     * Two records whose ids sanitize to the same file name (ids differing
     * only in unsafe characters) cannot coexist: one would silently
     * overwrite the other. The writer refuses loudly instead (this is a
     * model bug, not container corruption).
     */
    @Test
    void refusesRecordsWhoseIdsCollideAfterSanitization(@TempDir Path dir) {
        JIPipeProject project = new JIPipeProject();
        project.setAiSessions(List.of(record("a/b", "first"), record("a\\b", "second")));

        JIPipeLocalProjectWorkspace workspace = new JIPipeLocalProjectWorkspace(dir, project);
        assertThrows(IllegalStateException.class,
                () -> workspace.materializeFromModel(JIPipeProgressInfo.SILENT),
                "colliding sanitized ids must fail the save, never overwrite a session file");
    }

    /**
     * The legacy-file migration deletes exactly the JIPipe-written legacy
     * part (a manifest-classified file). A foreign file that merely sits at
     * the same path is unknown content: it is preserved verbatim (the
     * container's preservation contract).
     */
    @Test
    void preservesForeignFileAtTheLegacyPath(@TempDir Path dir) throws IOException {
        // Plant a foreign file at the legacy path whose manifest does NOT
        // classify it as the ai-sessions part (unknown entry instead).
        Files.createDirectories(dir.resolve("project"));
        byte[] foreign = "not a session array".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(dir.resolve("project/ai-sessions.json"), foreign);
        StringBuilder manifest = new StringBuilder();
        manifest.append("{\n  \"format-version\": 1,\n  \"jipipe-version\": \"test\",\n");
        manifest.append("  \"main-graph\": \"project/graph.json\",\n  \"parts\": {},\n");
        manifest.append("  \"unknown\": { \"project/ai-sessions.json\": \"unknown\" }\n}");
        Files.writeString(dir.resolve(JIPipeXManifest.MANIFEST_FILE_NAME), manifest.toString());

        JIPipeProject project = new JIPipeProject();
        project.setAiSessions(List.of());
        JIPipeLocalProjectWorkspace workspace = new JIPipeLocalProjectWorkspace(dir, project);
        workspace.materializeFromModel(JIPipeProgressInfo.SILENT);

        assertArrayEquals(foreign, Files.readAllBytes(dir.resolve("project/ai-sessions.json")),
                "a foreign file at the legacy path must be preserved, not deleted");
    }

    @Test
    void migratesLegacySingleFileOnSave(@TempDir Path dir) throws IOException {
        // Pre-plant the legacy layout: the single-file part plus a manifest
        // listing it (what a pre-split container looks like extracted).
        AcpSessionRecord legacy = record("s1", "from legacy");
        Files.createDirectories(dir.resolve("project"));
        Files.write(dir.resolve("project/ai-sessions.json"), JIPipeAISessionsPart.write(List.of(legacy)));
        writeManifest(dir, new java.util.LinkedHashMap<>(Map.of(
                "project/ai-sessions.json", JIPipeAISessionsPart.PART_KEY)));

        // Materialize the same session set under the new layout.
        JIPipeProject project = new JIPipeProject();
        project.setAiSessions(List.of(record("s1", "from legacy")));
        JIPipeLocalProjectWorkspace workspace = new JIPipeLocalProjectWorkspace(dir, project);
        workspace.materializeFromModel(JIPipeProgressInfo.SILENT);

        // The legacy file is gone; the per-session file carries the record.
        assertFalse(dir.resolve("project/ai-sessions.json").toFile().exists(),
                "saving must remove the legacy single-file part");
        Map<String, String> parts = readPartsTable(dir);
        assertFalse(parts.containsKey("project/ai-sessions.json"),
                "the manifest must drop the legacy entry");
        assertTrue(parts.containsKey(JIPipeAISessionsPart.sessionPartPath("s1")),
                "the manifest must list the per-session entry");
        assertEquals("from legacy", JIPipeAISessionsPart.readRecord(Files.readAllBytes(
                        dir.resolve(JIPipeAISessionsPart.sessionPartPath("s1"))))
                .getTranscript().get(0).text());
    }

    @Test
    void prunesStaleSessionFiles(@TempDir Path dir) throws IOException {
        JIPipeProject withBoth = new JIPipeProject();
        withBoth.setAiSessions(List.of(record("s1", "first"), record("s2", "second")));
        JIPipeLocalProjectWorkspace workspace = new JIPipeLocalProjectWorkspace(dir, withBoth);
        workspace.materializeFromModel(JIPipeProgressInfo.SILENT);

        // The user deleted s1: the next save must remove its file and entry.
        JIPipeProject withOne = new JIPipeProject();
        withOne.setAiSessions(List.of(record("s2", "second")));
        JIPipeLocalProjectWorkspace second = new JIPipeLocalProjectWorkspace(dir, withOne);
        second.materializeFromModel(JIPipeProgressInfo.SILENT);

        List<Path> files = sessionFiles(dir);
        assertEquals(1, files.size(), "exactly the current session's file remains: " + files);
        assertTrue(files.get(0).getFileName().toString().startsWith("s2"));
        Map<String, String> parts = readPartsTable(dir);
        assertEquals(JIPipeAISessionsPart.sessionPartKey("s2"),
                parts.get(JIPipeAISessionsPart.sessionPartPath("s2")));
        assertFalse(parts.containsKey(JIPipeAISessionsPart.sessionPartPath("s1")),
                "the deleted session's manifest entry must be pruned");
    }

    private static void writeManifest(Path dir, Map<String, String> parts) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"format-version\": 1,\n  \"jipipe-version\": \"test\",\n");
        sb.append("  \"main-graph\": \"project/graph.json\",\n  \"parts\": {\n");
        boolean first = true;
        for (Map.Entry<String, String> entry : parts.entrySet()) {
            if (!first) {
                sb.append(",\n");
            }
            first = false;
            sb.append("    \"").append(entry.getKey()).append("\": \"").append(entry.getValue()).append("\"");
        }
        sb.append("\n  }\n}");
        Files.writeString(dir.resolve(JIPipeXManifest.MANIFEST_FILE_NAME), sb.toString());
    }
}
