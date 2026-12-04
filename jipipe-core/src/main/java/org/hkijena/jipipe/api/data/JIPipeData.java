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

package org.hkijena.jipipe.api.data;

import org.hkijena.jipipe.api.*;
import org.hkijena.jipipe.api.data.documentation.ConfigureJIPipeDataCrate;
import org.hkijena.jipipe.api.data.documentation.DefineJIPipeDataCrateEntity;
import org.hkijena.jipipe.api.data.documentation.JIPipeDataCrateEntityType;
import org.hkijena.jipipe.api.data.storage.JIPipeWriteDataStorage;
import org.hkijena.jipipe.api.data.thumbnails.JIPipeThumbnailData;
import org.hkijena.jipipe.utils.DocumentationUtils;
import org.hkijena.jipipe.utils.StringUtils;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Base class for any JIPipe data wrapper class
 * There must be a static function importData({@link org.hkijena.jipipe.api.data.storage.JIPipeReadDataStorage}, JIPipeProgressInfo) that imports the data from a row storage folder.
 * Additionally, there must be an annotation of type {@link ConfigureJIPipeDataCrate} that describes the structure of a valid row storage folder for humans.
 * The static importData(@link org.hkijena.jipipe.api.data.storage.JIPipeReadDataStorage}, JIPipeProgressInfo) method and the {@link ConfigureJIPipeDataCrate} annotation can be omitted for abstract data types or interfaces.
 * {@link ConfigureJIPipeDataCrate} can be inherited from parent classes.
 * <p>
 * Update: 1.74.0: The class is now closable, which is useful for handling external resources. {@link JIPipeDataTable} and {@link JIPipeDataItemStore} were adapted to handle the close() automatically.
 */
@SetJIPipeDocumentation(name = "Data", description = "Generic data. Can hold any supported JIPipe data.")
@ConfigureJIPipeDataCrate(
        entities = @DefineJIPipeDataCrateEntity(id = "./", type = JIPipeDataCrateEntityType.Dataset, name = "Generic data", description = "Contains unspecified data")
)
@LabelAsJIPipeCommonData
public interface JIPipeData extends Closeable, AutoCloseable {

    /**
     * Returns the name of a data type
     *
     * @param klass The data class
     * @return The name of the data class
     */
    static String getNameOf(Class<? extends JIPipeData> klass) {
        SetJIPipeDocumentation[] annotations = klass.getAnnotationsByType(SetJIPipeDocumentation.class);
        if (annotations.length > 0) {
            return annotations[0].name();
        } else {
            return klass.getSimpleName();
        }
    }

    /**
     * Returns the description of a data type
     *
     * @param klass The data class
     * @return The data class description
     */
    static String getDescriptionOf(Class<? extends JIPipeData> klass) {
        SetJIPipeDocumentation[] annotations = klass.getAnnotationsByType(SetJIPipeDocumentation.class);
        if (annotations.length > 0) {
            return DocumentationUtils.getDocumentationDescription(annotations[0]);
        } else {
            return null;
        }
    }

    /**
     * Returns the menu path of the data type.
     * <p>
     * Historically this read the {@code menuPath} field of {@link ConfigureJIPipeNode};
     * that field was removed with the legacy node-type-category system (6.0.0 break),
     * and no data type ever set it, so it has always returned the empty string.
     * The data-type menu path is now carried elsewhere; this API is kept for
     * compatibility and returns no path.
     *
     * @param klass The data class
     * @return The menu path of the data class (always empty)
     */
    static String getMenuPathOf(Class<? extends JIPipeData> klass) {
        return "";
    }

    /**
     * Returns true if this data should be be accessible by the user
     *
     * @param klass Data class
     * @return If the data should be hidden from user
     */
    static boolean isHidden(Class<? extends JIPipeData> klass) {
        return klass.getAnnotationsByType(LabelAsJIPipeHidden.class).length > 0;
    }

    /**
     * Returns true if this data is considered as having a large size
     *
     * @param klass Data class
     * @return If this data is considered as having a large size
     */
    static boolean isHeavy(Class<? extends JIPipeData> klass) {
        return klass.getAnnotationsByType(LabelAsJIPipeHeavyData.class).length > 0;
    }

    /**
     * Returns true if this data is commonly used (only for UI)
     *
     * @param klass Data class
     * @return If this data is commonly used
     */
    static boolean isCommon(Class<? extends JIPipeData> klass) {
        return klass.getAnnotationsByType(LabelAsJIPipeCommonData.class).length > 0;
    }

    /**
     * Gets name sorted list of data classes
     *
     * @param classes The data classes
     * @return A name-sorted list of data classes
     */
    static List<Class<? extends JIPipeData>> getSortedList(Collection<Class<? extends JIPipeData>> classes) {
        return classes.stream().sorted(Comparator.comparing(JIPipeData::getNameOf)).collect(Collectors.toList());
    }

