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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the upload session store: session lifecycle, relative name validation,
 * sha256 bookkeeping, zip bundle unpacking (verbatim layout, zip-slip protection), and the
 * manager's submit-time materialization from a completed session.
 */
class JIPipeRunUploadTests {

    @TempDir
    Path storage;

    private static ByteArrayInputStream content(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Executor that succeeds without touching the project (materialization is what is under test).
     */
    private static class FakeExecutor implements JIPipeRunJobExecutor {
        @Override
        public JIPipeRunJobOutcome execute(JIPipeRunJob job, Path jobDir) {
            return JIPipeRunJobOutcome.success("u");
        }

        @Override
        public List<JIPipeRunOutputArtifact> listArtifacts(JIPipeRunJob job, Path jobDir) {
            return List.of();
        }
    }

    private static void writeZip(Path file, java.util.Map<String, String> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    // ===== store lifecycle =====

    @Test
    void createdSessionIsOpenWithServerAssignedId() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession session = store.create();

        assertFalse(session.getId().isBlank());
        assertEquals(JIPipeRunUploadSession.State.OPEN, session.getState());
        assertTrue(Files.isDirectory(storage.resolve("uploads").resolve(session.getId())));
        assertTrue(store.find(session.getId()).isPresent());
    }

    @Test
    void addFileStoresAtRelativeNameAndRecordsSizeAndChecksum() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession session = store.create();
        store.addFile(session.getId(), "raw/sub/a.png", content("image-data"));

        JIPipeRunUploadSession updated = store.find(session.getId()).orElseThrow();
        assertEquals(1, updated.getFiles().size());
        assertEquals("raw/sub/a.png", updated.getFiles().get(0).name());
        assertEquals(10, updated.getFiles().get(0).size());
        assertNotNull(updated.getFiles().get(0).sha256());
        assertTrue(Files.isRegularFile(storage.resolve("uploads").resolve(session.getId())
                .resolve("raw").resolve("sub").resolve("a.png")));
    }

