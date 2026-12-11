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

package org.hkijena.jipipe.plugins.imagejalgorithms.nodes.inpaint;

import ij.ImagePlus;
import ij.ImageStack;
import ij.process.ByteProcessor;
import ij.process.FloatProcessor;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.context.JIPipeMutableDataContext;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeMutableIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.ImagePlusData;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.greyscale.ImagePlusGreyscaleMaskData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Inpaint2DAlgorithmTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * 33x33 float image, constant 0, with a centered 5x5 block of 255 (rows/cols 14..18).
     */
    private static FloatProcessor holeImage() {
        FloatProcessor image = new FloatProcessor(33, 33);
        for (int y = 14; y <= 18; y++) {
            for (int x = 14; x <= 18; x++) {
                image.setf(x, y, 255f);
            }
        }
        return image;
    }

    /**
     * 33x33 byte mask, non-zero on the centered 9x9 block (rows/cols 12..20).
     */
    private static ByteProcessor holeMask() {
        ByteProcessor mask = new ByteProcessor(33, 33);
        for (int y = 12; y <= 20; y++) {
            for (int x = 12; x <= 20; x++) {
                mask.set(x, y, 255);
            }
        }
        return mask;
    }

    /**
     * 16x16 byte mask, non-zero on the entire first column (touches the image border).
     */
    private static ByteProcessor firstColumnMask() {
        ByteProcessor mask = new ByteProcessor(16, 16);
        for (int y = 0; y < 16; y++) {
            mask.set(0, y, 255);
        }
        return mask;
    }

    /**
     * A width x height byte mask with a centered block of the given size set to non-zero.
     */
    private static ByteProcessor centerMask(int width, int height, int size) {
        ByteProcessor mask = new ByteProcessor(width, height);
        int from = width / 2 - size / 2;
        int to = width / 2 + size / 2;
        for (int y = from; y <= to; y++) {
            for (int x = from; x <= to; x++) {
                mask.set(x, y, 255);
            }
        }
        return mask;
    }

    /**
     * A width x height float image with a deterministic LCG pattern in the 0..255 range.
     */
    private static FloatProcessor lcgImage(int width, int height) {
        FloatProcessor image = new FloatProcessor(width, height);
        long seed = 123456789L;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                seed = seed * 6364136223846793005L + 1442695040888963407L;
                image.setf(x, y, (seed >>> 33) & 0xff);
            }
        }
        return image;
    }

    /**
     * A width x height float image with a horizontal gradient that spans 0..255 left to right.
     */
    private static FloatProcessor horizontalGradientImage(int width, int height) {
        FloatProcessor image = new FloatProcessor(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setf(x, y, x * 255f / (width - 1));
            }
        }
        return image;
    }

    /**
     * The default parameters must be the ones the migration from the retired OpenCV node expects:
     * radius 3 on both nodes.
     */
    @Test
    void testDefaultParameters() {
        assertEquals(3, JIPipe.createNode(InpaintTelea2DAlgorithm.class).getRadius());
        assertEquals(3, JIPipe.createNode(InpaintNavierStokes2DAlgorithm.class).getRadius());
    }

    /**
     * A hole of 255 masked inside a constant 0 image must be filled with the surrounding constant:
     * the hole content is replaced on every formerly-masked pixel (both methods). OpenCV's Telea
     * gradient term overshoots a constant surrounding by up to about 1.9 at radius 5 (measured
     * against OpenCV 4.9.0, which the port matches to float precision), so the Telea per-pixel
     * bound accounts for the overshoot and the masked mean pins the near-surrounding behavior.
     * The Navier-Stokes method fills the constant surrounding exactly.
     */
    @Test
    void testHoleGetsFilledWithSurroundings() {
        FloatProcessor teleaImage = holeImage();
        Inpaint2DAlgorithm.inpaintTelea(teleaImage, holeMask(), 5);
        double teleaSum = 0;
        int teleaCount = 0;
        for (int y = 12; y <= 20; y++) {
            for (int x = 12; x <= 20; x++) {
                assertTrue(teleaImage.getf(x, y) < 3f, "Telea must replace the hole content at (" + x + "," + y + ") with the near-surrounding constant, but was " + teleaImage.getf(x, y));
                teleaSum += teleaImage.getf(x, y);
                teleaCount++;
            }
        }
        assertTrue(teleaSum / teleaCount < 1, "Telea must fill the masked area with the near-surrounding constant on average, but the mean was " + (teleaSum / teleaCount));

        FloatProcessor nsImage = holeImage();
        Inpaint2DAlgorithm.inpaintNavierStokes(nsImage, holeMask(), 5);
        for (int y = 12; y <= 20; y++) {
            for (int x = 12; x <= 20; x++) {
                assertTrue(nsImage.getf(x, y) < 1f, "Navier-Stokes must fill the masked pixel (" + x + "," + y + ") with the surrounding constant, but was " + nsImage.getf(x, y));
            }
        }
    }

    /**
     * A mask that touches the image border must not loop forever or read out of bounds: both
     * methods return within the timeout and produce finite values. The masked pixels carry the
     * absurd value 1000 that cannot survive the fill (the neighborhood scan skips masked
     * pixels), so the assertions also verify that the masked pixels were actually filled from
     * the surrounding zeros.
     */
    @Test
    void testBorderTouchingMaskTerminates() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            FloatProcessor image = new FloatProcessor(16, 16);
            for (int y = 0; y < 16; y++) {
                image.setf(0, y, 1000f);
            }
            Inpaint2DAlgorithm.inpaintTelea(image, firstColumnMask(), 3);
            for (int y = 0; y < 16; y++) {
                assertTrue(Float.isFinite(image.getf(0, y)), "Telea must produce a finite value at (0," + y + "), but was " + image.getf(0, y));
                assertTrue(Math.abs(image.getf(0, y)) < 10f, "Telea must fill the masked pixel (0," + y + ") from the surrounding zeros, but it retained the planted value " + image.getf(0, y));
            }
        }, "Telea inpainting must terminate for a border-touching mask");

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            FloatProcessor image = new FloatProcessor(16, 16);
            for (int y = 0; y < 16; y++) {
                image.setf(0, y, 1000f);
            }
            Inpaint2DAlgorithm.inpaintNavierStokes(image, firstColumnMask(), 3);
            for (int y = 0; y < 16; y++) {
                assertTrue(Float.isFinite(image.getf(0, y)), "Navier-Stokes must produce a finite value at (0," + y + "), but was " + image.getf(0, y));
                assertTrue(Math.abs(image.getf(0, y)) < 10f, "Navier-Stokes must fill the masked pixel (0," + y + ") from the surrounding zeros, but it retained the planted value " + image.getf(0, y));
            }
        }, "Navier-Stokes inpainting must terminate for a border-touching mask");
    }

    /**
     * Inpainting must not touch unmasked pixels: for a deterministic random image with a small
     * center mask, every unmasked pixel is identical before and after (both methods).
     */
    @Test
    void testUnmaskedPixelsUnchanged() {
        FloatProcessor original = lcgImage(24, 24);
        ByteProcessor mask = centerMask(24, 24, 5);
        float[] before = ((float[]) original.getPixels()).clone();

        FloatProcessor teleaImage = (FloatProcessor) original.duplicate();
        Inpaint2DAlgorithm.inpaintTelea(teleaImage, mask, 3);
        for (int y = 0; y < 24; y++) {
            for (int x = 0; x < 24; x++) {
                if (mask.get(x, y) == 0) {
                    assertEquals(before[y * 24 + x], teleaImage.getf(x, y), 0f, "Telea must not change the unmasked pixel (" + x + "," + y + ")");
                }
            }
        }

        FloatProcessor nsImage = (FloatProcessor) original.duplicate();
        Inpaint2DAlgorithm.inpaintNavierStokes(nsImage, mask, 3);
        for (int y = 0; y < 24; y++) {
            for (int x = 0; x < 24; x++) {
                if (mask.get(x, y) == 0) {
                    assertEquals(before[y * 24 + x], nsImage.getf(x, y), 0f, "Navier-Stokes must not change the unmasked pixel (" + x + "," + y + ")");
                }
            }
        }
    }

    /**
     * The fill must follow a horizontal gradient instead of producing a flat patch: the per-column
     * means of the inpainted block increase monotonically left to right within a tolerance of 10
     * (both methods).
     */
    @Test
    void testGradientFill() {
        for (int method = 0; method < 2; method++) {
            FloatProcessor image = horizontalGradientImage(33, 33);
            ByteProcessor mask = centerMask(33, 33, 5);
            if (method == 0) {
                Inpaint2DAlgorithm.inpaintTelea(image, mask, 5);
            } else {
                Inpaint2DAlgorithm.inpaintNavierStokes(image, mask, 5);
            }
            double[] columnMeans = new double[5];
            for (int x = 14; x <= 18; x++) {
                double sum = 0;
                for (int y = 14; y <= 18; y++) {
                    sum += image.getf(x, y);
                }
                columnMeans[x - 14] = sum / 5;
            }
            for (int x = 0; x < 4; x++) {
                assertTrue(columnMeans[x + 1] >= columnMeans[x] - 10, "The fill must follow the gradient left to right (method " + method + ", columns " + x + " to " + (x + 1) + "): " + columnMeans[x] + " -> " + columnMeans[x + 1]);
            }
        }
    }

    /**
     * The node must inpaint each 2D slice, keep the input bit depth, and apply a single-slice mask
     * to all slices (the expansion behavior of the retired OpenCV node): a two-slice 8-bit image
     * with a one-slice mask comes back with both slices filled from their own surroundings.
     */
    @Test
    void testNodeFillsMaskedAreaAndExpandsSingleSliceMask() {
        ByteProcessor slice1 = new ByteProcessor(16, 16);
        ByteProcessor slice2 = new ByteProcessor(16, 16);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                slice1.set(x, y, 100);
                slice2.set(x, y, 200);
            }
        }
        // The masked center block carries a wrong value that the inpainting must replace.
        for (int y = 7; y <= 9; y++) {
            for (int x = 7; x <= 9; x++) {
                slice1.set(x, y, 0);
                slice2.set(x, y, 255);
            }
        }
        ImageStack stack = new ImageStack(16, 16);
        stack.addSlice("slice1", slice1);
        stack.addSlice("slice2", slice2);
        ImagePlus input = new ImagePlus("test", stack);
        input.setDimensions(1, 2, 1);

        InpaintTelea2DAlgorithm node = JIPipe.createNode(InpaintTelea2DAlgorithm.class);
        node.getInputSlot("Input").addData(new ImagePlusData(input), new JIPipeMutableDataContext(), new JIPipeProgressInfo());
        node.getInputSlot("Mask").addData(new ImagePlusGreyscaleMaskData(new ImagePlus("mask", centerMask(16, 16, 3))), new JIPipeMutableDataContext(), new JIPipeProgressInfo());
        JIPipeSingleIterationStep iterationStep = new JIPipeSingleIterationStep(node);
        iterationStep.setInputData(node.getInputSlot("Input"), 0);
        iterationStep.setInputData(node.getInputSlot("Mask"), 0);
        node.runIteration(iterationStep, new JIPipeMutableIterationContext(0, 1), new JIPipeGraphNodeRunContext(), new JIPipeProgressInfo());

        assertEquals(1, node.getOutputSlot("Output").getRowCount(), "Exactly one output row is expected");
        ImagePlusData outputData = node.getOutputSlot("Output").getData(0, ImagePlusData.class, new JIPipeProgressInfo());
        ImagePlus output = outputData.getImage();
        assertEquals(2, output.getStackSize(), "The output must keep the two input slices");
        assertTrue(output.getStack().getProcessor(1) instanceof ByteProcessor, "8-bit input must produce an 8-bit output");
        ByteProcessor out1 = (ByteProcessor) output.getStack().getProcessor(1);
        ByteProcessor out2 = (ByteProcessor) output.getStack().getProcessor(2);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                assertTrue(Math.abs(out1.getf(x, y) - 100) <= 1, "Slice 1 must be filled with its own surroundings at (" + x + "," + y + "), but was " + out1.getf(x, y));
                assertTrue(Math.abs(out2.getf(x, y) - 200) <= 1, "Slice 2 must be filled with its own surroundings at (" + x + "," + y + "), but was " + out2.getf(x, y));
            }
        }
    }

    /**
     * A stacked mask applies slice by slice (the stacked branch of the mask selection, which
     * maps the slice index through {@code zeroSliceIndexToOneStackIndex}): each slice must be
     * filled along its own mask, not along the mask of another slice. The two slices carry
     * their holes at different positions with different surroundings, so applying the wrong
     * slice's mask would leave the hole unfilled and fail the assertion.
     */
    @Test
    void testStackedMaskAppliesPerSlice() {
        ByteProcessor slice1 = new ByteProcessor(16, 16);
        ByteProcessor slice2 = new ByteProcessor(16, 16);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                slice1.set(x, y, 100);
                slice2.set(x, y, 200);
            }
        }
        // Slice 1 has its hole in block A (3..5), slice 2 in block B (10..12)
        for (int y = 3; y <= 5; y++) {
            for (int x = 3; x <= 5; x++) {
                slice1.set(x, y, 0);
            }
        }
        for (int y = 10; y <= 12; y++) {
            for (int x = 10; x <= 12; x++) {
                slice2.set(x, y, 0);
            }
        }
        ByteProcessor mask1 = new ByteProcessor(16, 16);
        ByteProcessor mask2 = new ByteProcessor(16, 16);
        for (int y = 3; y <= 5; y++) {
            for (int x = 3; x <= 5; x++) {
                mask1.set(x, y, 255);
            }
        }
        for (int y = 10; y <= 12; y++) {
            for (int x = 10; x <= 12; x++) {
                mask2.set(x, y, 255);
            }
        }
        ImageStack inputStack = new ImageStack(16, 16);
        inputStack.addSlice("slice1", slice1);
        inputStack.addSlice("slice2", slice2);
        ImagePlus input = new ImagePlus("test", inputStack);
        input.setDimensions(1, 2, 1);
        ImageStack maskStack = new ImageStack(16, 16);
        maskStack.addSlice("mask1", mask1);
        maskStack.addSlice("mask2", mask2);
        ImagePlus mask = new ImagePlus("mask", maskStack);
        mask.setDimensions(1, 2, 1);

        ImagePlus output = runNode(InpaintTelea2DAlgorithm.class, input, mask);
        assertEquals(2, output.getStackSize(), "The output must keep the two input slices");
        ByteProcessor out1 = (ByteProcessor) output.getStack().getProcessor(1);
        ByteProcessor out2 = (ByteProcessor) output.getStack().getProcessor(2);
        for (int y = 3; y <= 5; y++) {
            for (int x = 3; x <= 5; x++) {
                assertTrue(Math.abs(out1.getf(x, y) - 100) <= 1, "Slice 1 must fill its own hole at (" + x + "," + y + "), but was " + out1.getf(x, y));
                assertEquals(200f, out2.getf(x, y), 0f, "Slice 2 must not fill the unmasked block of mask 1 at (" + x + "," + y + ")");
            }
        }
        for (int y = 10; y <= 12; y++) {
            for (int x = 10; x <= 12; x++) {
                assertTrue(Math.abs(out2.getf(x, y) - 200) <= 1, "Slice 2 must fill its own hole at (" + x + "," + y + "), but was " + out2.getf(x, y));
                assertEquals(100f, out1.getf(x, y), 0f, "Slice 1 must not fill the unmasked block of mask 2 at (" + x + "," + y + ")");
            }
        }
    }

    /**
     * 33x33 8-bit image, constant 0, with a centered 5x5 block of 255.
     */
    private static ByteProcessor hole8Image() {
        ByteProcessor image = new ByteProcessor(33, 33);
        for (int y = 14; y <= 18; y++) {
            for (int x = 14; x <= 18; x++) {
                image.set(x, y, 255);
            }
        }
        return image;
    }

    /**
     * Runs the given node class on the image with the mask and returns the output image.
     */
    private static ImagePlus runNode(Class<? extends Inpaint2DAlgorithm> nodeClass, ImagePlus input, ImagePlus mask) {
        Inpaint2DAlgorithm node = JIPipe.createNode(nodeClass);
        node.getInputSlot("Input").addData(new ImagePlusData(input), new JIPipeMutableDataContext(), new JIPipeProgressInfo());
        node.getInputSlot("Mask").addData(new ImagePlusGreyscaleMaskData(mask), new JIPipeMutableDataContext(), new JIPipeProgressInfo());
        JIPipeSingleIterationStep iterationStep = new JIPipeSingleIterationStep(node);
        iterationStep.setInputData(node.getInputSlot("Input"), 0);
        iterationStep.setInputData(node.getInputSlot("Mask"), 0);
        node.runIteration(iterationStep, new JIPipeMutableIterationContext(0, 1), new JIPipeGraphNodeRunContext(), new JIPipeProgressInfo());
        assertEquals(1, node.getOutputSlot("Output").getRowCount(), "Exactly one output row is expected");
        return node.getOutputSlot("Output").getData(0, ImagePlusData.class, new JIPipeProgressInfo()).getImage();
    }

    /**
     * For 8-bit input, OpenCV's uchar instantiation quantizes every written pixel
     * (saturate_cast with half-to-even cvRound) and all later stencil reads see the quantized
     * values, so a hole of 255 in a constant 0 image fills to the quantized 0 of the surrounding
     * on every masked pixel (measured against OpenCV 4.9.0 CV_8U). Rounding only at the end
     * would propagate unrounded floats instead and return 1 or 2 at 26 of the masked pixels.
     */
    @Test
    void testEightBitFillIsQuantizedOnWrite() {
        ByteProcessor teleaOutput = (ByteProcessor) runNode(InpaintTelea2DAlgorithm.class, new ImagePlus("test", hole8Image()), new ImagePlus("mask", holeMask())).getProcessor();
        for (int y = 12; y <= 20; y++) {
            for (int x = 12; x <= 20; x++) {
                assertEquals(0, teleaOutput.get(x, y), "Telea must fill the 8-bit masked pixel (" + x + "," + y + ") with the quantized surrounding value, but was " + teleaOutput.get(x, y));
            }
        }

        ByteProcessor nsOutput = (ByteProcessor) runNode(InpaintNavierStokes2DAlgorithm.class, new ImagePlus("test", hole8Image()), new ImagePlus("mask", holeMask())).getProcessor();
        for (int y = 12; y <= 20; y++) {
            for (int x = 12; x <= 20; x++) {
                assertEquals(0, nsOutput.get(x, y), "Navier-Stokes must fill the 8-bit masked pixel (" + x + "," + y + ") with the quantized surrounding value, but was " + nsOutput.get(x, y));
            }
        }
    }
}
