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

package org.hkijena.jipipe.plugins.settings.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeWorkbench;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.service.components.JIPipeApplicationSettingsServiceComponent;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationSettingsSheetCategory;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationsSettingsSheet;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.plugins.parameters.library.filesystem.FileChooserBookmarkList;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Settings concerning file dialogs
 */
public class JIPipeFileChooserApplicationSettings extends JIPipeDefaultApplicationsSettingsSheet {

    private static final Logger LOGGER = LoggerFactory.getLogger(JIPipeFileChooserApplicationSettings.class);

    public static String ID = "org.hkijena.jipipe:file-chooser";
    private FileChooserType fileChooserType = FileChooserType.ModernNative;
    private FileChooserType fallbackFileChooserType = FileChooserType.Advanced;
    private boolean askOnNativePathSelect = true;
    private Path lastProjectsDirectory;
    private Path lastParametersDirectory;
    private Path lastDataDirectory;
    private Path lastExternalDirectory;
    private boolean addFileExtension = true;
    private boolean useLegacyDataExportPathChooser = false;
    private boolean fileChooserDefaultMigrated = false;

    private FileChooserBookmarkList bookmarks = new FileChooserBookmarkList();

    public static JIPipeFileChooserApplicationSettings getInstance() {
        return JIPipe.getSettings().getById(ID, JIPipeFileChooserApplicationSettings.class);
    }

    public static String getID() {
        return ID;
    }

    public static void setID(String ID) {
        JIPipeFileChooserApplicationSettings.ID = ID;
    }

    @SetJIPipeDocumentation(name = "Use legacy data exporter path chooser", description = "If enabled, use the older JIPipe 5.x data exporter path chooser")
    @JIPipeParameter("use-legacy-data-export-path-chooser")
    public boolean isUseLegacyDataExportPathChooser() {
        return useLegacyDataExportPathChooser;
    }

    @JIPipeParameter("use-legacy-data-export-path-chooser")
    public void setUseLegacyDataExportPathChooser(boolean useLegacyDataExportPathChooser) {
        this.useLegacyDataExportPathChooser = useLegacyDataExportPathChooser;
    }

    @SetJIPipeDocumentation(name = "OS dialogs: ask on path select", description = "If the 'Prefer OS dialogs' option is selected and a path (i.e. file or directory) is opened/saved," +
            " ask about the path type instead of falling back to the non-native file dialog.")
    @JIPipeParameter("ask-on-native-path-select")
    public boolean isAskOnNativePathSelect() {
        return askOnNativePathSelect;
    }

    @JIPipeParameter("ask-on-native-path-select")
    public void setAskOnNativePathSelect(boolean askOnNativePathSelect) {
        this.askOnNativePathSelect = askOnNativePathSelect;
    }

    @SetJIPipeDocumentation(name = "Bookmarks", description = "Bookmarks used by the advanced file dialog")
    @JIPipeParameter("bookmarks-v2")
    public FileChooserBookmarkList getBookmarks() {
        return bookmarks;
    }

    @JIPipeParameter("bookmarks-v2")
    public void setBookmarks(FileChooserBookmarkList bookmarks) {
        this.bookmarks = bookmarks;
    }

    @SetJIPipeDocumentation(name = "File dialog design", description = "Determines which file dialog type is used within JIPipe. " +
            "<ul>" +
            "<li>ModernNative: Attempts to use native Windows/macOS/Linux dialogs. Otherwise falls back to the fallback chooser.</li>" +
            "<li>Advanced: A dialog that extends Java's standard dialog by modern features.</li>" +
            "<li>Standard: The standard platform-independent file dialog provided by Java.</li>" +
            "<li>Native: Use the operating system's native dialog (GTK on Linux). Can cause issues depending on the operating system.</li>" +
            "</ul>")
    @JIPipeParameter("file-chooser-type-v2")
    public FileChooserType getFileChooserType() {
        return fileChooserType;
    }

    @JIPipeParameter("file-chooser-type-v2")
    public void setFileChooserType(FileChooserType fileChooserType) {
        this.fileChooserType = fileChooserType;
    }

