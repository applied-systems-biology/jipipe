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
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * File-backed {@link JIPipeRunUploadStore}. A session lives at
 * {@code <storageRoot>/uploads/<uploadId>/} with its record in {@code session.json}, written
 * atomically like the job records (write temp, atomic move), so a crash during an update
 * leaves the previous state intact.
 * <p>
 * Zip uploads ({@code *.zip} names) are unpacked into the session directory verbatim: the
 * archive's internal layout is preserved and its entries become the stored files. The
 * unpacking is staged into a temporary directory first, so a rejected archive (a
 * zip-slip entry, a read error) leaves no partial content behind. {@code *.jip} project
 * archives are zip files by content but are stored verbatim - only names ending in
 * {@code .zip} are unpacked.
 */
public final class FileJIPipeRunUploadStore implements JIPipeRunUploadStore {

    private static final ObjectMapper MAPPER = JsonUtils.getObjectMapper();

    private final Path uploadsDirectory;

    public FileJIPipeRunUploadStore(Path storageRoot) {
        this.uploadsDirectory = storageRoot.resolve("uploads");
    }

    @Override
    public synchronized JIPipeRunUploadSession create() throws IOException {
        JIPipeRunUploadSession session = new JIPipeRunUploadSession(UUID.randomUUID().toString(),
                JIPipeRunUploadSession.State.OPEN, Instant.now(), List.of());
        Path directory = directoryOf(session.getId());
        Files.createDirectories(directory);
        save(session);
        return session;
    }

