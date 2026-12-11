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

package org.hkijena.jipipe.plugins.imagejalgorithms.nodes.generate;

import ij.ImagePlus;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeMutableIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.d2.greyscale.ImagePlus2DGreyscale32FData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the native kernel generator nodes ({@code ij1-generate-gabor-kernel2d} and
 * {@code ij1-generate-gaussian-kernel2d}), which port the OpenCV {@code getGaborKernel}
 * and {@code getGaussianKernel} formulas. Reference values were produced by real OpenCV
 * (Python binding, whose kernel sources are identical to the pinned OpenCV 4.9.0
 * implementation).
 */
class KernelGeneratorAlgorithmTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    private static ImagePlus runAndGetOutput(GenerateGaborKernel2DAlgorithm node) {
        JIPipeSingleIterationStep iterationStep = new JIPipeSingleIterationStep(node);
        node.runIteration(iterationStep, new JIPipeMutableIterationContext(0, 1), new JIPipeGraphNodeRunContext(), new JIPipeProgressInfo());
        return assertKernelOutput(node);
    }

    private static ImagePlus runAndGetOutput(GenerateGaussianKernel2DAlgorithm node) {
        JIPipeSingleIterationStep iterationStep = new JIPipeSingleIterationStep(node);
        node.runIteration(iterationStep, new JIPipeMutableIterationContext(0, 1), new JIPipeGraphNodeRunContext(), new JIPipeProgressInfo());
        return assertKernelOutput(node);
    }

    private static ImagePlus assertKernelOutput(JIPipeGraphNode node) {
        assertEquals(1, node.getOutputSlot("Kernel").getRowCount(), "Exactly one output row expected");
        ImagePlus2DGreyscale32FData data = node.getOutputSlot("Kernel").getData(0, ImagePlus2DGreyscale32FData.class, new JIPipeProgressInfo());
        return data.getImage();
    }

    private static GenerateGaborKernel2DAlgorithm gaborNode(int width, int height, double sigma, double theta, double lambd, double gamma, double psi) {
        GenerateGaborKernel2DAlgorithm node = JIPipe.createNode(GenerateGaborKernel2DAlgorithm.class);
        node.setWidth(width);
        node.setHeight(height);
        node.setSigma(sigma);
        node.setTheta(theta);
        node.setLambd(lambd);
        node.setGamma(gamma);
        node.setPsi(psi);
        return node;
    }

    private static GenerateGaussianKernel2DAlgorithm gaussianNode(int size, double sigma) {
        GenerateGaussianKernel2DAlgorithm node = JIPipe.createNode(GenerateGaussianKernel2DAlgorithm.class);
        node.setSize(size);
        node.setSigma(sigma);
        return node;
    }

    /**
     * The node ids must be the stable migration targets of the retired
     * opencv-generate-gabor/opencv-generate-gaussian ids.
     */
    @Test
    void testNodeIds() {
        assertEquals("ij1-generate-gabor-kernel2d", JIPipe.createNode(GenerateGaborKernel2DAlgorithm.class).getInfo().getId());
        assertEquals("ij1-generate-gaussian-kernel2d", JIPipe.createNode(GenerateGaussianKernel2DAlgorithm.class).getInfo().getId());
    }

    /**
     * size 7, sigma 1.5: the kernel is a 1x7 column vector (OpenCV shape), its values sum to 1,
     * and the peak is in the center. The coefficients match real OpenCV's output.
     */
    @Test
    void testGaussianKernelNormalizes() {
        ImagePlus image = runAndGetOutput(gaussianNode(7, 1.5));
        assertEquals(1, image.getWidth(), "OpenCV's getGaussianKernel returns a column vector: width 1");
        assertEquals(7, image.getHeight());
        assertEquals(32, image.getBitDepth());
        double sum = 0;
        double peak = Double.NEGATIVE_INFINITY;
        for (int y = 0; y < 7; y++) {
            double value = image.getProcessor().getf(0, y);
            sum += value;
            peak = Math.max(peak, value);
        }
        assertEquals(1.0, sum, 1e-3, "Kernel must be normalized to sum 1");
        assertEquals(image.getProcessor().getf(0, 3), peak, 0, "Peak must be at the center");
        assertTrue(peak > 0);
        // Reference from real OpenCV: getGaussianKernel(7, 1.5, CV_32F)
        double[] expected = {0.036632847, 0.11128076, 0.21674532, 0.27068216, 0.21674532, 0.11128076, 0.036632847};
        for (int y = 0; y < 7; y++) {
            assertEquals(expected[y], image.getProcessor().getf(0, y), 1e-7, "Coefficient " + y + " must match OpenCV");
        }
    }

    /**
     * size 5, sigma 0: real OpenCV uses its fixed coefficient table {0.0625, 0.25, 0.375, 0.25,
     * 0.0625} for size 5 (not the default sigma formula). The node must return exactly that.
     */
    @Test
    void testGaussianKernelDefaultSigmaSize5UsesFixedTable() {
        ImagePlus image = runAndGetOutput(gaussianNode(5, 0));
        assertEquals(1, image.getWidth());
        assertEquals(5, image.getHeight());
        double[] expected = {0.0625, 0.25, 0.375, 0.25, 0.0625};
        for (int y = 0; y < 5; y++) {
            assertEquals(expected[y], image.getProcessor().getf(0, y), 1e-9, "Size 5, sigma 0 must use OpenCV's fixed table");
        }
    }

    /**
     * Sizes 1, 3, 7 and 9 with sigma 0 must return OpenCV's fixed small-kernel tables,
     * not the general formula.
     */
    @Test
    void testGaussianKernelSmallKsizeFixedTables() {
        ImagePlus size3 = runAndGetOutput(gaussianNode(3, 0));
        assertEquals(0.25, size3.getProcessor().getf(0, 0), 1e-9);
        assertEquals(0.5, size3.getProcessor().getf(0, 1), 1e-9);
        assertEquals(0.25, size3.getProcessor().getf(0, 2), 1e-9);

        ImagePlus size7 = runAndGetOutput(gaussianNode(7, 0));
        double[] expected7 = {0.03125, 0.109375, 0.21875, 0.28125, 0.21875, 0.109375, 0.03125};
        for (int i = 0; i < 7; i++) {
            assertEquals(expected7[i], size7.getProcessor().getf(0, i), 1e-9, "size 7, sigma 0 must use OpenCV's fixed table");
        }

        ImagePlus size1 = runAndGetOutput(gaussianNode(1, 0));
        assertEquals(1.0, size1.getProcessor().getf(0, 0), 1e-9);

        ImagePlus size9 = runAndGetOutput(gaussianNode(9, 0));
        double[] expected9 = {4.0 / 256, 13.0 / 256, 30.0 / 256, 51.0 / 256, 60.0 / 256, 51.0 / 256, 30.0 / 256, 13.0 / 256, 4.0 / 256};
        for (int i = 0; i < 9; i++) {
            assertEquals(expected9[i], size9.getProcessor().getf(0, i), 1e-9, "size 9, sigma 0 must use OpenCV's fixed table");
        }
    }

    /**
     * size 11, sigma 0: the default sigma is computed from the size as 0.3*((size-1)*0.5 - 1) + 0.8
     * (there is no fixed table for size 11), and the coefficients must match real OpenCV's output.
     */
    @Test
    void testGaussianKernelDefaultSigmaFormula() {
        ImagePlus image = runAndGetOutput(gaussianNode(11, 0));
        assertEquals(1, image.getWidth());
        assertEquals(11, image.getHeight());
        // Reference from real OpenCV: getGaussianKernel(11, 0, CV_32F), i.e. sigma = 0.3*((11-1)*0.5 - 1) + 0.8 = 2.0
        double[] expected = {0.008812229, 0.027143577, 0.065114059, 0.12164907, 0.17699836, 0.20056541, 0.17699836, 0.12164907, 0.065114059, 0.027143577, 0.008812229};
        for (int y = 0; y < 11; y++) {
            assertEquals(expected[y], image.getProcessor().getf(0, y), 1e-7, "Coefficient " + y + " must match OpenCV");
        }
        // The double-precision computation of the default sigma formula must agree with OpenCV
        // within 1e-9: the kernel is the standard gaussian exp(-0.5*x^2/sigma^2) at the position
        // offsets x = -(n-1)/2 ... (n-1)/2, normalized to sum 1.
        double sigma = 0.3 * ((11 - 1) * 0.5 - 1) + 0.8;
        double sum = 0;
        for (int x = -5; x <= 5; x++) {
            sum += Math.exp(-0.5 * x * x / (sigma * sigma));
        }
        double[] kernel = GenerateGaussianKernel2DAlgorithm.getGaussianKernel(11, 0);
        assertEquals(1.0 / sum, kernel[5], 1e-9, "Center coefficient must match the analytic formula for the computed default sigma");
    }

    /**
     * Gabor, width 21, height 21, sigma 5, theta 0, lambd 10, gamma 1, psi 0:
     * - 21x21 output with 32-bit float depth
     * - the center (10,10) holds the maximal value and it is positive
     * - theta=0: the ported formula's cosine axis (xr = x*c + y*s) runs along the image column j,
     *   so the value at half the wavelength (lambd/2 = 5 columns) flips sign; rows do not flip
     * - the corners hold the analytic value exp(-4) of the peak (envelope only, the cosine adds no decay)
     */
    @Test
    void testGaborKernelGeometry() {
        ImagePlus image = runAndGetOutput(gaborNode(21, 21, 5.0, 0.0, 10.0, 1.0, 0.0));
        assertEquals(21, image.getWidth());
        assertEquals(21, image.getHeight());
        assertEquals(32, image.getBitDepth());

        double peak = Double.NEGATIVE_INFINITY;
        int peakX = -1, peakY = -1;
        for (int y = 0; y < 21; y++) {
            for (int x = 0; x < 21; x++) {
                double value = image.getProcessor().getf(x, y);
                if (value > peak) {
                    peak = value;
                    peakX = x;
                    peakY = y;
                }
            }
        }
        assertEquals(10, peakX, "Peak must be at the kernel center");
        assertEquals(10, peakY, "Peak must be at the kernel center");
        assertTrue(peak > 0, "Center value must be positive for psi=0");
        assertEquals(image.getProcessor().getf(10, 10), peak, 0);

        double center = image.getProcessor().getf(10, 10);
        // theta=0: xr = x, so the spatial phase runs along the image column axis (j). Five
        // columns to the right is half the wavelength (lambd = 10): the sign must flip, and it
        // flips within columns 11..14 (the zero crossing is at 2.5 columns from the center).
        double halfWavelength = image.getProcessor().getf(15, 10);
        assertTrue(center * halfWavelength < 0, "Sign must flip half a wavelength along the cosine axis (columns)");
        boolean flippedWithinTolerance = false;
        for (int col = 11; col <= 14; col++) {
            if (center * image.getProcessor().getf(col, 10) < 0) {
                flippedWithinTolerance = true;
                break;
            }
        }
        assertTrue(flippedWithinTolerance, "Zero crossing must occur within columns 11..14");
        // And the orthogonal (row) axis must not flip: at (10,15) only the envelope applies.
        assertTrue(center * image.getProcessor().getf(10, 15) > 0, "The row axis carries only the gaussian envelope, no phase");

        // Corners: (x,y) = (10,10) in kernel coordinates, theta = 0, so xr = 10, yr = 10 and
        // the cosine factor is cos(2*pi*10/10) = cos(2*pi) = 1. All four corners therefore hold
        // exp(-0.5*(100 + 100)/25) = exp(-4) of the peak, exactly (verified against real OpenCV).
        double cornerExpected = Math.exp(-4.0);
        for (int[] corner : new int[][]{{0, 0}, {20, 0}, {0, 20}, {20, 20}}) {
            assertEquals(Math.abs(image.getProcessor().getf(corner[0], corner[1])) / center, cornerExpected, 1e-7,
                    "Corner at (" + corner[0] + "," + corner[1] + ") must hold the analytic value exp(-4) of the center");
        }
    }

    /**
     * The Gabor coefficients must match real OpenCV's output for a second parameter set
     * (theta != 0, gamma != 1, psi != 0), pinning the rotation, the aspect ratio, and the phase.
     * Reference: getGaborKernel((21,21), 5.0, 0.7, 10.0, 0.8, 1.1, CV_32F).
     */
    @Test
    void testGaborKernelMatchesOpenCVReference() {
        ImagePlus image = runAndGetOutput(gaborNode(21, 21, 5.0, 0.7, 10.0, 0.8, 1.1));
        assertEquals(21, image.getWidth());
        assertEquals(21, image.getHeight());
        // Sampled reference values from real OpenCV: getGaborKernel((21,21), 5.0, 0.7, 10.0, 0.8, 1.1, CV_32F).
        // Each entry: {x, y} paired with the matching expected value.
        int[] xs = {0, 10, 20, 0, 10, 20, 0, 10, 20};
        int[] ys = {0, 0, 0, 10, 10, 10, 20, 20, 20};
        double[] expected = {
                -0.015982311, 0.08696872, 0.072066315, 0.16961625, 0.45359612,
                -0.1542017, -0.021663131, -0.2023573, 0.0018587696,
        };
        for (int i = 0; i < xs.length; i++) {
            assertEquals(expected[i], image.getProcessor().getf(xs[i], ys[i]), 1e-7,
                    "Gabor value at (" + xs[i] + "," + ys[i] + ") must match OpenCV");
        }
    }

    /**
     * Both nodes must run end to end with their default parameters and produce one
     * 32-bit float greyscale row on the "Kernel" slot.
     */
    @Test
    void testNodesRunEndToEnd() {
        // Default parameters
        GenerateGaborKernel2DAlgorithm gabor = JIPipe.createNode(GenerateGaborKernel2DAlgorithm.class);
        assertEquals(21, gabor.getWidth(), "Default width must be 21");
        assertEquals(21, gabor.getHeight(), "Default height must be 21");
        assertEquals(5.0, gabor.getSigma(), 0, "Default sigma must be 5.0");
        assertEquals(0.0, gabor.getTheta(), 0, "Default theta must be 0.0");
        assertEquals(10.0, gabor.getLambd(), 0, "Default lambd must be 10.0");
        assertEquals(1.0, gabor.getGamma(), 0, "Default gamma must be 1.0");
        assertEquals(0.0, gabor.getPsi(), 0, "Default psi must be 0.0");
        GenerateGaussianKernel2DAlgorithm gaussian = JIPipe.createNode(GenerateGaussianKernel2DAlgorithm.class);
        assertEquals(5, gaussian.getSize(), "Default size must be 5");
        assertEquals(0.0, gaussian.getSigma(), 0, "Default sigma must be 0 (compute from size)");

        ImagePlus gaborImage = runAndGetOutput(gabor);
        assertEquals(21, gaborImage.getWidth());
        assertEquals(21, gaborImage.getHeight());
        assertEquals(32, gaborImage.getBitDepth());

        ImagePlus gaussianImage = runAndGetOutput(gaussian);
        assertEquals(1, gaussianImage.getWidth());
        assertEquals(5, gaussianImage.getHeight());
        assertEquals(32, gaussianImage.getBitDepth());
    }
}