    /**
     * Groups the data types by their menu path
     *
     * @param classes The data classes
     * @return Map from menu path to a set of data classes that have the menu path
     */
    static Map<String, Set<Class<? extends JIPipeData>>> groupByMenuPath(Collection<Class<? extends JIPipeData>> classes) {
        Map<String, Set<Class<? extends JIPipeData>>> result = new HashMap<>();
        for (Class<? extends JIPipeData> dataClass : classes) {
            String menuPath = StringUtils.getCleanedMenuPath(JIPipeData.getMenuPathOf(dataClass));
            Set<Class<? extends JIPipeData>> group = result.getOrDefault(menuPath, null);
            if (group == null) {
                group = new HashSet<>();
                result.put(menuPath, group);
            }
            group.add(dataClass);
        }

        return result;
    }

    /**
     * Saves the data to a folder
     *
     * @param storage      The storage where the data should be written
     * @param name         A name reference that can be used to generate filename(s)
     * @param forceName    If enabled, the data is saved potentially destructively. Generated files must always contain the name parameter. This is used to collect results for humans or other algorithms.
     * @param progressInfo the progress
     */
    void exportData(JIPipeWriteDataStorage storage, String name, boolean forceName, JIPipeProgressInfo progressInfo);

    /**
     * Duplicates the data
     *
     * @param progressInfo the progress of duplicating the data
     * @return a deep copy of the data
     */
    JIPipeData duplicate(JIPipeProgressInfo progressInfo);

    /**
     * This function generates a thumbnail for this data
     * Can return null
     *
     * @param width        the width
     * @param height       the height
     * @param progressInfo the progress info
     * @return the thumbnail or null
     */
    default JIPipeThumbnailData createThumbnail(int width, int height, JIPipeProgressInfo progressInfo) {
        return null;
    }


    @Override
    default void close() {

    }

    /**
     * Exports the thumbnails/previews of this data into the provided storage
     *
     * <p>This method is synchronous: when it returns, all thumbnail files
     * and the thumbnails.json metadata are written. Rendering happens on
     * the event dispatch thread (Swing components must only be sized and
     * printed there); callers that are not on the EDT block until the
     * rendering is done, and the file write always happens on the calling
     * thread. The previous implementation scheduled rendering and writing
     * via SwingUtilities.invokeLater without any completion guarantee,
     * which raced with callers that delete or move the export directory
     * (flaky test cleanup) and could ship a thumbnails.json that was
     * missing thumbnails.</p>
     *
     * @param storage      the storage
     * @param target       the location of the data (as internal path within the data table) that is described by the thumbnails
     * @param sizes        the sizes to save (in pixels)
     * @param progressInfo the progress info
     */
    default void exportThumbnails(JIPipeWriteDataStorage storage, Path target, List<Dimension> sizes, JIPipeProgressInfo progressInfo) {
        JIPipeDataThumbnailsMetadata metadata = new JIPipeDataThumbnailsMetadata();
        metadata.setTarget(target);
        for (int i = 0; i < sizes.size(); i++) {
            Dimension size = sizes.get(i);
            progressInfo.resolveAndLog(size.width + "x" + size.height, i, sizes.size());
            JIPipeThumbnailData thumbnail = createThumbnail(size.width, size.height, progressInfo);
            if (thumbnail == null)
                continue;
            Component component = thumbnail.renderToComponent(size.width, size.height);
            if (component == null)
                continue;
            int trueWidth = Math.max(component.getWidth(), size.width);
            int trueHeight = Math.max(component.getHeight(), size.height);
            final Dimension sizeFinal = size;
            // Rendering must happen on the EDT; writing must happen before
            // this method returns, so block non-EDT callers until the
            // rendering is done instead of scheduling it fire-and-forget.
            Runnable render = () -> {
                component.setSize(trueWidth, trueHeight);
                BufferedImage image = new BufferedImage(trueWidth, trueHeight, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = (Graphics2D) image.getGraphics();
                component.print(g);
                try (OutputStream stream = storage.write(sizeFinal.width + "x" + sizeFinal.height + ".png")) {
                    ImageIO.write(image, "PNG", stream);
                    metadata.getThumbnails().add(new JIPipeDataThumbnailsMetadata.Thumbnail(sizeFinal.width + "x" + sizeFinal.height, sizeFinal, Paths.get(sizeFinal.width + "x" + sizeFinal.height + ".png"), new ArrayList<>()));
                } catch (IOException e) {
                    e.printStackTrace();
                }
            };
            if (SwingUtilities.isEventDispatchThread()) {
                render.run();
            } else {
                try {
                    SwingUtilities.invokeAndWait(render);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (InvocationTargetException e) {
                    e.printStackTrace();
                }
            }
        }
        if (!metadata.getThumbnails().isEmpty()) {
            storage.writeJSON(Paths.get("thumbnails.json"), metadata);
        }
    }

    default JIPipeDataInstanceInfo toInfo() {
        return JIPipeDataInstanceInfo.builder().add(JIPipeDataInstanceInfo.DetailLevel.Brief, toString()).build();
    }
}
