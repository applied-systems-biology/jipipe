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
import ij.process.FloatProcessor;
import org.hkijena.jipipe.api.ConfigureJIPipeNode;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.nodes.taxonomy.frameworks.ImageJ1Framework;
import org.hkijena.jipipe.api.nodes.taxonomy.functions.data.ImageDataFunction;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.ImagePlusData;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.d2.greyscale.ImagePlus2DGreyscale32FData;

/**
 * Native Gaussian kernel generator, ported from OpenCV 4.9.0's {@code getGaussianKernel}
 * (modules/imgproc/src/smooth.dispatch.cpp). Replaces the retired opencv-generate-gaussian node.
 */
@SetJIPipeDocumentation(name = "Generate Gaussian Kernel",
        description = "Generates a Gaussian kernel: the kernel is built with the given size and standard deviation sigma, and the filter coefficients are returned as a 32-bit float column vector image (width 1, height size), as OpenCV's getGaussianKernel returns it. If sigma is non-positive, it is computed from the size as sigma = 0.3*((size-1)*0.5 - 1) + 0.8; for the small sizes 1, 3, 5, 7 and 9 with a non-positive sigma, OpenCV's fixed coefficient tables are used instead of the formula. Native port of the retired OpenCV Gaussian kernel node.")
@ConfigureJIPipeNode(dataSourceMenuLocation = ImagePlusData.class, function = ImageDataFunction.class, framework = ImageJ1Framework.class)
@AddJIPipeOutputSlot(value = ImagePlus2DGreyscale32FData.class, name = "Kernel", create = true)
public class GenerateGaussianKernel2DAlgorithm extends JIPipeSimpleIteratingAlgorithm {

    private int size = 5;
    private double sigma = 0;

    /**
     * Instantiates a new node type.
     *
     * @param info the info
     */
    public GenerateGaussianKernel2DAlgorithm(JIPipeNodeInfo info) {
        super(info);
    }

    /**
     * Instantiates a new node type.
     *
     * @param other the other
     */
    public GenerateGaussianKernel2DAlgorithm(GenerateGaussianKernel2DAlgorithm other) {
        super(other);
        this.size = other.size;
        this.sigma = other.sigma;
    }

    /**
     * Computes the Gaussian kernel with the given size and sigma, ported from OpenCV 4.9.0's
     * {@code getGaussianKernelBitExact} (modules/imgproc/src/smooth.dispatch.cpp).
     * <p>
     * The kernel is normalized to sum to 1. When sigma is non-positive and the size is one of
     * the small sizes 1, 3, 5, 7 or 9, OpenCV's fixed coefficient tables are returned; otherwise
     * sigma is computed from the size as {@code 0.3*((size-1)*0.5 - 1) + 0.8} and the general
     * formula is applied.
     *
     * @param size  the kernel size (must be positive)
     * @param sigma the standard deviation of the Gaussian
     * @return the kernel coefficients, index 0 is the first element
     */
    static double[] getGaussianKernel(int size, double sigma) {
        if (size <= 0) {
            throw new IllegalArgumentException("The Gaussian kernel size must be positive, but is " + size + ".");
        }
        // Non-positive sigma: OpenCV's fixed tables for the small sizes (in softdouble, i.e.
        // exact doubles).
        if (sigma <= 0) {
            if (size == 1) {
                return new double[]{1.0};
            } else if (size == 3) {
                return new double[]{0.25, 0.5, 0.25};
            } else if (size == 5) {
                return new double[]{0.0625, 0.25, 0.375, 0.25, 0.0625};
            } else if (size == 7) {
                return new double[]{0.03125, 0.109375, 0.21875, 0.28125, 0.21875, 0.109375, 0.03125};
            } else if (size == 9) {
                return new double[]{4.0 / 256, 13.0 / 256, 30.0 / 256, 51.0 / 256, 60.0 / 256, 51.0 / 256, 30.0 / 256, 13.0 / 256, 4.0 / 256};
            }
        }

        double sigmaX = sigma > 0 ? sigma : 0.3 * ((size - 1) * 0.5 - 1) + 0.8;
        double scale2X = -0.125 / (sigmaX * sigmaX);

        // Values for x = 1-n, 3-n, ... , i - (n - 1) * 0.5 (doubled offsets from the center);
        // OpenCV computes each as exp(scale2X * x * x) with scale2X = -0.125 / sigma^2, which
        // equals the standard gaussian exp(-offset^2 / (2 * sigma^2)) at the kernel positions.
        int n2 = (size - 1) / 2;
        double[] values = new double[n2];
        double sum = 0;
        for (int i = 0, x = 1 - size; i < n2; i++, x += 2) {
            double t = Math.exp(scale2X * x * x);
            values[i] = t;
            sum += t;
        }
        sum *= 2;
        // Center value at x = 0 is exp(0) = 1
        sum += 1;
        if ((size & 1) == 0) {
            // Even sizes get a second center value at x = 0
            sum += 1;
        }

        // Normalize: sum(kernel) = 1
        double mul = 1 / sum;
        double[] kernel = new double[size];
        for (int i = 0; i < n2; i++) {
            kernel[i] = values[i] * mul;
            kernel[size - 1 - i] = kernel[i];
        }
        kernel[n2] = mul;
        if ((size & 1) == 0) {
            kernel[n2 + 1] = kernel[n2];
        }
        return kernel;
    }

    @Override
    protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext, JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
        double[] kernel = getGaussianKernel(size, sigma);
        // OpenCV's getGaussianKernel returns a column vector of size x 1: width 1, height size.
        FloatProcessor processor = new FloatProcessor(1, size);
        for (int i = 0; i < size; i++) {
            processor.setf(0, i, (float) kernel[i]);
        }
        ImagePlus image = new ImagePlus("Gaussian kernel", processor);
        iterationStep.addOutputData(getFirstOutputSlot(), new ImagePlus2DGreyscale32FData(image), progressInfo);
    }

    @SetJIPipeDocumentation(name = "Size", description = "Size of the filter returned.")
    @JIPipeParameter("size")
    public int getSize() {
        return size;
    }

    @JIPipeParameter("size")
    public void setSize(int size) {
        this.size = size;
    }

    @SetJIPipeDocumentation(name = "Sigma", description = "Gaussian standard deviation. If it is non-positive, it is computed from the size as sigma = 0.3*((size-1)*0.5 - 1) + 0.8.")
    @JIPipeParameter("sigma")
    public double getSigma() {
        return sigma;
    }

    @JIPipeParameter("sigma")
    public void setSigma(double sigma) {
        this.sigma = sigma;
    }
}
