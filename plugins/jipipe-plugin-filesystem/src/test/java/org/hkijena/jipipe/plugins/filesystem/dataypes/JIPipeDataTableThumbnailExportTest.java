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

package org.hkijena.jipipe.plugins.filesystem.dataypes;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.JIPipeDataThumbnailsMetadata;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.data.storage.JIPipeFileSystemReadDataStorage;
import org.hkijena.jipipe.api.data.storage.JIPipeFileSystemWriteDataStorage;
import org.hkijena.jipipe.api.data.storage.JIPipeReadDataStorage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests that {@link JIPipeDataTable#exportData} writes thumbnails
 * synchronously: when the export returns, every thumbnail referenced by a
 * thumbnails.json exists in the export directory.
 *
 * <p>Thumbnail rendering used to be scheduled fire-and-forget on the event
 * dispatch thread, which raced with callers that delete or move the export
 * directory (flaky {@code @TempDir} cleanup in
 * {@code ImportDataTableArchiveTest}, GitLab job 12441, GitHub run
 * 128155666767) and could ship exports whose thumbnails.json referenced
 * files that were not yet written.</p>
 */
class JIPipeDataTableThumbnailExportTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    @Test
    void exportDataWritesThumbnailsSynchronously(@TempDir Path workDir) throws IOException {
        Path payloadA = workDir.resolve("payload-a.txt");
        Path payloadB = workDir.resolve("payload-b.txt");
        Files.writeString(payloadA, "a");
        Files.writeString(payloadB, "b");

        JIPipeDataTable table = new JIPipeDataTable(FileData.class);
        table.addData(new FileData(payloadA), new JIPipeProgressInfo());
        table.addData(new FileData(payloadB), new JIPipeProgressInfo());

        Path exportDir = workDir.resolve("export");
        table.exportData(new JIPipeFileSystemWriteDataStorage(JIPipeProgressInfo.SILENT, exportDir), JIPipeProgressInfo.SILENT);

        try (JIPipeReadDataStorage storage = new JIPipeFileSystemReadDataStorage(JIPipeProgressInfo.SILENT, exportDir)) {
            for (int row = 0; row < 2; row++) {
                Path thumbnailDir = exportDir.resolve("thumbnail").resolve("" + row);
                Path metadataFile = thumbnailDir.resolve("thumbnails.json");
                assertTrue(Files.isRegularFile(metadataFile),
                        "thumbnails.json must be written synchronously for row " + row);
                JIPipeDataThumbnailsMetadata metadata = storage.readJSON(exportDir.relativize(metadataFile), JIPipeDataThumbnailsMetadata.class);
                assertFalse(metadata.getThumbnails().isEmpty(),
                        "thumbnails.json must reference at least one thumbnail for row " + row);
                for (JIPipeDataThumbnailsMetadata.Thumbnail thumbnail : metadata.getThumbnails()) {
                    Path imageFile = thumbnailDir.resolve(thumbnail.getImageFile());
                    assertTrue(Files.isRegularFile(imageFile) && Files.size(imageFile) > 0,
                            "thumbnail image " + thumbnail.getImageFile() + " must exist and be non-empty for row " + row);
                }
            }
        }
    }
}
