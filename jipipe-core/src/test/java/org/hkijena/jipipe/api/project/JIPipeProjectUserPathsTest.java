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

package org.hkijena.jipipe.api.project;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.notifications.JIPipeNotification;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.parameters.JIPipeDynamicParameterCollection;
import org.hkijena.jipipe.api.project.JIPipeProjectUserPaths.Role;
import org.hkijena.jipipe.plugins.parameters.api.collections.JIPipeParameterCollectionList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for #1454: a project user path entry whose path is
 * unset (null or the empty string) must resolve to <b>nothing</b>.
 * <p>
 * Previously both map builders put the empty entry into the returned map;
 * downstream, the data source wrapped the empty path in a folder value that
 * normalized to the current working directory, so headless runs silently
 * walked the CWD, and the role=Input must-exist validation passed because
 * the CWD exists. The contract now:
 * <ul>
 * <li>{@code getDirectoryMap} and {@code getMandatoryUserPathsMap} omit
 * entries whose path is null or empty (a node that references such a key
 * then fails with the clean "No project user path" validation error).</li>
 * <li>{@link JIPipeProject#validateUserPaths} reports role=Input entries
 * with a null or empty path with the same
 * {@code org.hkijena.jipipe.core:invalid-project-user-directory}
 * notification used for missing directories, so the problem stays loud at
 * load time instead of degrading into a CWD walk.</li>
 * </ul>
 * Non-empty paths must still resolve exactly as before (relative paths
 * against the project directory, absolute paths as-is).
 */
public class JIPipeProjectUserPathsTest {

    private static final String NOTIFICATION_ID = "org.hkijena.jipipe.core:invalid-project-user-directory";

    @TempDir
    Path tmp;

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    private static JIPipeDynamicParameterCollection addEntry(JIPipeParameterCollectionList list, String key, Role role, Path path) {
        JIPipeDynamicParameterCollection item = list.addNewInstance();
        item.setParameter("key", key);
        item.setParameter("role", role);
        item.setParameter("path", path);
        return item;
    }

    private static JIPipeProjectUserPaths pathsWithEntry(String key, Role role, Path path) {
        JIPipeProjectUserPaths userPaths = new JIPipeProjectUserPaths();
        // getPaths() is the live collection list; getUserPathsAsInstance() maps
        // the items into fresh instances (a copy), so entries must be added
        // through the live list's dynamic items
        addEntry(userPaths.getPaths(), key, role, path);
        return userPaths;
    }

    @Test
    void emptyPathEntryIsOmittedFromDirectoryMap() {
        // The empty path produced by the parameter system's default ("path" -> Paths.get(""))
        JIPipeProjectUserPaths userPaths = pathsWithEntry("mydir", Role.Unspecified, Paths.get(""));
        Path projectDir = tmp.toAbsolutePath();

        Map<String, Path> directoryMap = userPaths.getDirectoryMap(projectDir);

        assertFalse(directoryMap.containsKey("mydir"),
                "An entry with an empty path must not resolve to anything (it previously collapsed to the working directory): " + directoryMap);
        assertTrue(directoryMap.isEmpty());
    }

    @Test
    void emptyPathEntryIsOmittedFromMandatoryMap() {
        JIPipeProjectUserPaths userPaths = pathsWithEntry("input", Role.Input, Paths.get(""));
        Path projectDir = tmp.toAbsolutePath();

        Map<String, Path> mandatoryMap = userPaths.getMandatoryUserPathsMap(projectDir);

        assertFalse(mandatoryMap.containsKey("input"),
                "An Input entry with an empty path must not resolve to anything (it previously collapsed to the working directory): " + mandatoryMap);
        assertTrue(mandatoryMap.isEmpty());
    }

    @Test
    void validateUserPathsReportsEmptyInputPath() throws Exception {
        // Work directory must exist: the reader always points it at the project file's parent
        Path workDirectory = Files.createDirectories(tmp.resolve("work"));
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDirectory);
        addEntry(project.getMetadata().getUserPaths().getPaths(), "input", Role.Input, Paths.get(""));

        JIPipeNotificationInbox notifications = new JIPipeNotificationInbox();
        project.validateUserPaths(notifications);

        Set<JIPipeNotification> pushed = notifications.getNotifications();
        assertEquals(1, pushed.size(),
                "An Input entry with an empty path must produce exactly one notification, but got: " + pushed);
        JIPipeNotification notification = pushed.iterator().next();
        assertEquals(NOTIFICATION_ID, notification.getId());
        assertEquals("Invalid project user path!", notification.getHeading());
        assertTrue(notification.getDescription().contains("input"),
                "The description must name the offending key: " + notification.getDescription());
        assertTrue(notification.getDescription().contains("empty"),
                "The description must state that the path is empty: " + notification.getDescription());
    }

    @Test
    void nonEmptyPathStillResolves() {
        Path absolute = tmp.resolve("real-input").toAbsolutePath();
        JIPipeProjectUserPaths userPaths = pathsWithEntry("input", Role.Input, absolute);
        Path projectDir = tmp.toAbsolutePath();

        Map<String, Path> mandatoryMap = userPaths.getMandatoryUserPathsMap(projectDir);
        Map<String, Path> directoryMap = userPaths.getDirectoryMap(projectDir);

        assertTrue(mandatoryMap.containsKey("input"));
        assertEquals(absolute, mandatoryMap.get("input"));
        assertTrue(directoryMap.containsKey("input"));
        assertEquals(absolute, directoryMap.get("input"));
    }

    @Test
    void relativePathStillResolvesAgainstProjectDir() {
        JIPipeProjectUserPaths userPaths = pathsWithEntry("data", Role.Input, Paths.get("data"));
        Path projectDir = tmp.toAbsolutePath();

        Map<String, Path> mandatoryMap = userPaths.getMandatoryUserPathsMap(projectDir);

        assertEquals(projectDir.resolve("data"), mandatoryMap.get("data"),
                "A relative path must still be resolved against the project directory");
    }

    @Test
    void missingNonEmptyInputPathIsStillReported() throws Exception {
        Path workDirectory = Files.createDirectories(tmp.resolve("work"));
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(workDirectory);
        addEntry(project.getMetadata().getUserPaths().getPaths(), "missing", Role.Input, Paths.get("does-not-exist"));

        JIPipeNotificationInbox notifications = new JIPipeNotificationInbox();
        project.validateUserPaths(notifications);

        assertEquals(1, notifications.getNotifications().size(),
                "The existing must-exist check must still report non-empty, missing Input paths");
        assertEquals(NOTIFICATION_ID, notifications.getNotifications().iterator().next().getId());
    }
}
