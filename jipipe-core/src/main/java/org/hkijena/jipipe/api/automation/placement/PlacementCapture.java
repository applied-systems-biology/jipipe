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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.automation.AutomationResults;
import org.hkijena.jipipe.api.automation.operations.AutomationOperationUtils;
import org.hkijena.jipipe.utils.StringUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The placement capture of the agent placement protocol: the visual receipt
 * every tester response carries. A model-space render of the region around
 * the tested spot (and the tested node's current spot for moves), written to
 * disk with an origin receipt so any cropped or downscaled image stays
 * interpretable (grid = origin + pixel offset / 25 / scale, the coordinate
 * contract).
 * <p>
 * The capture assembles the region math (the union of the tested rect and
 * the current rect, expanded by the {@link #REGION_MARGIN_CELLS}-cell
 * margin, clamped to never degenerate), the outlines (the proposed rect,
 * plus the current rect when it differs), the file write, and the response
 * shape. The pixel rendering itself is the view access's
 * {@link PlacementViewAccess#renderPlacementRegion}: the production
 * implementation is the desktop integration's render, which serves
 * model-space renders at scale 1.0 even with no view open. No canvas
 * available (no access registered, or the access reports none) throws: the
 * tester treats it as an operation failure, consistent with the
 * throw-don't-payload error contract.
 * <p>
 * The image is ALWAYS written to a file (never inline base64): a uniquely
 * named PNG inside the automation export root (the same convention the
 * screenshot operations follow for their save-to path), so repeated
 * captures never overwrite each other.
 */
public final class PlacementCapture {

    /**
     * The margin added around the captured region, in grid cells: the
     * bounding box of the tested and current rects grows by this many cells
     * on every side.
     */
    public static final int REGION_MARGIN_CELLS = 8;

    /**
     * The minimum region size, in grid cells: a region smaller than this is
     * grown symmetrically (the clamp that keeps degenerate tested rects from
     * producing degenerate captures).
     */
    public static final int MIN_REGION_CELLS = 4;

    /**
     * One grid cell is 25 x 25 px at zoom 1.0 (the coordinate contract; the
     * same value the canvas grid uses, stated here because jipipe-core
     * cannot reference the desktop module's grid constant).
     */
    public static final int CELL_PX = 25;

    private static final ObjectMapper mapper = new ObjectMapper();

    private PlacementCapture() {
    }

    /**
     * Renders and writes the placement capture.
     *
     * @param projectId         the project id (carried for error attribution)
     * @param compartmentKey    the compartment key (compartment UUID string,
     *                          the empty string for no compartment)
     * @param testedRect        the tested rect in grid cells (the proposed
     *                          footprint at the tested spot)
     * @param currentRectOrNull the tested node's current rect for moves, or
     *                          null for an add
     * @return the response node: {@code uri} (the written file path),
     *         {@code origin: {x, y}} (the rendered image's grid origin),
     *         {@code cell_px} (25), {@code scale} (the render scale), and
     *         {@code region: {x, y, width, height}} (the rendered region).
     *         All numbers are grid cells except cell_px and scale.
     * @throws IllegalStateException when no canvas is available to render
     *                               (no view access registered, or the
     *                               access reports no canvas for the
     *                               compartment)
     * @throws UncheckedIOException  when the capture image cannot be written
     */
    public static ObjectNode render(String projectId, String compartmentKey, GridRect testedRect, GridRect currentRectOrNull) {
        Objects.requireNonNull(projectId, "Project id must not be null");
        Objects.requireNonNull(testedRect, "Tested rect must not be null");
        String key = StringUtils.nullToEmpty(compartmentKey);
        GridRect region = captureRegion(testedRect, currentRectOrNull);
        List<PlacementOutline> outlines = captureOutlines(testedRect, currentRectOrNull);
        PlacementViewAccess access = PlacementViews.get();
        if (access == null) {
            throw new IllegalStateException("No canvas available to render the placement capture: no view access "
                    + "is registered (project " + projectId + ")");
        }
        PlacementRender rendered = access.renderPlacementRegion(key, region, outlines);
        if (rendered == null) {
            throw new IllegalStateException("No canvas available to render the placement capture of compartment '"
                    + key + "' (project " + projectId + ")");
        }
        Path target = writeCaptureImage(rendered.image());
        ObjectNode response = mapper.createObjectNode();
        response.put("uri", AutomationResults.choose(rendered.image(), target.toString()).path("saved-to").asText());
        ObjectNode origin = response.putObject("origin");
        origin.put("x", rendered.gridOrigin().x());
        origin.put("y", rendered.gridOrigin().y());
        response.put("cell_px", CELL_PX);
        response.put("scale", rendered.scale());
        ObjectNode regionNode = response.putObject("region");
        regionNode.put("x", region.x());
        regionNode.put("y", region.y());
        regionNode.put("width", region.width());
        regionNode.put("height", region.height());
        return response;
    }

    /**
     * Computes the rendered region: the union of the tested rect and the
     * current rect (the tested rect alone for an add), expanded by the
     * {@link #REGION_MARGIN_CELLS}-cell margin, clamped to the
     * {@link #MIN_REGION_CELLS} minimum.
     */
    private static GridRect captureRegion(GridRect testedRect, GridRect currentRectOrNull) {
        GridRect base = currentRectOrNull == null ? testedRect : union(testedRect, currentRectOrNull);
        return clampedToMinimum(base.expandedBy(REGION_MARGIN_CELLS));
    }

    /**
     * Assembles the outlines of the capture: always the proposed rect at the
     * tested spot, plus the current rect when it is given and differs from
     * the tested spot (the move case; the renderer draws it cyan at the
     * node's present position).
     */
    private static List<PlacementOutline> captureOutlines(GridRect testedRect, GridRect currentRectOrNull) {
        List<PlacementOutline> outlines = new ArrayList<>();
        outlines.add(new PlacementOutline(testedRect, "proposed"));
        if (currentRectOrNull != null && !currentRectOrNull.equals(testedRect)) {
            outlines.add(new PlacementOutline(currentRectOrNull, "current"));
        }
        return outlines;
    }

    /**
     * The smallest rectangle covering both rectangles (the bounding box; the
     * two rects of a move capture can be disjoint).
     */
    private static GridRect union(GridRect a, GridRect b) {
        int left = Math.min(a.x(), b.x());
        int top = Math.min(a.y(), b.y());
        int right = Math.max(a.x() + a.width(), b.x() + b.width());
        int bottom = Math.max(a.y() + a.height(), b.y() + b.height());
        return new GridRect(left, top, right - left, bottom - top);
    }

    /**
     * Grows a region below the {@link #MIN_REGION_CELLS} minimum up to it,
     * symmetrically: half of the added cells per side (an odd growth adds
     * the extra cell on the right/bottom).
     */
    private static GridRect clampedToMinimum(GridRect region) {
        int width = Math.max(region.width(), MIN_REGION_CELLS);
        int height = Math.max(region.height(), MIN_REGION_CELLS);
        return new GridRect(region.x() - (width - region.width()) / 2,
                region.y() - (height - region.height()) / 2,
                width, height);
    }

    /**
     * Writes the rendered image as a PNG with a unique name inside the
     * automation export root (the always-present allowed root the screenshot
     * operations' save-to path resolves against; the capture needs no guard
     * because the target is minted inside the root). Unique per call:
     * repeated captures must not overwrite each other. The parent
     * directories are created like the screenshot operations' write does.
     */
    private static Path writeCaptureImage(BufferedImage image) {
        Path target = AutomationOperationUtils.systemExportRoot()
                .resolve("placement-capture-" + UUID.randomUUID() + ".png");
        try {
            Files.createDirectories(target.getParent());
            ImageIO.write(image, "png", target.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write the placement capture image to " + target, e);
        }
        return target;
    }
}
