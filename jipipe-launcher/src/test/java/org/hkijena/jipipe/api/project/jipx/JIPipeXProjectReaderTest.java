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

import com.fasterxml.jackson.databind.JsonNode;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.ZipParameters;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntryType;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.io.JIPipeLegacyProjectReader;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportEntry;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.api.validation.JIPipeValidationRuntimeException;
import org.hkijena.jipipe.api.validation.contexts.UnspecifiedValidationReportContext;
import org.hkijena.jipipe.plugins.filesystem.datasources.FileListDataSource;
import org.hkijena.jipipe.plugins.parameters.library.filesystem.PathList;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for {@link JIPipeXProjectReader}, the JIPX container reader.
 * <p>
 * Fixture: {@code /projects/5.3.0-taxonomy-fixtures/basic-images.jipipe}
 * (1 node, {@code ij1-blur-gaussian2d}). A throwaway {@code .jipx} container
 * is built from it with {@link JIPipeProjectParts} +
 * {@link JIPipeXManifest#defaultManifest(String)} + zip4j; the reader must
 * load it to a model identical to the legacy load of the same fixture.
 * <p>
 * <b>Scope: jipipe-launcher.</b> Only the launcher has all plugin modules on
 * its classpath, so the fixture node actually resolves to a node type (the
 * same reason as {@code FixtureProjectsLoadTest}).
 */
class JIPipeXProjectReaderTest {

    private static final String FIXTURE = "/projects/5.3.0-taxonomy-fixtures/basic-images.jipipe";

    @TempDir
    Path tmp;

    @BeforeAll
    static void init() {
        // The ImageJLegacyPatcherLauncherSessionListener registered in this
        // module preinits the ImageJ1 legacy patcher before any test class
        // loads, so ensureInstance() here is safe. Idempotent.
        JIPipe.ensureInstance();
    }

    private static Path fixturePath() throws URISyntaxException {
        return Path.of(JIPipeXProjectReaderTest.class.getResource(FIXTURE).toURI());
    }

    private static Map<String, JsonNode> loadFixtureParts() throws IOException, URISyntaxException {
        UnspecifiedValidationReportContext ctx = new UnspecifiedValidationReportContext();
        JIPipeProject fixtureProject = JIPipeProject.loadProject(fixturePath(), ctx,
                new JIPipeValidationReport(), new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);
        return JIPipeProjectParts.sliceParts(fixtureProject);
    }

    /**
     * Builds a throwaway JIPX container from the basic-images fixture:
     * slices the fixture's parts, writes them under {@code project/} at the
     * default manifest file names, writes {@code jipx.json} (the default
     * manifest) at the container root, and zips the result with NO wrapper
     * root directory. (Test-local - the production writer in Task 4 does
     * not reuse this helper.)
     */
    private static Path buildJipxFromFixture(Path jipxPath) throws IOException, URISyntaxException {
        Map<String, JsonNode> parts = loadFixtureParts();
        Path staging = jipxPath.getParent().resolve(jipxPath.getFileName() + "-staging");
        writeParts(staging, parts);
        JIPipeXManifest manifest = JIPipeXManifest.defaultManifest(JIPipe.getJIPipeVersion());
        // Only list the parts actually present in the fixture's slice.
        manifest.getParts().entrySet().removeIf(e -> !parts.containsKey(e.getValue()));
        writeJson(staging.resolve(JIPipeXManifest.MANIFEST_FILE_NAME), manifest.toJsonNode());
        try (ZipFile zip = new ZipFile(jipxPath.toFile())) {
            for (Path entryFile : listFiles(staging)) {
                zip.addFile(entryFile.toFile(), fileNameInZipParams(staging, entryFile));
            }
        }
        return jipxPath;
    }

    private static void writeParts(Path staging, Map<String, JsonNode> parts) throws IOException {
        Files.createDirectories(staging);
        for (Map.Entry<String, JsonNode> entry : parts.entrySet()) {
            Path partFile = staging.resolve("project").resolve(entry.getKey().replace(':', '-') + ".json");
            Files.createDirectories(partFile.getParent());
            writeJson(partFile, entry.getValue());
        }
    }

    private static List<Path> listFiles(Path dir) throws IOException {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
        }
        return files;
    }

    /**
     * Zip parameters that store the file under its path relative to the
     * staging root - zip4j's plain {@code addFile} would strip the parent
     * directory from the entry name.
     */
    private static ZipParameters fileNameInZipParams(Path staging, Path file) {
        ZipParameters parameters = new ZipParameters();
        parameters.setFileNameInZip(
                staging.relativize(file).toString().replace(java.io.File.separatorChar, '/'));
        return parameters;
    }

    private static void writeJson(Path file, JsonNode node) throws IOException {
        JsonUtils.getObjectMapper().writerWithDefaultPrettyPrinter().writeValue(file.toFile(), node);
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private static Map<UUID, String> nodeIdMapping(JIPipeGraph graph) {
        Map<UUID, String> mapping = new HashMap<>();
        for (JIPipeGraphNode n : graph.getGraphNodes()) {
            mapping.put(n.getUUIDInParentGraph(), n.getInfo().getId());
        }
        return mapping;
    }

    @Test
    void readsJipxContainer() throws IOException, URISyntaxException {
        Path jipx = buildJipxFromFixture(tmp.resolve("basic-images.jipx"));

        JIPipeProject project = new JIPipeXProjectReader().read(jipx,
                new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);

        assertEquals(jipx, project.getProjectFile());
        assertEquals(jipx.getParent(), project.getWorkDirectory());
        // Non-vacuity: the fixture's node must have resolved and loaded.
        assertEquals(1, project.getGraph().traverse().size());
        JIPipeGraphNode node = project.getGraph().traverse().iterator().next();
        assertEquals("ij1-blur-gaussian2d", node.getInfo().getId());
    }

    @Test
    void readJipxIsModelEquivalentToLegacyLoad() throws IOException, URISyntaxException {
        Path fixture = fixturePath();
        Path jipx = buildJipxFromFixture(tmp.resolve("equivalence.jipx"));

        JIPipeProject legacy = new JIPipeLegacyProjectReader().read(fixture,
                new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);
        JIPipeProject jipxProject = new JIPipeXProjectReader().read(jipx,
                new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);

        assertEquals(nodeIdMapping(legacy.getGraph()), nodeIdMapping(jipxProject.getGraph()),
                "JIPX load is not model-equivalent to the legacy load of the same fixture");
    }

    @Test
    void missingJipxManifestIsRejectedWithClearMessage() throws IOException, URISyntaxException {
        // A zip that contains project parts but no jipx.json is not a JIPipe
        // 6 project (this is also how non-JIPX zips, e.g. crate files, are
        // rejected during read).
        Path jipx = tmp.resolve("no-manifest.jipx");
        Map<String, JsonNode> parts = loadFixtureParts();
        Path staging = tmp.resolve("no-manifest-staging");
        writeParts(staging, parts);
        try (ZipFile zip = new ZipFile(jipx.toFile())) {
            for (Path partFile : listFiles(staging)) {
                zip.addFile(partFile.toFile(), fileNameInZipParams(staging, partFile));
            }
        }
        assertFalse(Files.exists(staging.resolve("jipx.json")));

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> new JIPipeXProjectReader().read(jipx,
                        new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                        new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT));
        assertTrue(e.getMessage().contains("jipx.json"),
                "Expected the exception to name the missing manifest, got: " + e.getMessage());
    }

    @Test
    void corruptContainerNamesTheMissingPart() throws IOException, URISyntaxException {
        // The manifest lists project/metadata.json, but the zip omits it:
        // the reader must fail naming the missing entry (corrupt container).
        Path jipx = tmp.resolve("missing-part.jipx");
        Map<String, JsonNode> parts = loadFixtureParts();
        Path staging = tmp.resolve("missing-part-staging");
        writeParts(staging, parts);
        JIPipeXManifest manifest = JIPipeXManifest.defaultManifest(JIPipe.getJIPipeVersion());
        writeJson(staging.resolve(JIPipeXManifest.MANIFEST_FILE_NAME), manifest.toJsonNode());
        Files.delete(staging.resolve("project/metadata.json"));
        try (ZipFile zip = new ZipFile(jipx.toFile())) {
            for (Path partFile : listFiles(staging)) {
                zip.addFile(partFile.toFile(), fileNameInZipParams(staging, partFile));
            }
        }

        // A part listed in the manifest but absent from the container is a
        // corrupt container: the workspace's IOException names the missing
        // entry and propagates unchecked-to-checked through read().
        IOException e = assertThrows(IOException.class,
                () -> new JIPipeXProjectReader().read(jipx,
                        new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                        new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT));
        assertTrue(e.getMessage().contains("project/metadata.json"),
                "Expected the exception to name the missing part entry, got: " + e.getMessage());
    }

    @Test
    void missingCompartmentsPartIsRejectedWithClearMessage() throws IOException, URISyntaxException {
        // A manifest that omits the REQUIRED "compartments" part must be
        // rejected with a clear validation error - not a NullPointerException
        // from JIPipeProject.fromJson (which tolerates a missing graph but
        // not a missing compartments object).
        assertMissingRequiredPartRejected("compartments", "project/compartments.json");
    }

    @Test
    void missingGraphPartIsRejectedWithClearMessage() throws IOException, URISyntaxException {
        // The main project graph is mandatory (spec §4): without it the
        // crate's mainEntity would point at a missing file and the project
        // would silently load an empty graph.
        assertMissingRequiredPartRejected("graph", "project/graph.json");
    }

    @Test
    void readerSupportsOnlyJipxZipFiles() throws IOException, URISyntaxException {
        JIPipeXProjectReader reader = new JIPipeXProjectReader();
        assertEquals("org.hkijena.jipipe.core:jipx", reader.getId());
        assertEquals(java.util.List.of("jipx"), reader.getFileExtensions());

        Path jipx = buildJipxFromFixture(tmp.resolve("supports.jipx"));
        assertTrue(reader.supports(jipx));

        Path fixture = fixturePath();
        assertFalse(reader.supports(fixture), "A plain .jip file must not be supported by the JIPX reader");

        Path nonZip = tmp.resolve("fake.jipx");
        Files.writeString(nonZip, "{ \"metadata\": {} }");
        assertFalse(reader.supports(nonZip), "A non-ZIP .jipx file must not be supported by the JIPX reader");
    }

    /**
     * Builds a container whose manifest omits the given required part
     * (the part file is still written, just not listed) and asserts the
     * reader rejects it with a clear exception naming the part - not an
     * NPE from {@code JIPipeProject.fromJson}.
     */
    private void assertMissingRequiredPartRejected(String requiredPart, String omittedEntry)
            throws IOException, URISyntaxException {
        Map<String, JsonNode> parts = loadFixtureParts();
        Path jipx = tmp.resolve("missing-" + requiredPart + ".jipx");
        Path staging = tmp.resolve("missing-" + requiredPart + "-staging");
        writeParts(staging, parts);
        JIPipeXManifest manifest = JIPipeXManifest.defaultManifest(JIPipe.getJIPipeVersion());
        // Only list the parts actually present in the fixture's slice
        // (like buildJipxFromFixture), then drop the required part:
        // its file stays on disk, just unlisted.
        manifest.getParts().entrySet().removeIf(e -> !parts.containsKey(e.getValue()));
        manifest.getParts().remove(omittedEntry);
        writeJson(staging.resolve(JIPipeXManifest.MANIFEST_FILE_NAME), manifest.toJsonNode());
        try (ZipFile zip = new ZipFile(jipx.toFile())) {
            for (Path partFile : listFiles(staging)) {
                zip.addFile(partFile.toFile(), fileNameInZipParams(staging, partFile));
            }
        }

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> new JIPipeXProjectReader().read(jipx,
                        new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                        new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT));
        assertTrue(e.getMessage().contains(requiredPart),
                "Expected the exception to name the missing required part '" + requiredPart + "', got: " + e.getMessage());
        assertFalse(e instanceof NullPointerException,
                "The reader must not reach a NullPointerException for a missing required part: " + e);
    }

    /**
     * A project with a File list node that references a file relatively must,
     * after loading from a .jipx container, resolve the relative path against
     * the project directory (the parent directory of the .jipx file), like
     * the legacy reader does. Otherwise the node validation reports the path
     * as missing although it exists inside the project directory (issue #1350).
     */
    @Test
    void loadJipxPropagatesWorkDirectoryToNodes() throws IOException {
        // The file that the File list node references relatively
        Files.writeString(tmp.resolve("blobs.gif"), "fake image data");

        JIPipeProject creator = new JIPipeProject();
        creator.setWorkDirectory(tmp);
        try {
            // The node lives in a COMPARTMENT - real projects always place
            // nodes inside a compartment (see JIPipeBackupRestoreTest)
            JIPipeProjectCompartment compartment = creator.addCompartment("Main");
            FileListDataSource node = JIPipe.createNode(FileListDataSource.class);
            node.setFiles(new PathList(java.util.List.of(Path.of("blobs.gif"))));
            creator.getGraph().insertNode(node, compartment.getProjectCompartmentUUID());

            new JIPipeXProjectWriter().write(creator, tmp.resolve("blobs-test.jipx"), JIPipeProgressInfo.SILENT);
        } finally {
            creator.close(JIPipeProgressInfo.SILENT);
        }

        JIPipeProject project = new JIPipeXProjectReader().read(tmp.resolve("blobs-test.jipx"),
                new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);
        try {
            FileListDataSource loadedNode = project.getGraph().getGraphNodes().stream()
                    .filter(n -> n instanceof FileListDataSource)
                    .map(FileListDataSource.class::cast)
                    .findFirst().orElseThrow(() -> new AssertionError("the loaded project must contain the File list node"));
            assertEquals(tmp, loadedNode.getProjectDirectory(),
                    "loading a .jipx container must set the project directory of the loaded nodes");
            assertEquals(tmp, loadedNode.getBaseDirectory(),
                    "loading a .jipx container must set the base directory of the loaded nodes");

            // The validation of the File list node must resolve 'blobs.gif'
            // against the project directory, so the path exists
            JIPipeValidationReport report = new JIPipeValidationReport();
            loadedNode.reportValidity(new UnspecifiedValidationReportContext(), JIPipeValidationReportSettings.DEFAULT, report, JIPipeProgressInfo.SILENT);
            for (JIPipeValidationReportEntry entry : report) {
                assertNotEquals("Input path does not exist!", entry.getTitle(),
                        "relative paths must be resolved against the project directory: " + entry.getExplanation());
            }
        } finally {
            project.close(JIPipeProgressInfo.SILENT);
        }
    }

    // ---------------------------------------------------------------------
    // Per-session ai-sessions parts (the split storage)
    // ---------------------------------------------------------------------

    /**
     * Builds a JIPX container from the fixture parts plus extra container
     * entries: {@code extraFiles} (container-relative path to raw bytes,
     * written below the staging root) and {@code extraManifestEntries}
     * (manifest parts-table path to key) - the seam the ai-sessions tests
     * plant sessions through.
     */
    private static Path buildJipxWithExtras(Path jipxPath, Map<String, byte[]> extraFiles,
                                            Map<String, String> extraManifestEntries)
            throws IOException, URISyntaxException {
        Map<String, JsonNode> parts = loadFixtureParts();
        Path staging = jipxPath.getParent().resolve(jipxPath.getFileName() + "-staging");
        writeParts(staging, parts);
        for (Map.Entry<String, byte[]> entry : extraFiles.entrySet()) {
            Path file = staging.resolve(entry.getKey());
            Files.createDirectories(file.getParent());
            Files.write(file, entry.getValue());
        }
        JIPipeXManifest manifest = JIPipeXManifest.defaultManifest(JIPipe.getJIPipeVersion());
        manifest.getParts().entrySet().removeIf(e -> !parts.containsKey(e.getValue()));
        manifest.getParts().putAll(extraManifestEntries);
        writeJson(staging.resolve(JIPipeXManifest.MANIFEST_FILE_NAME), manifest.toJsonNode());
        try (ZipFile zip = new ZipFile(jipxPath.toFile())) {
            for (Path entryFile : listFiles(staging)) {
                zip.addFile(entryFile.toFile(), fileNameInZipParams(staging, entryFile));
            }
        }
        return jipxPath;
    }

    private static AcpSessionRecord sessionRecord(String id, String text) {
        AcpSessionRecord r = AcpSessionRecord.create(id, "OpenCode", "acp:agent:opencode", "/proj");
        r.setTranscript(List.of(new AcpTranscriptEntry(
                "e1", "m1", AcpTranscriptEntryType.USER_MESSAGE, text,
                null, null, null, List.of(), null, null, null, null)));
        return r;
    }

    @Test
    void readsPerSessionAiSessionsParts() throws IOException, URISyntaxException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(JIPipeAISessionsPart.sessionPartPath("s1"),
                JIPipeAISessionsPart.writeRecord(sessionRecord("s1", "first turn")));
        files.put(JIPipeAISessionsPart.sessionPartPath("s2"),
                JIPipeAISessionsPart.writeRecord(sessionRecord("s2", "second turn")));
        Map<String, String> manifestEntries = new LinkedHashMap<>();
        manifestEntries.put(JIPipeAISessionsPart.sessionPartPath("s1"),
                JIPipeAISessionsPart.sessionPartKey("s1"));
        manifestEntries.put(JIPipeAISessionsPart.sessionPartPath("s2"),
                JIPipeAISessionsPart.sessionPartKey("s2"));
        Path jipx = buildJipxWithExtras(tmp.resolve("sessions-split.jipx"), files, manifestEntries);

        JIPipeProject project = new JIPipeXProjectReader().read(jipx,
                new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);

        List<AcpSessionRecord> sessions = project.getAiSessions();
        assertEquals(2, sessions.size(), "both per-session parts must load: " + sessions.size());
        Map<String, String> texts = new LinkedHashMap<>();
        for (AcpSessionRecord session : sessions) {
            texts.put(session.getId(), session.getTranscript().get(0).text());
        }
        assertEquals("first turn", texts.get("s1"));
        assertEquals("second turn", texts.get("s2"));
    }

    @Test
    void readsLegacySingleFileAiSessionsPart() throws IOException, URISyntaxException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("project/ai-sessions.json",
                JIPipeAISessionsPart.write(List.of(sessionRecord("s1", "legacy layout"))));
        Map<String, String> manifestEntries = new LinkedHashMap<>();
        manifestEntries.put("project/ai-sessions.json", JIPipeAISessionsPart.PART_KEY);
        Path jipx = buildJipxWithExtras(tmp.resolve("sessions-legacy.jipx"), files, manifestEntries);

        JIPipeProject project = new JIPipeXProjectReader().read(jipx,
                new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);

        assertEquals(1, project.getAiSessions().size());
        assertEquals("s1", project.getAiSessions().get(0).getId());
        assertEquals("legacy layout", project.getAiSessions().get(0).getTranscript().get(0).text());
    }

    @Test
    void rejectsMalformedSessionFile() throws IOException, URISyntaxException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        // A session file that holds an ARRAY (the legacy document shape)
        // instead of the one-record object is corruption, not tolerance.
        files.put(JIPipeAISessionsPart.sessionPartPath("s1"),
                JIPipeAISessionsPart.write(List.of(sessionRecord("s1", "wrong shape"))));
        Map<String, String> manifestEntries = new LinkedHashMap<>();
        manifestEntries.put(JIPipeAISessionsPart.sessionPartPath("s1"),
                JIPipeAISessionsPart.sessionPartKey("s1"));
        Path jipx = buildJipxWithExtras(tmp.resolve("sessions-malformed.jipx"), files, manifestEntries);

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> new JIPipeXProjectReader().read(jipx,
                        new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                        new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT));
        // getMessage() summarizes the entry TITLES; the offending part is
        // named in the report entry's explanation (what the error dialog
        // shows the user).
        assertTrue(e instanceof JIPipeValidationRuntimeException,
                "the reader must reject a malformed session file with the corruption error");
        JIPipeValidationReport report = ((JIPipeValidationRuntimeException) e).getReport();
        String explanation = report.stream()
                .map(entry -> entry.getExplanation() + " " + entry.getSolution())
                .collect(java.util.stream.Collectors.joining(" "));
        assertTrue(explanation.contains("ai-sessions"),
                "the corruption error must name the offending part, got: " + explanation);
    }

    /**
     * A session file holding the JSON null literal reads as a null record
     * (Jackson's treeToValue maps null to null): accepting it would put a
     * null element into the session list and make the next save throw an
     * NPE. Corruption, not tolerance.
     */
    @Test
    void rejectsNullSessionRecord() throws IOException, URISyntaxException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(JIPipeAISessionsPart.sessionPartPath("s1"), "null".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String, String> manifestEntries = new LinkedHashMap<>();
        manifestEntries.put(JIPipeAISessionsPart.sessionPartPath("s1"),
                JIPipeAISessionsPart.sessionPartKey("s1"));
        Path jipx = buildJipxWithExtras(tmp.resolve("sessions-null.jipx"), files, manifestEntries);

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> new JIPipeXProjectReader().read(jipx,
                        new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                        new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT));
        assertTrue(e instanceof JIPipeValidationRuntimeException,
                "a null session record must be rejected as corruption");
    }

    /**
     * A session record without an id (or with a blank one) has no identity:
     * the writer would fold every such record into the same "session" file.
     * Corruption, not tolerance.
     */
    @Test
    void rejectsSessionRecordWithoutId() throws IOException, URISyntaxException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(JIPipeAISessionsPart.sessionPartPath("s1"),
                "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String, String> manifestEntries = new LinkedHashMap<>();
        manifestEntries.put(JIPipeAISessionsPart.sessionPartPath("s1"),
                JIPipeAISessionsPart.sessionPartKey("s1"));
        Path jipx = buildJipxWithExtras(tmp.resolve("sessions-no-id.jipx"), files, manifestEntries);

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> new JIPipeXProjectReader().read(jipx,
                        new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                        new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT));
        assertTrue(e instanceof JIPipeValidationRuntimeException,
                "a session record without an id must be rejected as corruption");
    }

    /**
     * A legacy array record and a per-session record whose ids sanitize to
     * the same file name (ids differing only in unsafe characters) cannot
     * coexist: one would silently overwrite the other on the next save.
     * Corruption, not tolerance.
     */
    @Test
    void rejectsSessionRecordsWhoseIdsCollide() throws IOException, URISyntaxException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("project/ai-sessions.json",
                JIPipeAISessionsPart.write(List.of(sessionRecord("a/b", "first"))));
        files.put(JIPipeAISessionsPart.sessionPartPath("a_b"),
                JIPipeAISessionsPart.writeRecord(sessionRecord("a_b", "second")));
        Map<String, String> manifestEntries = new LinkedHashMap<>();
        manifestEntries.put("project/ai-sessions.json", JIPipeAISessionsPart.PART_KEY);
        manifestEntries.put(JIPipeAISessionsPart.sessionPartPath("a_b"),
                JIPipeAISessionsPart.sessionPartKey("a_b"));
        Path jipx = buildJipxWithExtras(tmp.resolve("sessions-collide.jipx"), files, manifestEntries);

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> new JIPipeXProjectReader().read(jipx,
                        new UnspecifiedValidationReportContext(), new JIPipeValidationReport(),
                        new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT));
        assertTrue(e instanceof JIPipeValidationRuntimeException,
                "colliding session ids must be rejected as corruption");
    }
}
