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

package org.hkijena.jipipe.api.automation.placement;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.automation.operations.AutomationOperationUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the placement capture, the visual receipt every tester response
 * carries: a model-space render of the region around the tested spot (and
 * the node's current spot for moves), written to disk with an origin receipt
 * so any cropped or downscaled image stays interpretable. The pixel
 * rendering is the view access's job (the desktop integration), so these
 * tests register a headless stub access via the {@link PlacementViews} seam
 * (no Swing, no canvas) and verify the capture's own work: the region math,
 * the outline assembly, the file write, and the response shape.
 */
class PlacementCaptureTest {

    private final List<Path> writtenCaptures = new ArrayList<>();

    @AfterEach
    void clearViewAccessAndDeleteCaptures() {
        // The seam is a global holder: never leak a stub into other tests
        PlacementViews.clear();
        for (Path path : writtenCaptures) {
            try {
                Files.deleteIfExists(path);
            } catch (Exception e) {
                // Best effort: the capture files are temp directory artifacts
            }
        }
        writtenCaptures.clear();
    }

    /**
     * The capture response carries the origin receipt exactly: uri (the
     * written file), origin (the rendered image's grid origin, echoed from
     * the render, not assumed), cell_px 25, scale (echoed from the render),
     * and the rendered region in grid cells (the tested rect plus the
     * 8-cell margin). The access is asked to render exactly the reported
     * region for the compartment.
     */
    @Test
    void captureResponseCarriesOriginCellPxScaleRegion() {
        RecordingAccess access = new RecordingAccess(new GridPos(-8, -8), 0.5);
        PlacementViews.set(access);
        ObjectNode response = captureAndTrack("capture-shape-project", "comp-a",
                new GridRect(10, 20, 4, 3), null);
        assertFalse(response.path("uri").asText().isBlank(), "the response must carry the written file path");
        assertEquals(-8, response.path("origin").path("x").asInt(), "origin x echoes the render's grid origin");
        assertEquals(-8, response.path("origin").path("y").asInt(), "origin y echoes the render's grid origin");
        assertEquals(25, response.path("cell_px").asInt(), "cell_px is the 25 px grid cell");
        assertEquals(0.5, response.path("scale").asDouble(), "scale echoes the render's scale");
        assertEquals(2, response.path("region").path("x").asInt());
        assertEquals(12, response.path("region").path("y").asInt());
        assertEquals(20, response.path("region").path("width").asInt());
        assertEquals(19, response.path("region").path("height").asInt());
        assertEquals("comp-a", access.requestedCompartmentKey);
        assertEquals(new GridRect(2, 12, 20, 19), access.requestedRegion,
                "the access renders the margin-expanded tested rect");
    }

    /**
     * The region is never degenerate: a tested spot at the content edge (the
     * empty-compartment case, a 1x1 spot at the grid origin) renders the
     * full-margin region, and degenerate tested rects (zero or negative
     * size, the unguarded-footprint case) are clamped to the 4x4 minimum by
     * growing symmetrically.
     */
    @Test
    void captureRegionIsNeverDegenerate() {
        RecordingAccess access = new RecordingAccess(new GridPos(0, 0), 1.0);
        PlacementViews.set(access);
        // Content edge: a 1x1 spot at the grid origin renders the full-margin region
        captureAndTrack("capture-edge-project", "comp-a", new GridRect(0, 0, 1, 1), null);
        assertEquals(new GridRect(-8, -8, 17, 17), access.requestedRegion);
        // Degenerate tested rects never produce a degenerate region
        captureAndTrack("capture-edge-project", "comp-a", new GridRect(5, 5, 0, 0), null);
        assertTrue(access.requestedRegion.width() >= 4 && access.requestedRegion.height() >= 4,
                "a zero-size tested rect must still render at least 4x4 cells: " + access.requestedRegion);
        captureAndTrack("capture-edge-project", "comp-a", new GridRect(5, 5, -13, 1), null);
        assertTrue(access.requestedRegion.width() >= 4 && access.requestedRegion.height() >= 4,
                "a negative-size tested rect must still render at least 4x4 cells: " + access.requestedRegion);
        assertEquals(new GridRect(-3, -3, 4, 17), access.requestedRegion,
                "below the minimum the region grows symmetrically to 4x4");
    }

    /**
     * A move capture includes BOTH outlines: the proposed rect at the tested
     * spot and the current rect at the node's present position, and the
     * region covers both (the union plus the margin). When the current
     * position equals the tested spot (or there is none), only the proposed
     * outline is drawn.
     */
    @Test
    void captureAlwaysIncludesTheCurrentRectWhenMoving() {
        RecordingAccess access = new RecordingAccess(new GridPos(2, 12), 1.0);
        PlacementViews.set(access);
        GridRect tested = new GridRect(10, 20, 4, 3);
        GridRect current = new GridRect(30, 40, 2, 2);
        captureAndTrack("capture-move-project", "comp-a", tested, current);
        assertEquals(2, access.requestedOutlines.size(), "a move capture carries both outlines");
        assertEquals(new PlacementOutline(tested, "proposed"), access.requestedOutlines.get(0));
        assertEquals(new PlacementOutline(current, "current"), access.requestedOutlines.get(1));
        assertEquals(new GridRect(2, 12, 38, 38), access.requestedRegion,
                "the region is the union of both rects plus the margin");

        // Same spot: no current outline. No current rect: none either.
        captureAndTrack("capture-move-project", "comp-a", tested, tested);
        assertEquals(1, access.requestedOutlines.size());
        assertEquals(new PlacementOutline(tested, "proposed"), access.requestedOutlines.get(0));
        captureAndTrack("capture-move-project", "comp-a", tested, null);
        assertEquals(1, access.requestedOutlines.size());
    }

    /**
     * The capture is always written to a file (never inline base64): a
     * fresh placement-capture PNG inside the automation export root (the
     * same convention the screenshot operations use), and every call gets
     * its own file (fixed names would overwrite each other).
     */
    @Test
    void captureFileIsWrittenAndPathReturned() throws Exception {
        PlacementViews.set(new RecordingAccess(new GridPos(0, 0), 1.0));
        ObjectNode first = captureAndTrack("capture-file-project", "comp-a", new GridRect(0, 0, 4, 3), null);
        ObjectNode second = captureAndTrack("capture-file-project", "comp-a", new GridRect(0, 0, 4, 3), null);
        Path firstPath = Path.of(first.path("uri").asText());
        Path secondPath = Path.of(second.path("uri").asText());
        assertTrue(Files.isRegularFile(firstPath), "the capture must be written to disk: " + firstPath);
        assertTrue(Files.size(firstPath) > 0, "the written capture must not be empty");
        assertTrue(firstPath.getFileName().toString().startsWith("placement-capture-"));
        assertTrue(firstPath.getFileName().toString().endsWith(".png"));
        assertEquals(AutomationOperationUtils.systemExportRoot(), firstPath.getParent(),
                "the capture lives in the automation export root");
        assertNotEquals(firstPath, secondPath, "every call writes its own file");
        assertTrue(Files.isRegularFile(secondPath));
    }

    /**
     * Renders a capture and tracks the written file for the cleanup of the
     * {@code @AfterEach} hook.
     */
    private ObjectNode captureAndTrack(String projectId, String compartmentKey, GridRect testedRect, GridRect currentRectOrNull) {
        ObjectNode response = PlacementCapture.render(projectId, compartmentKey, testedRect, currentRectOrNull);
        writtenCaptures.add(Path.of(response.path("uri").asText()));
        return response;
    }

    /**
     * A stub access whose renderPlacementRegion returns the fixed small
     * render (a small image plus a distinct origin and scale the response
     * must echo) and records the compartment key, region, and outlines it
     * was called with. Headless: no Swing, no canvas.
     */
    private static final class RecordingAccess implements PlacementViewAccess {

        private final PlacementRender render;
        private String requestedCompartmentKey;
        private GridRect requestedRegion;
        private List<PlacementOutline> requestedOutlines;

        private RecordingAccess(GridPos gridOrigin, double scale) {
            this.render = new PlacementRender(new BufferedImage(12, 10, BufferedImage.TYPE_INT_RGB), gridOrigin, scale);
        }

        @Override
        public Double compartmentZoom(String compartmentKey) {
            return null;
        }

        @Override
        public PlacementRender renderPlacementRegion(String compartmentKey, GridRect region, List<PlacementOutline> outlines) {
            this.requestedCompartmentKey = compartmentKey;
            this.requestedRegion = region;
            this.requestedOutlines = outlines;
            return render;
        }

        @Override
        public void markProjectModified(String compartmentKey) {
        }
    }
}
