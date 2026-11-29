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
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.utils.ArchiveUtils;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The directory-based v1 implementation of {@link JIPipeProjectWorkspace}.
 * <p>
 * The workspace lives in a plain directory: the part files at their
 * default manifest paths (see {@link JIPipeXManifest#defaultManifest}),
 * the manifest at {@code jipx.json}, and the workspace state (origin
 * information + save/dirty flags) at {@code workspace.json}. Materializing
 * re-derives the part files from the project model and is idempotent -
 * unknown/payload entries (e.g. {@code data/foo.tiff}) are never deleted
 * or rewritten (spec §5.4, "payload never regenerated" contract), and
 * their {@code unknown} manifest registrations are merged into the new
 * manifest (spec §4: "unknown parts are preserved verbatim on
 * round-trip").
 */
public class JIPipeLocalProjectWorkspace implements JIPipeProjectWorkspace {

    /**
     * The file name of the workspace state document.
     */
    public static final String WORKSPACE_STATE_FILE_NAME = "workspace.json";

    private final Path baseDirectory;
    private final JIPipeProject project;
    private JIPipeXManifest manifest;

    /**
     * @param baseDirectory the directory this workspace lives in
     * @param project       the project this workspace materializes
     *                      (kept for origin-format derivation from the
     *                      project file)
     */
    public JIPipeLocalProjectWorkspace(Path baseDirectory, JIPipeProject project) {
        this.baseDirectory = baseDirectory;
        this.project = project;
    }

    /**
     * The default container entry path of a part: {@code project/} + the
     * part key with {@code ':'} replaced by {@code '-'} + {@code .json}.
     */
    private static String defaultPartPath(String partKey) {
        return "project/" + partKey.replace(':', '-') + ".json";
    }

    private static void writeJson(Path file, JsonNode node) throws IOException {
        JsonUtils.getObjectMapper().writerWithDefaultPrettyPrinter().writeValue(file.toFile(), node);
    }

    private static String nowIso8601() {
        return OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    @Override
    public Path getBaseDirectory() {
        return baseDirectory;
    }

    @Override
    public void materializeFromModel(JIPipeProgressInfo progressInfo) throws IOException {
        PathUtils.createDirectories(baseDirectory);
        ObjectMapper mapper = JsonUtils.getObjectMapper();

        // Write the part files (idempotent: only the listed part files are
        // touched - unknown/payload entries are never deleted or rewritten).
        // The manifest lists exactly the parts present in the slice: a
        // project without optional parts (e.g. no additional metadata)
        // materializes fewer files, and a listed part is always present -
        // a missing listed file means a corrupt container.
        Map<String, JsonNode> parts = JIPipeProjectParts.sliceParts(project);
        progressInfo.log("Materializing workspace parts ...");
        // The container-level ai-sessions parts are not monolith slices: one
        // part file per session is emitted only when the project holds AI
        // sessions (v1 containers have no such part). They are written below
        // with the part's own mapper, so they are excluded from the monolith
        // `parts` map here.
        List<AcpSessionRecord> aiSessions = project.getAiSessions() != null
                ? project.getAiSessions() : List.of();
        boolean hasAiSessions = !aiSessions.isEmpty();
        // Two records whose ids sanitize to the same file name (ids differing
        // only in unsafe characters) cannot coexist: the second write would
        // silently overwrite the first. This is a model bug, not container
        // corruption: fail loudly instead.
        java.util.Set<String> sessionFileNames = new java.util.HashSet<>();
        for (AcpSessionRecord aiSession : aiSessions) {
            if (!sessionFileNames.add(JIPipeAISessionsPart.sanitizedId(aiSession.getId()))) {
                throw new IllegalStateException("Two AI sessions sanitize to the same storage name: '"
                        + aiSession.getId() + "' (project/ai-sessions/"
                        + JIPipeAISessionsPart.sanitizedId(aiSession.getId()) + ".json). "
                        + "The session ids must differ.");
            }
        }
        JIPipeXManifest newManifest = JIPipeXManifest.defaultManifest(JIPipe.getJIPipeVersion());
        // Rebuild the parts table in PART_KEYS write order, keeping only the
        // parts that are actually present (the monolith slices plus the
        // conditional per-session ai-sessions parts).
        newManifest.getParts().clear();
        for (String partKey : JIPipeProjectParts.PART_KEYS) {
            if (partKey.equals(JIPipeAISessionsPart.PART_KEY)) {
                for (AcpSessionRecord aiSession : aiSessions) {
                    newManifest.getParts().put(JIPipeAISessionsPart.sessionPartPath(aiSession.getId()),
                            JIPipeAISessionsPart.sessionPartKey(aiSession.getId()));
                }
            } else if (parts.containsKey(partKey)) {
                newManifest.getParts().put(defaultPartPath(partKey), partKey);
            }
        }
        // Merge the unknown entries of the EXISTING manifest (spec §4:
        // "unknown parts are preserved verbatim on round-trip") - e.g. a
        // foreign/future .jipx that was extracted into this workspace
        // carries data/ or custom entries that the current JIPipe does
        // not know. The parts table is the current slice; the unknown map
        // is the union with the existing unknown entries preserved.
        boolean legacyAiSessionsPartClassified = false;
        try {
            JIPipeXManifest existingManifest = getManifest();
            // The legacy single-file part is migrated away on save, but only
            // when the existing manifest classifies the file as OUR part: a
            // foreign file that merely sits at the same path is unknown
            // content and is preserved verbatim.
            legacyAiSessionsPartClassified = JIPipeAISessionsPart.PART_KEY.equals(
                    existingManifest.getParts().get(defaultPartPath(JIPipeAISessionsPart.PART_KEY)));
            for (Map.Entry<String, String> unknownEntry : existingManifest.getUnknown().entrySet()) {
                if (!newManifest.getParts().containsKey(unknownEntry.getKey())) {
                    newManifest.getUnknown().put(unknownEntry.getKey(), unknownEntry.getValue());
                }
            }
        } catch (IOException ignored) {
            // Fresh workspace without a manifest yet - nothing to merge.
        }
        for (Map.Entry<String, JsonNode> entry : parts.entrySet()) {
            Path partFile = baseDirectory.resolve(defaultPartPath(entry.getKey()));
            PathUtils.createDirectories(partFile.getParent());
            mapper.writerWithDefaultPrettyPrinter().writeValue(partFile.toFile(), entry.getValue());
        }

        // The per-session ai-sessions parts are written with their own mapper
        // (the monolith mapper would drop the transcript): one file per
        // record under project/ai-sessions/. The session storage is
        // JIPipe-owned, so the writer also migrates the pre-split legacy
        // single-file part away and prunes the files of deleted sessions
        // (exactly the files of the current record set remain, so a saved
        // container never carries stale sessions).
        Path aiSessionsDir = baseDirectory.resolve("project/ai-sessions");
        java.util.Set<String> currentSessionFiles = new java.util.HashSet<>();
        for (AcpSessionRecord aiSession : aiSessions) {
            Path aiSessionsFile = baseDirectory.resolve(JIPipeAISessionsPart.sessionPartPath(aiSession.getId()));
            PathUtils.createDirectories(aiSessionsFile.getParent());
            Files.write(aiSessionsFile, JIPipeAISessionsPart.writeRecord(aiSession));
            currentSessionFiles.add(aiSessionsFile.getFileName().toString());
        }
        if (legacyAiSessionsPartClassified) {
            Files.deleteIfExists(baseDirectory.resolve(defaultPartPath(JIPipeAISessionsPart.PART_KEY)));
        }
        if (Files.isDirectory(aiSessionsDir)) {
            try (Stream<Path> orphans = Files.list(aiSessionsDir)) {
                for (Path orphan : orphans
                        .filter(p -> p.getFileName().toString().endsWith(".json"))
                        .filter(p -> !currentSessionFiles.contains(p.getFileName().toString()))
                        .toList()) {
                    Files.deleteIfExists(orphan);
                }
            }
        }

        // Write the manifest
        writeJson(baseDirectory.resolve(JIPipeXManifest.MANIFEST_FILE_NAME), newManifest.toJsonNode());
        this.manifest = newManifest;

        // Refresh the workspace state
        updateWorkspaceState(state -> {
            state.put("origin-path", "");
            state.put("origin-format", deriveOriginFormat());
            state.put("last-save", nowIso8601());
            state.put("dirty", false);
        });
    }

    @Override
    public void extractFromZip(Path zipFile, JIPipeProgressInfo progressInfo) throws IOException {
        PathUtils.createDirectories(baseDirectory);
        ArchiveUtils.decompressZipFile(zipFile, baseDirectory, progressInfo);
        this.manifest = null; // re-read the manifest from the extracted jipx.json
    }

    @Override
    public Map<String, JsonNode> readParts() throws IOException {
        ObjectMapper mapper = JsonUtils.getObjectMapper();
        Map<String, JsonNode> parts = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : getManifest().getParts().entrySet()) {
            String entryPath = entry.getKey();
            String partKey = entry.getValue();
            Path partFile = baseDirectory.resolve(entryPath);
            if (!Files.isRegularFile(partFile)) {
                throw new IOException("Corrupt JIPX container: listed part file '" + entryPath
                        + "' (part '" + partKey + "') is missing in " + baseDirectory);
            }
            parts.put(partKey, mapper.readTree(partFile.toFile()));
        }
        return parts;
    }

    @Override
    public void markSaved(Path originPath) throws IOException {
        updateWorkspaceState(state -> {
            state.put("last-save", nowIso8601());
            state.put("dirty", false);
            state.put("origin-path", originPath == null ? "" : originPath.toString());
        });
    }

    @Override
    public void markDirty() throws IOException {
        updateWorkspaceState(state -> state.put("dirty", true));
    }

    @Override
    public JIPipeXManifest getManifest() throws IOException {
        if (manifest == null) {
            Path manifestFile = baseDirectory.resolve(JIPipeXManifest.MANIFEST_FILE_NAME);
            if (!Files.isRegularFile(manifestFile)) {
                throw new IOException("Corrupt JIPX container: manifest '" + manifestFile + "' is missing");
            }
            manifest = JIPipeXManifest.fromJsonNode(JsonUtils.getObjectMapper().readTree(manifestFile.toFile()));
        }
        return manifest;
    }

    /**
     * Reads (or initializes) the {@code workspace.json} state, applies the
     * given update, and writes it back.
     */
    private void updateWorkspaceState(Consumer<ObjectNode> update) throws IOException {
        Path stateFile = baseDirectory.resolve(WORKSPACE_STATE_FILE_NAME);
        ObjectMapper mapper = JsonUtils.getObjectMapper();
        JsonNode existing = Files.isRegularFile(stateFile)
                ? mapper.readTree(stateFile.toFile())
                : mapper.createObjectNode();
        ObjectNode state = existing.isObject() ? (ObjectNode) existing : mapper.createObjectNode();
        if (!state.has("origin-path")) {
            state.put("origin-path", "");
        }
        if (!state.has("origin-format")) {
            state.put("origin-format", deriveOriginFormat());
        }
        if (!state.has("last-save")) {
            state.put("last-save", nowIso8601());
        }
        if (!state.has("dirty")) {
            state.put("dirty", false);
        }
        update.accept(state);
        writeJson(stateFile, state);
    }

    /**
     * The origin format of this workspace, derived from the project file
     * extension: {@code .jipx} → {@code "jipx"}, {@code .jip} →
     * {@code "jip"}, and - for projects without a project file yet (e.g.
     * freshly loaded legacy projects before their first save) - {@code
     * "jip"} as the fallback.
     */
    private String deriveOriginFormat() {
        Path projectFile = project == null ? null : project.getProjectFile();
        if (projectFile != null) {
            if (PathUtils.isJipxPath(projectFile)) {
                return "jipx";
            }
            if (PathUtils.isJipPath(projectFile)) {
                return "jip";
            }
        }
        return "jip";
    }
}
