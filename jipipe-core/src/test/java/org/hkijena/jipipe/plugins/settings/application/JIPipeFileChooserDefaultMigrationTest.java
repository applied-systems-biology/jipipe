package org.hkijena.jipipe.plugins.settings.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Pure/headless: pins the one-time migration of the stale persisted file-chooser
// default (#1471) through the same pure function the production hook feeds with
// the on-disk sheet block. Never calls JIPipe.ensureInstance().
//
// History: file-chooser-type-v2 shipped with default "Advanced" (2025-09-24) and
// the default changed to "ModernNative" (2025-10-07). Profiles that saved their
// settings while the old default applied carry "Advanced" forever, so the new
// default never reaches them. The migration rewrites the historical default
// once, guarded by the persisted marker file-chooser-default-migrated.
class JIPipeFileChooserDefaultMigrationTest {

    private static final ObjectMapper MAPPER = JsonUtils.getObjectMapper();
    private static final String TYPE_KEY = "file-chooser-type-v2";
    private static final String MARKER_KEY = "file-chooser-default-migrated";

    @Test
    void staleAdvancedDefaultMigratesToModernNative() throws Exception {
        // Block as persisted while Advanced was still the default: the type is
        // stored, the marker key does not exist yet (predates the migration).
        JsonNode block = MAPPER.readTree("{\"file-chooser-type-v2\":\"Advanced\"}");
        JsonNode migrated = JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(block);
        assertEquals("ModernNative", migrated.get(TYPE_KEY).asText(),
                "a persisted historical default must be migrated to the new default");
        assertTrue(migrated.path(MARKER_KEY).asBoolean(),
                "the marker must be set so the migration runs only once");
        // Deep-copy contract (documented on the method): the returned block is
        // never the input instance, so mutating the result cannot corrupt the
        // caller's on-disk block.
        assertNotSame(block, migrated, "the migration must return a copy, never the input instance");
        assertTrue(block.path(MARKER_KEY).isMissingNode(),
                "the input block must not be mutated in place");
        ((ObjectNode) migrated).put(TYPE_KEY, "Native");
        assertEquals("Advanced", block.get(TYPE_KEY).asText(),
                "a change to the returned block must not leak back into the input block");
    }

    @Test
    void markerAbsentBlockMigratesToModernNativeAndSetsMarker() throws Exception {
        // The sheet block exists, but the type key was never written (an
        // installation that saved only the other settings): the in-code
        // default ModernNative applies, and the marker is still set.
        JsonNode block = MAPPER.readTree("{\"add-file-extension\":true}");
        JsonNode migrated = JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(block);
        assertTrue(migrated.path(MARKER_KEY).asBoolean(), "the marker must be set even when only the default type was in effect");
        assertFalse(migrated.has(TYPE_KEY),
                "a stored type key the sheet never wrote must not be invented by the migration");
    }

    @Test
    void explicitNonDefaultChoiceIsNeverTouched() throws Exception {
        JsonNode block = MAPPER.readTree("{\"file-chooser-type-v2\":\"Native\"}");
        JsonNode migrated = JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(block);
        assertEquals("Native", migrated.get(TYPE_KEY).asText(),
                "an explicit user choice other than the historical default must be kept");
        assertTrue(migrated.path(MARKER_KEY).asBoolean(), "the marker must be set after the migration runs");
    }

    @Test
    void secondLoadIsNoOp() throws Exception {
        // After the first migration, the block carries the marker. If the user
        // deliberately re-picked Advanced, it must survive the next load.
        JsonNode block = MAPPER.readTree(
                "{\"file-chooser-type-v2\":\"Advanced\",\"file-chooser-default-migrated\":true}");
        JsonNode migrated = JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(block);
        assertEquals("Advanced", migrated.get(TYPE_KEY).asText(),
                "once the marker is set, the stored type is a deliberate user choice and must never be rewritten");
        assertTrue(migrated.path(MARKER_KEY).asBoolean());
        assertEquals(block, migrated, "a second load must be a full no-op");
    }

    @Test
    void alreadyMigratedBlockIsNoOp() throws Exception {
        JsonNode block = MAPPER.readTree(
                "{\"file-chooser-type-v2\":\"ModernNative\",\"file-chooser-default-migrated\":true}");
        JsonNode migrated = JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(block);
        assertEquals(block, migrated, "a block that already carries the marker must be returned untouched");
        assertNotSame(block, migrated, "even a no-op must return a copy, never the input instance");
    }

    @Test
    void modernNativeWithoutMarkerIsKept() throws Exception {
        // A profile written after the default change but before the migration
        // release: the stored value already is the new default, keep it and
        // only set the marker.
        JsonNode block = MAPPER.readTree("{\"file-chooser-type-v2\":\"ModernNative\"}");
        JsonNode migrated = JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(block);
        assertEquals("ModernNative", migrated.get(TYPE_KEY).asText());
        assertTrue(migrated.path(MARKER_KEY).asBoolean());
    }

    @Test
    void freshInstallDefaultsToModernNative() throws Exception {
        // No settings file: the constructor default applies. The migration hook
        // never runs in that case, and the first settings save persists the
        // default with the marker still false. Pin both facts.
        JIPipeFileChooserApplicationSettings settings = new JIPipeFileChooserApplicationSettings();
        assertEquals(JIPipeFileChooserApplicationSettings.FileChooserType.ModernNative, settings.getFileChooserType(),
                "a fresh installation must get the modern native file chooser");
        assertFalse(settings.isFileChooserDefaultMigrated(),
                "a fresh installation must not report the migration as done before anything was migrated");
        // Absent block: the migration only adds the marker, it must not
        // invent values.
        JsonNode migrated = JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(MAPPER.createObjectNode());
        assertTrue(migrated.path(MARKER_KEY).asBoolean());
        assertFalse(migrated.has(TYPE_KEY));
    }

    @Test
    void roundTripMarkerPersistsWithTheSheet() throws Exception {
        // The marker must survive a serialize/deserialize round trip of the
        // sheet (this is how it reaches settings.json on the next save).
        JIPipeFileChooserApplicationSettings settings = new JIPipeFileChooserApplicationSettings();
        settings.setFileChooserType(JIPipeFileChooserApplicationSettings.FileChooserType.ModernNative);
        settings.setFileChooserDefaultMigrated(true);
        JsonNode node = MAPPER.readTree(settings.serializeToJsonString());
        assertTrue(node.path(MARKER_KEY).asBoolean(), "the marker must be serialized under its stable key");
        JIPipeFileChooserApplicationSettings back = new JIPipeFileChooserApplicationSettings();
        back.deserializeFromJsonNode(node);
        assertTrue(back.isFileChooserDefaultMigrated(), "the marker must be deserialized back");
    }

    @Test
    void malformedInputIsFailClosed() throws Exception {
        // A block that is not an object (corrupt profile) must not throw: the
        // migration normalizes it to the marker-only block. The corrupt
        // content is unusable by the settings bridge anyway (a non-object
        // block is ignored), and once the migrated block is applied into the
        // sheet, the sheet's next flush restores the full block content.
        JsonNode scalar = MAPPER.readTree("42");
        JsonNode migrated = JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(scalar);
        assertEquals(MAPPER.readTree("{\"file-chooser-default-migrated\":true}"), migrated,
                "a corrupt block must be normalized to the marker-only block, without inventing a type value");
        assertEquals(MAPPER.readTree("{\"file-chooser-default-migrated\":true}"),
                JIPipeFileChooserApplicationSettings.migrateStaleFileChooserDefault(null),
                "an absent (null) block must yield a marker-only block, not an exception");
    }
}