    @SetJIPipeDocumentation(name = "File chooser default migrated",
            description = "Internal marker of the one-time migration of the stale persisted " +
                    "file dialog default (#1471); not shown in the settings UI")
    @JIPipeParameter(value = "file-chooser-default-migrated", hidden = true)
    public boolean isFileChooserDefaultMigrated() {
        return fileChooserDefaultMigrated;
    }

    @JIPipeParameter(value = "file-chooser-default-migrated", hidden = true)
    public void setFileChooserDefaultMigrated(boolean fileChooserDefaultMigrated) {
        this.fileChooserDefaultMigrated = fileChooserDefaultMigrated;
    }

    /**
     * The one-time migration of the stale persisted file dialog default (#1471):
     * {@code file-chooser-type-v2} shipped with the default
     * {@link FileChooserType#Advanced} (2025-09-24) and the default changed to
     * {@link FileChooserType#ModernNative} (2025-10-07). A profile that saved
     * its settings while the old default applied carries
     * {@code "Advanced"} in this block forever, so the new default never
     * reaches it.
     * <p>
     * Given the file chooser block as persisted ({@code sheet:org.hkijena.jipipe:file-chooser}),
     * this rewrites the historical default {@code "Advanced"} to
     * {@code "ModernNative"} exactly once, guarded by the persisted marker
     * {@code file-chooser-default-migrated}: when the marker is absent or
     * false and the stored type is {@code "Advanced"}, the type becomes
     * {@code "ModernNative"}; whenever the marker is absent or false, it is
     * set to true (in all other cases the block is returned as a deep copy,
     * so a deliberate user choice of {@code "Advanced"} made after the
     * migration is never touched).
     * <p>
     * Public and pure to be feedable by the migration test with synthetic
     * blocks; the production hook ({@link #migrateStaleDefault()}) applies it
     * to the on-disk block.
     * Fail-closed: an input that is not an object (a corrupt profile) is
     * normalized to a marker-only block instead of throwing, and a malformed
     * stored type is left as is (only the exact string
     * {@code "Advanced"} is rewritten).
     *
     * @param sheetBlock the persisted file chooser block of the settings
     *                   document (may be {@code null} for an absent block)
     * @return the migrated block (a deep copy; never the input instance)
     */
    public static ObjectNode migrateStaleFileChooserDefault(JsonNode sheetBlock) {
        ObjectNode result = sheetBlock instanceof ObjectNode objectNode
                ? (ObjectNode) objectNode.deepCopy()
                : JsonUtils.getObjectMapper().createObjectNode();
        boolean markerSet = result.path("file-chooser-default-migrated").asBoolean(false);
        if (!markerSet) {
            JsonNode storedType = result.get("file-chooser-type-v2");
            if (storedType != null && storedType.isTextual() && "Advanced".equals(storedType.asText())) {
                result.put("file-chooser-type-v2", FileChooserType.ModernNative.name());
            }
            result.put("file-chooser-default-migrated", true);
        }
        return result;
    }

    /**
     * Applies {@link #migrateStaleFileChooserDefault(JsonNode)} to the
     * on-disk file chooser block and writes the result back into the live
     * APPLICATION settings document. This must run <em>after</em> the first
     * settings load (the block only exists in the document then) and before
     * any UI reads the settings; it is a no-op when the migration already ran
     * (marker present) or nothing changed, so a fresh installation never
     * sees it. The written marker (plus the rewritten type) persists with the
     * next settings save, exactly like the persisted flag
     * {@code agent-terms-accepted} of the AI settings.
     * <p>
     * Writing the block through the document fires the sheet bridge's
     * document listener, which applies the migrated values into the
     * registered sheet instance.
     */
    public void migrateStaleDefault() {
        try {
            JsonNode rawSheets = JIPipeApplicationSettingsServiceComponent.getRawSheetsNode();
            JsonNode onDisk = rawSheets == null ? null : rawSheets.path(ID);
            ObjectNode migrated = migrateStaleFileChooserDefault(onDisk);
            if (onDisk instanceof ObjectNode objectNode && objectNode.equals(migrated)) {
                return; // nothing to migrate (marker already set, or no block)
            }
            // The live document is the single source of truth the sheet bridge
            // syncs from: write the migrated block into it. A fresh
            // installation has an empty block here (seeded from the defaults);
            // the merge keeps every key the sheet already owns and only adds
            // or rewrites the migrated ones.
            var document = JIPipe.getSettingsService().document(SettingsScope.APPLICATION);
            var existing = document.getBlock("sheet:" + ID);
            ObjectNode block = existing instanceof ObjectNode objectNode
                    ? (ObjectNode) objectNode.deepCopy()
                    : JsonUtils.getObjectMapper().createObjectNode();
            block.setAll(migrated);
            document.setBlock("sheet:" + ID, block);
            LOGGER.debug("Applied the file chooser default migration to the application settings document");
        } catch (RuntimeException e) {
            // Fail-closed: a migration failure must not block startup. The
            // marker stays false, so the migration retries on the next start.
            LOGGER.warn("Could not apply the file chooser default migration", e);
        }
    }

