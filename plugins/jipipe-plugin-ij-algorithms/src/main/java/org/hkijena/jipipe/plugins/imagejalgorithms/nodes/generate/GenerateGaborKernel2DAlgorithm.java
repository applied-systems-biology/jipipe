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
 * Native Gabor kernel generator, ported from OpenCV 4.9.0's {@code getGaborKernel}
 * (modules/imgproc/src/gabor.cpp). Replaces the retired opencv-generate-gabor node.
 */
@SetJIPipeDocumentation(name = "Generate Gabor Kernel",
        description = "Generates a Gabor kernel: the kernel is built with the given width, height, sigma, orientation theta, wavelength lambda, aspect ratio gamma, and phase offset psi, and the filter coefficients are returned as a 32-bit float image. Native port of the retired OpenCV Gabor kernel node (OpenCV's getGaborKernel).")
@ConfigureJIPipeNode(dataSourceMenuLocation = ImagePlusData.class, function = ImageDataFunction.class, framework = ImageJ1Framework.class)
@AddJIPipeOutputSlot(value = ImagePlus2DGreyscale32FData.class, name = "Kernel", create = true)
public class GenerateGaborKernel2DAlgorithm extends JIPipeSimpleIteratingAlgorithm {

    private int width = 21;
    private int height = 21;
    private double sigma = 5.0;
    private double theta = 0.0;
    private double lambd = 10.0;
    private double gamma = 1.0;
    private double psi = 0.0;

    /**
     * Instantiates a new node type.
     *
     * @param info the info
     */
    public GenerateGaborKernel2DAlgorithm(JIPipeNodeInfo info) {
        super(info);
    }

    /**
     * Instantiates a new node type.
     *
     * @param other the other
     */
    public GenerateGaborKernel2DAlgorithm(GenerateGaborKernel2DAlgorithm other) {
        super(other);
        this.width = other.width;
        this.height = other.height;
        this.sigma = other.sigma;
        this.theta = other.theta;
        this.lambd = other.lambd;
        this.gamma = other.gamma;
        this.psi = other.psi;
    }

    @Override
    protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext, JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
        // Port of cv::getGaborKernel (OpenCV 4.9.0, modules/imgproc/src/gabor.cpp).
        double c = Math.cos(theta);
        double s = Math.sin(theta);
        double sigmaX = sigma;
        double sigmaY = sigma / gamma;
        int nstds = 3;
        // cvRound rounds half-to-even (Math.rint), which only differs from Math.round on
        // exact .5 values.
        int xmax = width > 0 ? width / 2 : (int) Math.rint(Math.max(Math.abs(nstds * sigmaX * c), Math.abs(nstds * sigmaY * s)));
        int ymax = height > 0 ? height / 2 : (int) Math.rint(Math.max(Math.abs(nstds * sigmaX * s), Math.abs(nstds * sigmaY * c)));
        int xmin = -xmax;
        int ymin = -ymax;
        FloatProcessor processor = new FloatProcessor(xmax - xmin + 1, ymax - ymin + 1);
        double ex = -0.5 / (sigmaX * sigmaX);
        double ey = -0.5 / (sigmaY * sigmaY);
        double cscale = 2 * Math.PI / lambd;
        for (int y = ymin; y <= ymax; y++) {
            for (int x = xmin; x <= xmax; x++) {
                double xr = x * c + y * s;
                double yr = -x * s + y * c;
                double v = Math.exp(ex * xr * xr + ey * yr * yr) * Math.cos(cscale * xr + psi);
                processor.setf(xmax - x, ymax - y, (float) v);
            }
        }
        ImagePlus image = new ImagePlus("Gabor kernel", processor);
        iterationStep.addOutputData(getFirstOutputSlot(), new ImagePlus2DGreyscale32FData(image), progressInfo);
    }

    @SetJIPipeDocumentation(name = "Width", description = "Size of the filter returned.")
    @JIPipeParameter("width")
    public int getWidth() {
        return width;
    }

    @JIPipeParameter("width")
    public void setWidth(int width) {
        this.width = width;
    }

    @SetJIPipeDocumentation(name = "Height", description = "Size of the filter returned.")
    @JIPipeParameter("height")
    public int getHeight() {
        return height;
    }

    @JIPipeParameter("height")
    public void setHeight(int height) {
        this.height = height;
    }

    @SetJIPipeDocumentation(name = "Sigma", description = "Standard deviation of the gaussian envelope.")
    @JIPipeParameter("sigma")
    public double getSigma() {
        return sigma;
    }

    @JIPipeParameter("sigma")
    public void setSigma(double sigma) {
        this.sigma = sigma;
    }

    @SetJIPipeDocumentation(name = "Theta", description = "Orientation of the normal to the parallel stripes of a Gabor function.")
    @JIPipeParameter("theta")
    public double getTheta() {
        return theta;
    }

    @JIPipeParameter("theta")
    public void setTheta(double theta) {
        this.theta = theta;
    }

    @SetJIPipeDocumentation(name = "Lambd", description = "Wavelength of the sinusoidal factor.")
    @JIPipeParameter("lambd")
    public double getLambd() {
        return lambd;
    }

    @JIPipeParameter("lambd")
    public void setLambd(double lambd) {
        this.lambd = lambd;
    }

    @SetJIPipeDocumentation(name = "Gamma", description = "Spatial aspect ratio.")
    @JIPipeParameter("gamma")
    public double getGamma() {
        return gamma;
    }

    @JIPipeParameter("gamma")
    public void setGamma(double gamma) {
        this.gamma = gamma;
    }

    @SetJIPipeDocumentation(name = "Psi", description = "Phase offset.")
    @JIPipeParameter("psi")
    public double getPsi() {
        return psi;
    }

    @JIPipeParameter("psi")
    public void setPsi(double psi) {
        this.psi = psi;
    }
}