    @Override
    public synchronized JIPipeRunUploadSession addFile(String uploadId, String name, InputStream content)
            throws IOException {
        JIPipeRunInputArtifact.validateRelativeName(name);
        JIPipeRunUploadSession session = requireOpen(uploadId);
        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            session = unpackZip(session, name, content);
        } else {
            Path target = directoryOf(uploadId).resolve(name);
            Files.createDirectories(target.getParent());
            StoredDigest digest = copyWithDigest(content, target);
            session = session.withFiles(replaceByName(session.getFiles(),
                    new JIPipeRunUploadSession.StoredFile(name, digest.size(), digest.sha256())));
        }
        save(session);
        return session;
    }

    @Override
    public synchronized JIPipeRunUploadSession complete(String uploadId) throws IOException {
        JIPipeRunUploadSession session = find(uploadId).orElseThrow(() ->
                new IOException("Unknown upload session '" + uploadId + "'"));
        if (session.getState() == JIPipeRunUploadSession.State.COMPLETED) {
            return session;
        }
        JIPipeRunUploadSession completed = session.withState(JIPipeRunUploadSession.State.COMPLETED);
        save(completed);
        return completed;
    }

    @Override
    public Optional<JIPipeRunUploadSession> find(String uploadId) throws IOException {
        Path file = directoryOf(uploadId).resolve("session.json");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        return Optional.of(fromJson(MAPPER.readTree(Files.readAllBytes(file))));
    }

    @Override
    public List<JIPipeRunUploadSession> list() throws IOException {
        List<JIPipeRunUploadSession> sessions = new ArrayList<>();
        if (!Files.isDirectory(uploadsDirectory)) {
            return sessions;
        }
        try (var paths = Files.list(uploadsDirectory)) {
            for (Path directory : paths.filter(Files::isDirectory).toList()) {
                Path file = directory.resolve("session.json");
                if (Files.isRegularFile(file)) {
                    sessions.add(fromJson(MAPPER.readTree(Files.readAllBytes(file))));
                }
            }
        }
        sessions.sort(java.util.Comparator.comparing(JIPipeRunUploadSession::getCreatedAt));
        return sessions;
    }

    @Override
    public synchronized void delete(String uploadId) throws IOException {
        Path directory = directoryOf(uploadId);
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            List<Path> toDelete = new ArrayList<>(paths.toList());
            for (int i = toDelete.size() - 1; i >= 0; i--) {
                Files.deleteIfExists(toDelete.get(i));
            }
        }
    }

    // ===== internals =====

    private Path directoryOf(String uploadId) {
        return uploadsDirectory.resolve(uploadId);
    }

    private JIPipeRunUploadSession requireOpen(String uploadId) throws IOException {
        JIPipeRunUploadSession session = find(uploadId).orElseThrow(() ->
                new IOException("Unknown upload session '" + uploadId + "'"));
        if (session.getState() != JIPipeRunUploadSession.State.OPEN) {
            throw new IllegalStateException("Upload session '" + uploadId + "' is "
                    + session.getState() + " and does not accept files");
        }
        return session;
    }

    /**
     * Unpacks the zip into a staging directory inside the session, then moves the entries
     * into place; any failure discards the staging directory completely.
     */
    private JIPipeRunUploadSession unpackZip(JIPipeRunUploadSession session, String archiveName, InputStream content)
            throws IOException {
        Path sessionDirectory = directoryOf(session.getId());
        Path staging = sessionDirectory.resolve(".unpack-" + UUID.randomUUID());
        Map<String, JIPipeRunUploadSession.StoredFile> unpacked = new LinkedHashMap<>();
        try {
            Files.createDirectories(staging);
            try (ZipInputStream zip = new ZipInputStream(content)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String entryName = entry.getName();
                    JIPipeRunInputArtifact.validateRelativeName(entryName);
                    Path target = staging.resolve(entryName);
                    Files.createDirectories(target.getParent());
                    StoredDigest digest = copyWithDigest(zip, target);
                    unpacked.put(entryName, new JIPipeRunUploadSession.StoredFile(entryName,
                            digest.size(), digest.sha256()));
                    zip.closeEntry();
                }
            }
            // Committed: move the unpacked entries into the session, replacing earlier files.
            Map<String, JIPipeRunUploadSession.StoredFile> files = byName(session.getFiles());
            for (Map.Entry<String, JIPipeRunUploadSession.StoredFile> entry : unpacked.entrySet()) {
                Path source = staging.resolve(entry.getKey());
                Path target = sessionDirectory.resolve(entry.getKey());
                Files.createDirectories(target.getParent());
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
                files.put(entry.getKey(), entry.getValue());
            }
            return session.withFiles(List.copyOf(files.values()));
        } finally {
            deleteRecursively(staging);
        }
    }

    private static StoredDigest copyWithDigest(InputStream content, Path target) throws IOException {
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is not available", e);
        }
        // The caller owns `content` (it may be a ZipInputStream that must stay open for the
        // next entry), so only the file output is closed here.
        DigestInputStream digestStream = new DigestInputStream(content, sha256);
        long size = 0;
        try (var out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = digestStream.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                size += read;
            }
        }
        return new StoredDigest(size, HexFormat.of().formatHex(sha256.digest()));
    }

    private record StoredDigest(long size, String sha256) {
    }

    private static Map<String, JIPipeRunUploadSession.StoredFile> byName(List<JIPipeRunUploadSession.StoredFile> files) {
        Map<String, JIPipeRunUploadSession.StoredFile> map = new LinkedHashMap<>();
        for (JIPipeRunUploadSession.StoredFile file : files) {
            map.put(file.name(), file);
        }
        return map;
    }

    private static List<JIPipeRunUploadSession.StoredFile> replaceByName(List<JIPipeRunUploadSession.StoredFile> files,
                                                                         JIPipeRunUploadSession.StoredFile file) {
        Map<String, JIPipeRunUploadSession.StoredFile> map = byName(files);
        map.put(file.name(), file);
        return List.copyOf(map.values());
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            List<Path> toDelete = new ArrayList<>(paths.toList());
            for (int i = toDelete.size() - 1; i >= 0; i--) {
                Files.deleteIfExists(toDelete.get(i));
            }
        }
    }

    // ===== persistence (same atomic-write pattern as the job store) =====

    private void save(JIPipeRunUploadSession session) throws IOException {
        Path file = directoryOf(session.getId()).resolve("session.json");
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + UUID.randomUUID());
        Files.writeString(temp, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(toJson(session)));
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static ObjectNode toJson(JIPipeRunUploadSession session) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", session.getId());
        node.put("state", session.getState().name());
        node.put("created-at", session.getCreatedAt().toString());
        ArrayNode files = node.putArray("files");
        for (JIPipeRunUploadSession.StoredFile file : session.getFiles()) {
            ObjectNode entry = files.addObject();
            entry.put("name", file.name());
            entry.put("size", file.size());
            entry.put("sha256", file.sha256());
        }
        return node;
    }

    private static JIPipeRunUploadSession fromJson(JsonNode node) {
        List<JIPipeRunUploadSession.StoredFile> files = new ArrayList<>();
        for (JsonNode file : node.path("files")) {
            files.add(new JIPipeRunUploadSession.StoredFile(file.path("name").asText(),
                    file.path("size").asLong(0), file.path("sha256").asText(null)));
        }
        return new JIPipeRunUploadSession(node.path("id").asText(),
                JIPipeRunUploadSession.State.valueOf(node.path("state").asText("OPEN")),
                Instant.parse(node.path("created-at").asText()), files);
    }
}