    @Test
    void addFileRejectsTraversalAndAbsoluteNames() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession session = store.create();
        for (String bad : List.of("../evil.txt", "/abs.txt", "a\\b.txt", "", ".", "..", "a//b.txt", "a/./b.txt")) {
            assertThrows(IllegalArgumentException.class, () -> store.addFile(session.getId(), bad, content("x")),
                    "name '" + bad + "' must be rejected");
        }
        assertFalse(Files.exists(storage.resolve("evil.txt")));
    }

    @Test
    void addFileAfterCompleteIsRejected() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession session = store.create();
        store.addFile(session.getId(), "proj.jip", content("{}"));
        store.complete(session.getId());

        assertThrows(IllegalStateException.class, () -> store.addFile(session.getId(), "late.txt", content("x")));
    }

    @Test
    void completeIsIdempotentAndFindPersistsAcrossStoreInstances() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession session = store.create();
        store.addFile(session.getId(), "proj.jip", content("{}"));

        JIPipeRunUploadSession completed = store.complete(session.getId());
        assertEquals(JIPipeRunUploadSession.State.COMPLETED, completed.getState());
        assertEquals(completed, store.complete(session.getId()), "second complete is a no-op");

        // A fresh store instance (server restart) reads the same session.
        assertEquals(completed, new FileJIPipeRunUploadStore(storage).find(session.getId()).orElseThrow());
    }

    @Test
    void zipUploadIsUnpackedVerbatimAndZipSlipIsRejected() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession session = store.create();
        Path zip = storage.resolve("bundle.zip");
        writeZip(zip, java.util.Map.of(
                "project.jip", "{}",
                "raw/a.png", "image-a",
                "raw/sub/b.png", "image-b"));

        JIPipeRunUploadSession updated;
        try (var in = Files.newInputStream(zip)) {
            updated = store.addFile(session.getId(), "bundle.zip", in);
        }

        // Unpacked verbatim; the archive itself is not kept.
        List<String> names = updated.getFiles().stream().map(JIPipeRunUploadSession.StoredFile::name).sorted().toList();
        assertEquals(List.of("project.jip", "raw/a.png", "raw/sub/b.png"), names);
        assertTrue(Files.isRegularFile(storage.resolve("uploads").resolve(session.getId()).resolve("project.jip")));
        assertTrue(Files.isRegularFile(storage.resolve("uploads").resolve(session.getId()).resolve("raw").resolve("a.png")));
        assertFalse(Files.exists(storage.resolve("uploads").resolve(session.getId()).resolve("bundle.zip")));

        // A zip-slip entry must be rejected without unpacking the whole archive.
        JIPipeRunUploadSession slip = store.create();
        Path evil = storage.resolve("evil.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(evil))) {
            out.putNextEntry(new ZipEntry("good.txt"));
            out.write("fine".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("../escape.txt"));
            out.write("bad".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        try (var in = Files.newInputStream(evil)) {
            assertThrows(IllegalArgumentException.class, () -> store.addFile(slip.getId(), "evil.zip", in));
        }
        assertFalse(Files.exists(storage.resolve("escape.txt")),
                "a zip entry must not escape the session directory");
        assertFalse(Files.exists(storage.resolve("uploads").resolve(slip.getId()).resolve("good.txt")),
                "a rejected zip must not be half-unpacked");
    }

    @Test
    void deleteRemovesTheSessionDirectory() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession session = store.create();
        store.addFile(session.getId(), "proj.jip", content("{}"));

        store.delete(session.getId());

        assertTrue(store.find(session.getId()).isEmpty());
        assertFalse(Files.exists(storage.resolve("uploads").resolve(session.getId())));
    }

    @Test
    void deletingAnUnknownSessionIsNotAnError() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        store.delete("no-such-session");
    }

    // ===== manager integration =====

    @Test
    void managerMaterializesProjectAndInputsFromCompletedUpload() throws Exception {        FileJIPipeRunUploadStore uploads = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession projectSession = uploads.create();
        uploads.addFile(projectSession.getId(), "project.jip", content("{}"));
        uploads.complete(projectSession.getId());
        JIPipeRunUploadSession inputSession = uploads.create();
        uploads.addFile(inputSession.getId(), "blobs.png", content("image-data"));
        uploads.complete(inputSession.getId());

        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, new FakeExecutor(), 1);
        JIPipeRunRequest request = JIPipeRunRequest
                .builder(JIPipeRunProjectSource.forUpload(projectSession.getId()))
                .input(JIPipeRunInputArtifact.fromUpload("blobs.png", inputSession.getId()))
                .build();

        JIPipeRunJob job = manager.submit(request, null);
        Path projectDir = manager.getJobDirectory(job.getId()).resolve("project");
        assertTrue(Files.isRegularFile(projectDir.resolve("project.jip")), "project materialized from upload");
        assertTrue(Files.isRegularFile(projectDir.resolve("blobs.png")), "input materialized from upload");
        assertEquals("{}", Files.readString(projectDir.resolve("project.jip")).trim());

        // Let the worker settle before the temp directory is cleaned up.
        long deadline = System.currentTimeMillis() + 30_000;
        while (!manager.get(job.getId()).getState().isTerminal()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("job did not finish in time");
            }
            Thread.sleep(10);
        }
        manager.close();
    }

    @Test
    void managerRejectsSubmitWithOpenUploadSession() throws Exception {
        FileJIPipeRunUploadStore uploads = new FileJIPipeRunUploadStore(storage);
        JIPipeRunUploadSession session = uploads.create();
        uploads.addFile(session.getId(), "project.jip", content("{}"));

        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, new FakeExecutor(), 1);
        JIPipeRunRequest request = JIPipeRunRequest.builder(JIPipeRunProjectSource.forUpload(session.getId())).build();

        assertThrows(IOException.class, () -> manager.submit(request, null),
                "an OPEN session must not be referenceable");
    }

    @Test
    void managerRejectsSubmitWithUnknownUploadSession() {
        JIPipeRunJobManager manager = new JIPipeRunJobManager(storage, new FakeExecutor(), 1);
        JIPipeRunRequest request = JIPipeRunRequest.builder(JIPipeRunProjectSource.forUpload("no-such-upload")).build();

        assertThrows(IOException.class, () -> manager.submit(request, null));
    }

    private static void assertNotNull(Object value) {
        assertTrue(value != null);
    }

    @Test
    void uploadIdsAreUnique() throws IOException {
        FileJIPipeRunUploadStore store = new FileJIPipeRunUploadStore(storage);
        assertNotEquals(store.create().getId(), store.create().getId());
    }
}
