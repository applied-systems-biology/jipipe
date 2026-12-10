package org.hkijena.jipipe.launcher.commands;

import org.hkijena.jipipe.api.JIPipeApplicationIdentity;
import org.hkijena.jipipe.api.JIPipeBuildInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the {@code --display-mode} handling of the default GUI launch path
 * (work item #1372). The Rust launcher (jipipe-launcher repository) starts the
 * packaged app via Jaunch as {@code JIPipeLauncher --display-mode=...}; this is
 * the only hop where the argument can be picked up, because the GUI command is
 * run without SciJava argument parsing.
 */
class GuiCommandDisplayModeTest {

    @AfterEach
    void restoreIdentity() {
        JIPipeApplicationIdentity.resetForTests();
        JIPipeBuildInfo.setForTests(null);
    }

    private static void setStamp(String version, String channel) {
        Properties properties = new Properties();
        properties.setProperty("build.version", version);
        properties.setProperty("build.channel", channel);
        JIPipeBuildInfo.setForTests(new JIPipeBuildInfo(properties));
    }

    private static ArrayList<String> args(String... values) {
        return new ArrayList<>(List.of(values));
    }

    @Test
    void equalsFormAppliesTheModeAndRemovesTheArgument() {
        ArrayList<String> args = args("--display-mode=volvox", "--mcp");
        JIPipeApplicationIdentity.DisplayMode mode = GuiCommand.applyDisplayModeFromArgs(args);
        assertEquals(JIPipeApplicationIdentity.DisplayMode.VOLVOX, mode);
        assertEquals(JIPipeApplicationIdentity.DisplayMode.VOLVOX, JIPipeApplicationIdentity.current().getDisplayMode());
        assertEquals(List.of("--mcp"), args);
    }

    @Test
    void twoTokenFormAppliesTheModeAndRemovesBothArguments() {
        ArrayList<String> args = args("--display-mode", "stable", "project.jipipe");
        JIPipeApplicationIdentity.DisplayMode mode = GuiCommand.applyDisplayModeFromArgs(args);
        assertEquals(JIPipeApplicationIdentity.DisplayMode.STABLE, mode);
        assertEquals(JIPipeApplicationIdentity.DisplayMode.STABLE, JIPipeApplicationIdentity.current().getDisplayMode());
        assertEquals(List.of("project.jipipe"), args);
    }

    @Test
    void missingDisplayModeReturnsNullAndLeavesTheArgumentsUntouched() {
        ArrayList<String> args = args("project.jipipe");
        assertNull(GuiCommand.applyDisplayModeFromArgs(args));
        assertEquals(List.of("project.jipipe"), args);
    }

    @Test
    void explicitModeIsAccepted() {
        ArrayList<String> args = args("--display-mode=explicit");
        assertEquals(JIPipeApplicationIdentity.DisplayMode.EXPLICIT, GuiCommand.applyDisplayModeFromArgs(args));
    }

    @Test
    void invalidModeFailsWithADescriptiveMessage() {
        ArrayList<String> args = args("--display-mode=bogus");
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> GuiCommand.applyDisplayModeFromArgs(args));
        assertTrue(exception.getMessage().contains("bogus"));
        assertTrue(exception.getMessage().contains("stable, volvox, explicit"));
    }

    @Test
    void bareDisplayModeWithoutValueFails() {
        ArrayList<String> args = args("--display-mode");
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> GuiCommand.applyDisplayModeFromArgs(args));
        assertTrue(exception.getMessage().contains("--display-mode"));
    }

    @Test
    void appliedModeReplacesAnAlreadyInitializedIdentity() {
        // The singleton may already be initialized (e.g. by an earlier profile
        // directory access before the GUI command starts): applying the launch
        // argument must still win over the stamp default.
        JIPipeApplicationIdentity.current();
        ArrayList<String> args = args("--display-mode=volvox");
        GuiCommand.applyDisplayModeFromArgs(args);
        assertEquals(JIPipeApplicationIdentity.DisplayMode.VOLVOX, JIPipeApplicationIdentity.current().getDisplayMode());
    }

    @Test
    void volvoxModeRendersTheMajorMinorWindowTitle() {
        setStamp("6.0.2939", "volvox");
        ArrayList<String> args = args("--display-mode=volvox");
        GuiCommand.applyDisplayModeFromArgs(args);
        assertEquals("JIPipe 6.0", JIPipeApplicationIdentity.current().getWindowTitle());
    }
}
