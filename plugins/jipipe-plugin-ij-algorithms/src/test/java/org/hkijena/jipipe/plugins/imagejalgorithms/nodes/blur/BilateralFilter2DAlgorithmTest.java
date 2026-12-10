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

package org.hkijena.jipipe.plugins.imagejalgorithms.nodes.blur;

import ij.ImagePlus;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.FloatProcessor;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.context.JIPipeMutableDataContext;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeMutableIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.ImagePlusData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BilateralFilter2DAlgorithmTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * 16x16 8-bit image filled with the given constant pixel value.
     */
    private static ImagePlus constant8UImage(int value) {
        ByteProcessor processor = new ByteProcessor(16, 16);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                processor.set(x, y, value);
            }
        }
        return new ImagePlus("test", processor);
    }

    /**
     * 16x16 8-bit image with a sharp vertical edge: left half 0, right half 255.
     */
    private static ImagePlus halfEdge8UImage() {
        ByteProcessor processor = new ByteProcessor(16, 16);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                processor.set(x, y, x < 8 ? 0 : 255);
            }
        }
        return new ImagePlus("test", processor);
    }

    /**
     * Wires a bilateral node with the given parameters, runs it on the image, and returns the output data.
     */
    private static ImagePlusData runNode(ImagePlus input, double sigmaColor, double sigmaSpace, int diameter, BilateralBorderType borderType) {
        BilateralFilter2DAlgorithm node = JIPipe.createNode(BilateralFilter2DAlgorithm.class);
        node.setSigmaColor(sigmaColor);
        node.setSigmaSpace(sigmaSpace);
        node.setDiameter(diameter);
        node.setBorderType(borderType);
        node.getInputSlot("Input").addData(new ImagePlusData(input), new JIPipeMutableDataContext(), new JIPipeProgressInfo());
        JIPipeSingleIterationStep iterationStep = new JIPipeSingleIterationStep(node);
        iterationStep.setInputData(node.getInputSlot("Input"), 0);
        node.runIteration(iterationStep, new JIPipeMutableIterationContext(0, 1), new JIPipeGraphNodeRunContext(), new JIPipeProgressInfo());
        assertEquals(1, node.getOutputSlot("Output").getRowCount(), "Exactly one output row is expected");
        return node.getOutputSlot("Output").getData(0, ImagePlusData.class, new JIPipeProgressInfo());
    }

    /**
     * The default parameters must be the ones the migration from the retired OpenCV node expects:
     * sigma color 75, sigma space 75, diameter 15, border type Reflect101.
     */
    @Test
    void testDefaultParameters() {
        BilateralFilter2DAlgorithm node = JIPipe.createNode(BilateralFilter2DAlgorithm.class);
        assertEquals(75, node.getSigmaColor());
        assertEquals(75, node.getSigmaSpace());
        assertEquals(15, node.getDiameter());
        assertEquals(BilateralBorderType.Reflect101, node.getBorderType());
    }

    /**
     * A constant image must stay constant under the filter: every output pixel equals the input value.
     * This pins the border handling: a flipped or shifted neighborhood would pull edge pixels off 100.
     */
    @Test
    void testConstantImageStaysConstant() {
        ByteProcessor output = (ByteProcessor) runNode(constant8UImage(100), 75, 75, 5, BilateralBorderType.Reflect101).getImage().getProcessor();
        assertEquals(16, output.getWidth());
        assertEquals(16, output.getHeight());
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                assertEquals(100, output.getf(x, y), "Constant image must stay constant at (" + x + "," + y + ")");
            }
        }
    }

    /**
     * A sharp 0/255 edge must stay sharp (bilateral, not box blur): the pixel 2 px left of the edge
     * stays dark (< 25) and 2 px right stays bright (> 230). A box blur of the same 9x9 window would
     * give ~127 in both positions.
     */
    @Test
    void testEdgeIsPreserved() {
        ByteProcessor output = (ByteProcessor) runNode(halfEdge8UImage(), 30, 75, 9, BilateralBorderType.Reflect101).getImage().getProcessor();
        double left = output.getf(5, 8);
        double right = output.getf(10, 8);
        assertTrue(left < 25, "Pixel 2 px left of the edge must stay dark, but was " + left);
        assertTrue(right > 230, "Pixel 2 px right of the edge must stay bright, but was " + right);
    }

    /**
     * A non-positive sigma must behave exactly like sigma 1 (OpenCV clamps it): a 0 sigma color
     * must not produce an all-black or NaN output (an unclamped 0 sigma divides by zero and the
     * 0 * -Infinity weight collapses to NaN), and a 0 sigma space on the edge image must behave
     * like sigma space 1 (finite, filtered result, not a no-op identity).
     */
    @Test
    void testZeroSigmaIsClampedToOne() {
        // sigma color 0 on the edge image: finite output, and identical to sigma color 1.
        ByteProcessor zeroColor = (ByteProcessor) runNode(halfEdge8UImage(), 0, 75, 9, BilateralBorderType.Reflect101).getImage().getProcessor();
        ByteProcessor oneColor = (ByteProcessor) runNode(halfEdge8UImage(), 1, 75, 9, BilateralBorderType.Reflect101).getImage().getProcessor();
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                float v = zeroColor.getf(x, y);
                assertTrue(!Float.isNaN(v) && v >= 0 && v <= 255, "Zero sigma color must give a finite 0..255 value at (" + x + "," + y + "), but was " + v);
                assertEquals(oneColor.getf(x, y), v, 0f, "Zero sigma color must match sigma color 1 at (" + x + "," + y + ")");
            }
        }
        // sigma space 0 on the edge image: identical to sigma space 1 (radius and spatial weights
        // derived from the clamped value).
        ByteProcessor zeroSpace = (ByteProcessor) runNode(halfEdge8UImage(), 75, 0, 9, BilateralBorderType.Reflect101).getImage().getProcessor();
        ByteProcessor oneSpace = (ByteProcessor) runNode(halfEdge8UImage(), 75, 1, 9, BilateralBorderType.Reflect101).getImage().getProcessor();
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                float v = zeroSpace.getf(x, y);
                assertTrue(!Float.isNaN(v) && v >= 0 && v <= 255, "Zero sigma space must give a finite 0..255 value at (" + x + "," + y + "), but was " + v);
                assertEquals(oneSpace.getf(x, y), v, 0f, "Zero sigma space must match sigma space 1 at (" + x + "," + y + ")");
            }
        }
    }

    /**
     * A constant image must process without exception for every border type, keeping the 16x16 size.
     */
    @Test
    void testBorderTouchingRegionDoesNotThrow() {
        for (BilateralBorderType borderType : BilateralBorderType.values()) {
            ByteProcessor output = (ByteProcessor) runNode(constant8UImage(100), 75, 75, 5, borderType).getImage().getProcessor();
            assertEquals(16, output.getWidth(), "Width must stay 16 for " + borderType);
            assertEquals(16, output.getHeight(), "Height must stay 16 for " + borderType);
        }
    }

    /**
     * A constant 32-bit float image must come back as a 32-bit float image with every pixel
     * unchanged: the float path must preserve the pixel type and not corrupt a constant surface.
     */
    @Test
    void testFloatConstantImageStaysFloatAndConstant() {
        FloatProcessor processor = new FloatProcessor(16, 16);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                processor.setf(x, y, 3.5f);
            }
        }
        ImagePlusData outputData = runNode(new ImagePlus("test", processor), 75, 75, 5, BilateralBorderType.Reflect101);
        assertTrue(outputData.getImage().getProcessor() instanceof FloatProcessor, "32-bit float input must produce a 32-bit float output");
        FloatProcessor output = (FloatProcessor) outputData.getImage().getProcessor();
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                assertEquals(3.5f, output.getf(x, y), 1e-6f, "Constant float image must stay constant at (" + x + "," + y + ")");
            }
        }
    }

    /**
     * A constant 8-bit RGB image must stay constant in all three channels: this pins the
     * ColorProcessor branch (per-channel extraction, filtering, and recombination).
     */
    @Test
    void testRgbConstantImageStaysConstant() {
        ColorProcessor processor = new ColorProcessor(16, 16);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                processor.set(x, y, 0x00c04060);
            }
        }
        ImagePlusData outputData = runNode(new ImagePlus("test", processor), 75, 75, 5, BilateralBorderType.Reflect101);
        assertTrue(outputData.getImage().getProcessor() instanceof ColorProcessor, "8-bit RGB input must produce an 8-bit RGB output");
        ColorProcessor output = (ColorProcessor) outputData.getImage().getProcessor();
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                assertEquals(0x00c04060, output.getPixel(x, y), "Constant RGB image must stay constant at (" + x + "," + y + ")");
            }
        }
    }

    /**
     * A sharp 0/255 float edge must stay sharp through the 32-bit float (exp-LUT) path: the pixel
     * 2 px left of the edge stays dark (< 25) and 2 px right stays bright (> 230).
     */
    @Test
    void testFloatEdgeIsPreserved() {
        FloatProcessor processor = new FloatProcessor(16, 16);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                processor.setf(x, y, x < 8 ? 0f : 255f);
            }
        }
        FloatProcessor output = (FloatProcessor) runNode(new ImagePlus("test", processor), 30, 75, 9, BilateralBorderType.Reflect101).getImage().getProcessor();
        double left = output.getf(5, 8);
        double right = output.getf(10, 8);
        assertTrue(left < 25, "Float pixel 2 px left of the edge must stay dark, but was " + left);
        assertTrue(right > 230, "Float pixel 2 px right of the edge must stay bright, but was " + right);
    }
}