    /**
     * Gets the last directory by key
     *
     * @param workbench the workbench (can be null)
     * @param key       the key
     * @return the last path or Paths.get() (home directory)
     */
    public Path getLastDirectoryBy(JIPipeWorkbench workbench, LastDirectoryKey key) {
        Path result = switch (key) {
            case Data -> getLastDataDirectory();
            case External -> getLastExternalDirectory();
            case Projects -> getLastProjectsDirectory();
            default -> getLastParametersDirectory();
        };
        if (workbench != null && workbench.getProject() != null && workbench.getProject().getWorkDirectory() != null && result.equals(Paths.get("").toAbsolutePath())) {
            result = workbench.getProject().getWorkDirectory();
        }
        if (result.toString().isEmpty() || result.equals(Paths.get("").toAbsolutePath())) {
            // Go to user.home
            result = PathUtils.getHomeDirectory();
        }
        if (Files.exists(result) && !Files.isDirectory(result)) {
            try {
                result = Paths.get(result.toString()).getParent();
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    /**
     * Sets the last directory according to the key
     *
     * @param key           the key
     * @param lastDirectory directory or file
     */
    public void setLastDirectoryBy(LastDirectoryKey key, Path lastDirectory) {
        if (Files.exists(lastDirectory) && !Files.isDirectory(lastDirectory)) {
            try {
                lastDirectory = Paths.get(lastDirectory.toString()).getParent();
            } catch (Exception ignored) {
            }
        }
        if (Files.isRegularFile(lastDirectory))
            lastDirectory = lastDirectory.getParent();
        switch (key) {
            case Projects:
                setLastProjectsDirectory(lastDirectory);
                break;
            case External:
                setLastExternalDirectory(lastDirectory);
                break;
            case Data:
                setLastDataDirectory(lastDirectory);
                break;
            default:
                setLastParametersDirectory(lastDirectory);
                break;
        }
        JIPipe.autoSaveSettings();
    }

    @SetJIPipeDocumentation(name = "Last external directory", description = "The file chooser will open in this folder when selecting external utilities.")
    @JIPipeParameter("last-external-directory")
    public Path getLastExternalDirectory() {
        if (lastExternalDirectory == null)
            lastExternalDirectory = Paths.get("").toAbsolutePath();
        return lastExternalDirectory;
    }

    @JIPipeParameter("last-external-directory")
    public void setLastExternalDirectory(Path lastExternalDirectory) {
        this.lastExternalDirectory = lastExternalDirectory;
    }

    @SetJIPipeDocumentation(name = "Last projects directory", description = "The file chooser will open in this folder when opening a project.")
    @JIPipeParameter("last-projects-directory")
    public Path getLastProjectsDirectory() {
        if (lastProjectsDirectory == null)
            lastProjectsDirectory = Paths.get("").toAbsolutePath();
        return lastProjectsDirectory;
    }

    @JIPipeParameter("last-projects-directory")
    public void setLastProjectsDirectory(Path lastProjectsDirectory) {
        if (!Files.isDirectory(lastProjectsDirectory)) {
            lastProjectsDirectory = lastProjectsDirectory.getParent();
        }
        this.lastProjectsDirectory = lastProjectsDirectory;

    }

    @SetJIPipeDocumentation(name = "Last directory", description = "The file chooser will open in this folder when changing a parameter.")
    @JIPipeParameter("last-parameters-directory")
    public Path getLastParametersDirectory() {
        if (lastParametersDirectory == null)
            lastParametersDirectory = Paths.get("").toAbsolutePath();
        return lastParametersDirectory;
    }

    @JIPipeParameter("last-parameters-directory")
    public void setLastParametersDirectory(Path lastParametersDirectory) {
        if (!Files.isDirectory(lastParametersDirectory)) {
            lastParametersDirectory = lastParametersDirectory.getParent();
        }
        this.lastParametersDirectory = lastParametersDirectory;

    }

    @SetJIPipeDocumentation(name = "Last data directory", description = "The file chooser will open in this folder when asking for data.")
    @JIPipeParameter("last-data-directory")
    public Path getLastDataDirectory() {
        if (lastDataDirectory == null)
            lastDataDirectory = Paths.get("").toAbsolutePath();
        return lastDataDirectory;
    }

    @JIPipeParameter("last-data-directory")
    public void setLastDataDirectory(Path lastDataDirectory) {
        if (!Files.isDirectory(lastDataDirectory)) {
            lastDataDirectory = lastDataDirectory.getParent();
        }
        this.lastDataDirectory = lastDataDirectory;

    }

    @SetJIPipeDocumentation(name = "Automatically add file extensions", description = "If enabled, appropriate file extensions are automatically added (e.g. .json for projects) on saving a file if they are not present.")
    @JIPipeParameter("add-file-extension")
    public boolean isAddFileExtension() {
        return addFileExtension;
    }

    @JIPipeParameter("add-file-extension")
    public void setAddFileExtension(boolean addFileExtension) {
        this.addFileExtension = addFileExtension;
    }

    @Override
    public JIPipeDefaultApplicationSettingsSheetCategory getDefaultCategory() {
        return JIPipeDefaultApplicationSettingsSheetCategory.UI;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public Icon getIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/quickopen-file.png");
    }

    @Override
    public String getName() {
        return "File chooser";
    }

    @Override
    public String getDescription() {
        return "Allows to change the open/save dialogs";
    }

    @SetJIPipeDocumentation(name = "File dialog design (fallback)", description = "Determines which file dialog type is used within JIPipe if the first choice fails (only ModernNative). " +
            "<ul>" +
            "<li>ModernNative: Not supported and will act like 'Advanced'</li>" +
            "<li>Advanced: A dialog that extends Java's standard dialog by modern features.</li>" +
            "<li>Standard: The standard platform-independent file dialog provided by Java.</li>" +
            "<li>Native: Use the operating system's native dialog (GTK on Linux). Can cause issues depending on the operating system.</li>" +
            "</ul>")
    @JIPipeParameter("file-chooser-type-fallback")
    public FileChooserType getFallbackFileChooserType() {
        return fallbackFileChooserType;
    }

    @JIPipeParameter("file-chooser-type-fallback")
    public void setFallbackFileChooserType(FileChooserType fallbackFileChooserType) {
        this.fallbackFileChooserType = fallbackFileChooserType;
    }

    public FileChooserType getSafeFallbackFileChooserType() {
        return fallbackFileChooserType != FileChooserType.ModernNative ? fallbackFileChooserType : FileChooserType.Advanced;
    }

    public enum FileChooserType {
        ModernNative("Prefer OS dialogs (recommended)"),
        Advanced("JIPipe"),
        AdvancedLegacy("JIPipe (legacy)"),
        Standard("Java Swing"),
        Native("Java Native");

        private final String name;

        FileChooserType(String name) {
            this.name = name.replace("OS", StringUtils.getOSName());
        }

        @Override
        public String toString() {
            return name;
        }
    }

    public enum LastDirectoryKey {
        Projects,
        Data,
        Parameters,
        External
    }

}
