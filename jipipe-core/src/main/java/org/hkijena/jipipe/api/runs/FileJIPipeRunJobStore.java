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

package org.hkijena.jipipe.api.runs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * File-backed {@link JIPipeRunJobStore}. Each job record is
 * {@code <storageRoot>/jobs/<jobId>/job.json}, written atomically through a temp file and an
 * atomic move, so a crash during a write leaves the previous record intact.
 * <p>
 * The JSON shape is stable (\{@link JIPipeRunJob#SCHEMA_VERSION\}) and deliberately flat and
 * explicit instead of reflective, so a future protocol revision can read old records without
 * the record class having to deserialize itself.
 */
public final class FileJIPipeRunJobStore implements JIPipeRunJobStore {

    private static final ObjectMapper MAPPER = JsonUtils.getObjectMapper();

    private final Path jobsDirectory;

    /**
     * @param storageRoot the server storage root; the store uses its {@code jobs} subdirectory
     */
    public FileJIPipeRunJobStore(Path storageRoot) {
        this.jobsDirectory = storageRoot.resolve("jobs");
    }

    public Path getJobDirectory(String jobId) {
        return jobsDirectory.resolve(jobId);
    }

    private Path recordFile(String jobId) {
        return getJobDirectory(jobId).resolve("job.json");
    }

    @Override
    public void save(JIPipeRunJob job) throws IOException {
        Path file = recordFile(job.getId());
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + UUID.randomUUID());
        Files.writeString(temp, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(toJson(job)));
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override
    public JIPipeRunJob load(String jobId) throws IOException {
        Path file = recordFile(jobId);
        if (!Files.exists(file)) {
            return null;
        }
        return fromJson(MAPPER.readTree(Files.readAllBytes(file)));
    }

    @Override
    public List<JIPipeRunJob> loadAll() throws IOException {
        List<JIPipeRunJob> result = new ArrayList<>();
        if (!Files.isDirectory(jobsDirectory)) {
            return result;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(jobsDirectory)) {
            for (Path jobDir : stream) {
                Path file = jobDir.resolve("job.json");
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                try {
                    result.add(fromJson(MAPPER.readTree(Files.readAllBytes(file))));
                } catch (IOException | RuntimeException ignored) {
                    // A corrupt record must not prevent the other jobs from loading; the
                    // manager logs unreadable directories at startup.
                }
            }
        }
        return result;
    }

    @Override
    public void delete(String jobId) throws IOException {
        Path jobDir = getJobDirectory(jobId);
        if (!Files.exists(jobDir)) {
            return;
        }
        try (var paths = Files.walk(jobDir)) {
            List<Path> toDelete = new ArrayList<>(paths.toList());
            for (int i = toDelete.size() - 1; i >= 0; i--) {
                Files.deleteIfExists(toDelete.get(i));
            }
        }
    }

    private static ObjectNode toJson(JIPipeRunJob job) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("schema-version", job.getSchemaVersion());
        node.put("id", job.getId());
        node.put("state", job.getState().name());
        node.put("created-at", job.getCreatedAt().toString());
        node.put("started-at", job.getStartedAt() == null ? null : job.getStartedAt().toString());
        node.put("finished-at", job.getFinishedAt() == null ? null : job.getFinishedAt().toString());
        node.put("failure", job.getFailure());
        node.put("cancel-requested", job.isCancelRequested());

        ObjectNode request = node.putObject("request");
        ObjectNode source = request.putObject("project");
        source.put("kind", job.getRequest().getProject().getKind().name());
        source.put("path", job.getRequest().getProject().getPath() == null
                ? null : job.getRequest().getProject().getPath().toString());
        source.put("upload-id", job.getRequest().getProject().getUploadId());
        putStringMap(request.putObject("parameters"), job.getRequest().getParameters());
        putStringMap(request.putObject("user-paths"), job.getRequest().getUserPaths());
        putStringMap(request.putObject("labels"), job.getRequest().getLabels());
        request.put("num-threads", job.getRequest().getNumThreads());
        request.put("store-to-disk", job.getRequest().getStoreToDisk().name());
        ArrayNode inputs = request.putArray("inputs");
        for (JIPipeRunInputArtifact input : job.getRequest().getInputs()) {
            ObjectNode in = inputs.addObject();
            in.put("name", input.getName());
            in.put("source-path", input.getSourcePath());
            in.put("source-upload-id", input.getSourceUploadId());
            putStringMap(in.putObject("metadata"), input.getMetadata());
        }

        if (job.getResult() != null) {
            ObjectNode result = node.putObject("result");
            result.put("run-uuid", job.getResult().getRunUuid());
            result.put("failure", job.getResult().getFailure());
            ArrayNode artifacts = result.putArray("artifacts");
            for (JIPipeRunOutputArtifact artifact : job.getResult().getArtifacts()) {
                ObjectNode a = artifacts.addObject();
                a.put("id", artifact.getId());
                a.put("name", artifact.getName());
                a.put("kind", artifact.getKind());
                a.put("size", artifact.getSize());
                a.put("sha256", artifact.getSha256());
            }
        }
        return node;
    }

    private static JIPipeRunJob fromJson(JsonNode node) throws IOException {
        int schemaVersion = node.path("schema-version").asInt(JIPipeRunJob.SCHEMA_VERSION);
        if (schemaVersion > JIPipeRunJob.SCHEMA_VERSION) {
            throw new IOException("Job record schema version " + schemaVersion
                    + " is newer than this JIPipe build supports (" + JIPipeRunJob.SCHEMA_VERSION + ")");
        }
        JIPipeRunRequest.Builder requestBuilder;
        JsonNode request = node.path("request");
        JsonNode source = request.path("project");
        JIPipeRunProjectSourceKind kind = JIPipeRunProjectSourceKind.valueOf(source.path("kind").asText("PATH"));
        if (kind == JIPipeRunProjectSourceKind.PATH) {
            requestBuilder = JIPipeRunRequest.builder(JIPipeRunProjectSource.forPath(Path.of(source.path("path").asText())));
        } else {
            requestBuilder = JIPipeRunRequest.builder(JIPipeRunProjectSource.forUpload(source.path("upload-id").asText()));
        }
        requestBuilder.parameters(readStringMap(request.path("parameters")));
        readStringMap(request.path("user-paths")).forEach(requestBuilder::userPath);
        readStringMap(request.path("labels")).forEach(requestBuilder::label);
        requestBuilder.numThreads(request.path("num-threads").asInt(1));
        requestBuilder.storeToDisk(JIPipeRunStoreToDisk.valueOf(request.path("store-to-disk").asText("NONE")));
        for (JsonNode in : request.path("inputs")) {
            if (in.hasNonNull("source-upload-id")) {
                requestBuilder.input(JIPipeRunInputArtifact.fromUpload(in.path("name").asText(),
                        in.path("source-upload-id").asText()));
            } else {
                requestBuilder.input(JIPipeRunInputArtifact.fromPath(in.path("name").asText(),
                        in.path("source-path").asText()));
            }
        }

        JIPipeRunResult result = null;
        if (node.hasNonNull("result")) {
            JsonNode r = node.get("result");
            List<JIPipeRunOutputArtifact> artifacts = new ArrayList<>();
            for (JsonNode a : r.path("artifacts")) {
                artifacts.add(new JIPipeRunOutputArtifact(a.path("id").asText(), a.path("name").asText(),
                        a.path("kind").asText("other"), a.path("size").asLong(0), a.path("sha256").asText(null)));
            }
            result = new JIPipeRunResult(r.path("run-uuid").asText(null), artifacts, r.path("failure").asText(null));
        }

        return JIPipeRunJob.restore(node.path("id").asText(),
                schemaVersion,
                JIPipeRunJobState.valueOf(node.path("state").asText()),
                requestBuilder.build(),
                Instant.parse(node.path("created-at").asText()),
                node.hasNonNull("started-at") ? Instant.parse(node.path("started-at").asText()) : null,
                node.hasNonNull("finished-at") ? Instant.parse(node.path("finished-at").asText()) : null,
                result,
                node.path("failure").asText(null),
                node.path("cancel-requested").asBoolean(false));
    }

    private static void putStringMap(ObjectNode node, java.util.Map<String, String> map) {
        map.forEach(node::put);
    }

    private static java.util.Map<String, String> readStringMap(JsonNode node) {
        java.util.Map<String, String> result = new java.util.TreeMap<>();
        if (node != null && node.isObject()) {
            node.fields().forEachRemaining(entry -> result.put(entry.getKey(), entry.getValue().asText()));
        }
        return result;
    }
}