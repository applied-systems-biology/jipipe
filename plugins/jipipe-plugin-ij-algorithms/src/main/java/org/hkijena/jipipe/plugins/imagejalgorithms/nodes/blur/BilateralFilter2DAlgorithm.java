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
import ij.process.ImageProcessor;
import org.hkijena.jipipe.api.ConfigureJIPipeNode;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.nodes.taxonomy.frameworks.ImageJ1Framework;
import org.hkijena.jipipe.api.nodes.taxonomy.functions.images.FilteringFunction;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.ImagePlusData;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.ImageJIterationUtils;

import static org.hkijena.jipipe.api.nodes.taxonomy.JIPipeNodeTaxonomySpatialDimension.SPATIAL_2D;

/**
 * A native JIPipe implementation of the bilateral filter, ported from OpenCV 4.9.0
 * ({@code imgproc/src/bilateral_filter.simd.hpp} and {@code bilateral_filter.dispatch.cpp}).
 * It replaces the retired OpenCV bilateral filter node. The filter is a weighted neighborhood
 * average that reduces noise while keeping edges sharp.
 * <p>
 * For each pixel the neighborhood is a disc of radius {@code radius} (offsets {@code (di, dj)}
 * with {@code sqrt(di^2 + dj^2) <= radius}), where {@code radius = diameter / 2} when
 * {@code diameter > 0}, otherwise {@code round(sigmaSpace * 1.5)} (minimum 1). Each neighbor
 * carries a spatial weight {@code exp(-(di^2 + dj^2) / (2 * sigmaSpace^2))} and a color weight.
 * The color weight is computed in the same domain OpenCV uses:
 * <ul>
 * <li>8-bit (including each RGB channel): the raw 0..255 intensities are used directly, so the
 * color weight is {@code exp(-|I(c) - I(i)|^2 / (2 * sigmaColor^2))} with the difference in 0..255.
 * The neighborhood disc includes the center pixel, which therefore contributes weight 1.</li>
 * <li>32-bit float: the color distance is measured in the image's own value domain (no 0..255
 * scaling). OpenCV bins it into a lookup table of {@code 4096} bins spanning the image's
 * {@code max - min} range (the color-space scale), so the resulting weight is
 * {@code exp(-|I(c) - I(i)|^2 / (2 * sigmaColor^2))} in raw units. A constant image
 * ({@code max - min < FLT_EPSILON}) is returned unchanged, and the center pixel is added with
 * weight 1 rather than being looked up.</li>
 * </ul>
 * The supported input types match OpenCV: 8-bit greyscale, 8-bit RGB, and 32-bit float
 * greyscale. For RGB the three channels are filtered independently. Higher-dimensional data is
 * processed slice by slice. Note the deliberate divergence from OpenCV's 3-channel behavior:
 * OpenCV uses a single joint color weight per neighbor (indexed by the sum of the per-channel
 * differences) applied to all three channels, whereas this port applies one color weight per
 * channel; do not "fix" this back to the joint behavior. Like OpenCV, non-positive sigma values
 * are clamped to 1 before the filter runs.
 */
@SetJIPipeDocumentation(name = "Bilateral filter 2D", description = "Applies a bilateral filter to an image: it reduces unwanted noise very well while keeping edges fairly sharp, but is much slower than most filters. This node replaces the retired OpenCV bilateral filter. Sigma values: the two sigma values can be set to the same; if small (< 10) the filter has little effect, whereas if large (> 150) it acts very strongly and makes the image look \"cartoonish\". Filter size: large filters (d > 5) are very slow, so use d=5 for real-time applications and d=9 for offline runs that need heavy noise filtering. Supported inputs are 8-bit greyscale, 8-bit RGB, and 32-bit float greyscale; if higher-dimensional data is provided, the filter is applied to each 2D slice.")
@ConfigureJIPipeNode(function = FilteringFunction.class, framework = ImageJ1Framework.class, spatialDimensions = {SPATIAL_2D})
@AddJIPipeInputSlot(value = ImagePlusData.class, name = "Input", create = true, description = "Source 8-bit or 32-bit float, 1-channel or 3-channel image.")
@AddJIPipeOutputSlot(value = ImagePlusData.class, name = "Output", create = true)
public class BilateralFilter2DAlgorithm extends JIPipeSimpleIteratingAlgorithm {

    /**
     * C's {@code FLT_EPSILON}; a 32-bit float image whose range is below this is treated as
     * constant (ported from OpenCV).
     */
    private static final float FLT_EPSILON = 1.1920929e-7f;

    /**
     * Number of exponential-lookup-table bins per channel for the 32-bit float path (ported from
     * OpenCV's {@code kExpNumBinsPerChannel = 1 << 12}).
     */
    private static final int EXP_BINS_PER_CHANNEL = 1 << 12;

    private double sigmaColor = 75;
    private double sigmaSpace = 75;
    private BilateralBorderType borderType = BilateralBorderType.Reflect101;
    private int diameter = 15;

    public BilateralFilter2DAlgorithm(JIPipeNodeInfo info) {
        super(info);
    }

    public BilateralFilter2DAlgorithm(BilateralFilter2DAlgorithm other) {
        super(other);
        this.sigmaColor = other.sigmaColor;
        this.sigmaSpace = other.sigmaSpace;
        this.borderType = other.borderType;
        this.diameter = other.diameter;
    }

    @Override
    public boolean supportsParallelization() {
        return true;
    }

    @Override
    protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext, JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
        ImagePlusData inputData = iterationStep.getInputData(getFirstInputSlot(), ImagePlusData.class, progressInfo);
        ImagePlus img = inputData.getImage();
        ImagePlus outputImg = ImageJIterationUtils.generateForEachIndexedZCTSlice(img, (ip, index) -> filterSlice(ip), progressInfo);
        iterationStep.addOutputData(getFirstOutputSlot(), new ImagePlusData(outputImg), progressInfo);
    }

    /**
     * Filters a single 2D slice and returns a new processor of the same type.
     */
    private ImageProcessor filterSlice(ImageProcessor ip) {
        int w = ip.getWidth();
        int h = ip.getHeight();

        if (ip instanceof ByteProcessor bp) {
            float[] data = new float[w * h];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    data[y * w + x] = bp.getf(x, y);
            float[] out = filter8U(data, w, h, tables8U());
            ByteProcessor result = new ByteProcessor(w, h);
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    result.set(x, y, clampByte(out[y * w + x]));
            return result;
        }

        if (ip instanceof ColorProcessor cp) {
            float[] red = new float[w * h];
            float[] green = new float[w * h];
            float[] blue = new float[w * h];
            int[] alpha = new int[w * h];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    int px = cp.getPixel(x, y);
                    red[y * w + x] = (px >> 16) & 0xff;
                    green[y * w + x] = (px >> 8) & 0xff;
                    blue[y * w + x] = px & 0xff;
                    alpha[y * w + x] = (px >>> 24) & 0xff;
                }
            // The three channels share the same tables: the color weights and the neighborhood
            // depend only on the sigmas, so they are built once per slice instead of per channel.
            Filter8UTables tables = tables8U();
            float[] outRed = filter8U(red, w, h, tables);
            float[] outGreen = filter8U(green, w, h, tables);
            float[] outBlue = filter8U(blue, w, h, tables);
            int[] pixels = new int[w * h];
            for (int i = 0; i < w * h; i++) {
                pixels[i] = ((alpha[i] & 0xff) << 24) | ((clampByte(outRed[i]) & 0xff) << 16)
                        | ((clampByte(outGreen[i]) & 0xff) << 8) | (clampByte(outBlue[i]) & 0xff);
            }
            return new ColorProcessor(w, h, pixels);
        }

        if (ip instanceof FloatProcessor fp) {
            float[] data = new float[w * h];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    data[y * w + x] = fp.getf(x, y);
            float[] out = filter32F(data, w, h);
            return new FloatProcessor(w, h, out);
        }

        throw new IllegalArgumentException("The bilateral filter only supports 8-bit greyscale, 8-bit RGB, and 32-bit float greyscale images, but got: " + ip.getClass().getSimpleName());
    }

    /**
     * 8-bit (0..255) bilateral filter. The neighborhood disc includes the center pixel.
     * The color-weight table and the neighborhood are precomputed once (see
     * {@link #tables8U()}) and shared by all channels of an image.
     */
    private float[] filter8U(float[] data, int w, int h, Filter8UTables tables) {
        Neighborhood nb = tables.neighborhood;
        float[] colorWeight = tables.colorWeight;

        float[] out = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float rval = data[y * w + x];
                float sum = 0f;
                float wsum = 0f;
                for (int k = 0; k < nb.count; k++) {
                    float val = neighborValue(data, w, h, x, y, nb.di[k], nb.dj[k]);
                    // Both values are integers in 0..255, so the difference is an exact integer in 0..255.
                    int diff = (int) Math.abs(val - rval);
                    float weight = nb.spaceWeight[k] * colorWeight[diff];
                    wsum += weight;
                    sum += val * weight;
                }
                out[y * w + x] = sum / wsum;
            }
        }
        return out;
    }

    /**
     * Builds the tables of the 8-bit filter: the color-difference lookup table and the
     * neighborhood. OpenCV maps non-positive sigmas to 1 before computing the coefficients.
     * The tables depend only on the sigmas, so an image builds them once and shares them
     * across its RGB channels.
     */
    private Filter8UTables tables8U() {
        double sigmaC = sigmaColor <= 0 ? 1 : sigmaColor;
        double sigmaS = sigmaSpace <= 0 ? 1 : sigmaSpace;
        int radius = radius(sigmaS);
        double gaussColorCoeff = -0.5 / (sigmaC * sigmaC);
        float[] colorWeight = new float[256];
        for (int i = 0; i < 256; i++)
            colorWeight[i] = (float) Math.exp((double) i * i * gaussColorCoeff);
        return new Filter8UTables(colorWeight, neighborhood(radius, sigmaS, true));
    }

    /**
     * The precomputed tables of the 8-bit filter, shared by all channels of an image.
     */
    private static final class Filter8UTables {
        final float[] colorWeight;
        final Neighborhood neighborhood;

        Filter8UTables(float[] colorWeight, Neighborhood neighborhood) {
            this.colorWeight = colorWeight;
            this.neighborhood = neighborhood;
        }
    }

    /**
     * 32-bit float bilateral filter. The color distance is in the image's own value domain,
     * binned into an exponential lookup table spanning {@code max - min}. The center pixel is
     * excluded from the neighborhood and added with weight 1 at the end. NaN pixels are handled
     * like OpenCV: NaN neighbors are ignored, and a NaN center pixel averages its neighborhood
     * without a self term.
     */
    private float[] filter32F(float[] data, int w, int h) {
        // OpenCV maps non-positive sigmas to 1 before computing the coefficients.
        double sigmaC = sigmaColor <= 0 ? 1 : sigmaColor;
        double sigmaS = sigmaSpace <= 0 ? 1 : sigmaSpace;
        int radius = radius(sigmaS);
        double gaussColorCoeff = -0.5 / (sigmaC * sigmaC);

        // OpenCV calls minMaxLoc with the initial range [-1, 1]; NaN values are ignored there.
        float min = -1f;
        float max = 1f;
        for (float v : data) {
            if (Float.isNaN(v))
                continue;
            if (v < min)
                min = v;
            if (v > max)
                max = v;
        }
        // Constant image: OpenCV copies the source unchanged.
        if (Math.abs(min - max) < FLT_EPSILON)
            return data.clone();

        int bins = EXP_BINS_PER_CHANNEL;
        float len = (max - min);
        float scaleIndex = bins / len;
        float[] expLut = new float[bins + 2];
        float lastExpVal = 1.0f;
        for (int i = 0; i <= bins + 1; i++) {
            if (lastExpVal > 0.0f) {
                double v = (double) i / scaleIndex;
                expLut[i] = (float) Math.exp(v * v * gaussColorCoeff);
                lastExpVal = expLut[i];
            } else {
                expLut[i] = 0.0f;
            }
        }

        Neighborhood nb = neighborhood(radius, sigmaS, false);

        float[] out = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float rval = data[y * w + x];
                boolean rNan = Float.isNaN(rval);
                float sum = 0f;
                float wsum = 0f;
                for (int k = 0; k < nb.count; k++) {
                    float val = neighborValue(data, w, h, x, y, nb.di[k], nb.dj[k]);
                    if (Float.isNaN(val))
                        continue;
                    float alpha = Math.abs(val - rval) * scaleIndex;
                    int idx = (int) Math.floor(alpha);
                    if (idx > bins)
                        idx = bins;
                    float frac = alpha - idx;
                    float colorWeight = rNan ? 1.0f : expLut[idx] + frac * (expLut[idx + 1] - expLut[idx]);
                    float weight = nb.spaceWeight[k] * colorWeight;
                    wsum += weight;
                    sum += val * weight;
                }
                out[y * w + x] = rNan ? sum / wsum : (sum + rval) / (wsum + 1.0f);
            }
        }
        return out;
    }

    /**
     * The filter radius, following OpenCV: {@code diameter / 2} when {@code diameter > 0},
     * otherwise {@code round(sigmaSpace * 1.5)}, minimum 1.
     *
     * @param sigmaSpace the (already clamped to at least 1) spatial sigma
     */
    private int radius(double sigmaSpace) {
        int radius;
        if (diameter <= 0)
            radius = (int) Math.round(sigmaSpace * 1.5);
        else
            radius = diameter / 2;
        return Math.max(radius, 1);
    }

    /**
     * Collects the disc-shaped neighborhood offsets and their spatial weights.
     *
     * @param radius        the disc radius
     * @param sigmaSpace    the (already clamped to at least 1) spatial sigma
     * @param includeCenter whether the center offset (0,0) is part of the neighborhood
     */
    private Neighborhood neighborhood(int radius, double sigmaSpace, boolean includeCenter) {
        double gaussSpaceCoeff = -0.5 / (sigmaSpace * sigmaSpace);
        int capacity = (radius * 2 + 1) * (radius * 2 + 1);
        int[] di = new int[capacity];
        int[] dj = new int[capacity];
        float[] spaceWeight = new float[capacity];
        int count = 0;
        for (int i = -radius; i <= radius; i++) {
            for (int j = -radius; j <= radius; j++) {
                if (!includeCenter && i == 0 && j == 0)
                    continue;
                double r = Math.sqrt((double) i * i + (double) j * j);
                if (r > radius)
                    continue;
                di[count] = i;
                dj[count] = j;
                spaceWeight[count] = (float) Math.exp(r * r * gaussSpaceCoeff);
                count++;
            }
        }
        return new Neighborhood(di, dj, spaceWeight, count);
    }

    /**
     * Reads a neighborhood pixel value, extrapolating outside the image according to the border
     * type. For {@link BilateralBorderType#Constant} out-of-range pixels read as 0.
     */
    private float neighborValue(float[] data, int w, int h, int cx, int cy, int di, int dj) {
        int px = borderIndex(cx + di, w);
        int py = borderIndex(cy + dj, h);
        if (borderType == BilateralBorderType.Constant) {
            if (px < 0 || py < 0)
                return 0f;
        }
        return data[py * w + px];
    }

    /**
     * Maps an out-of-bounds coordinate back into {@code [0, len)} for the current border type,
     * mirroring OpenCV's {@code borderInterpolate}. Returns {@code -1} for
     * {@link BilateralBorderType#Constant} out-of-range positions.
     */
    private int borderIndex(int p, int len) {
        if (p >= 0 && p < len)
            return p;
        switch (borderType) {
            case Replicate:
                return p < 0 ? 0 : len - 1;
            case Reflect:
            case Reflect101:
                int delta = borderType == BilateralBorderType.Reflect101 ? 1 : 0;
                if (len == 1)
                    return 0;
                do {
                    if (p < 0)
                        p = -p - 1 + delta;
                    else
                        p = len - 1 - (p - len) - delta;
                } while (p < 0 || p >= len);
                return p;
            case Wrap:
                if (p < 0)
                    p -= ((p - len + 1) / len) * len;
                if (p >= len)
                    p %= len;
                return p;
            case Constant:
                return -1;
            default:
                throw new IllegalArgumentException("Unknown border type: " + borderType);
        }
    }

    private static int clampByte(float value) {
        int rounded = (int) Math.round(value);
        return Math.max(0, Math.min(255, rounded));
    }

    /**
     * The precomputed disc-shaped neighborhood offsets and spatial weights.
     */
    private static final class Neighborhood {
        final int[] di;
        final int[] dj;
        final float[] spaceWeight;
        final int count;

        Neighborhood(int[] di, int[] dj, float[] spaceWeight, int count) {
            this.di = di;
            this.dj = dj;
            this.spaceWeight = spaceWeight;
            this.count = count;
        }
    }

    @SetJIPipeDocumentation(name = "Sigma (Color)", description = "Filter sigma in the color space. A larger value of the parameter means that farther colors within the pixel neighborhood (see sigmaSpace) will be mixed together, resulting in larger areas of semi-equal color. ")
    @JIPipeParameter("sigma-color")
    public double getSigmaColor() {
        return sigmaColor;
    }

    @JIPipeParameter("sigma-color")
    public void setSigmaColor(double sigmaColor) {
        this.sigmaColor = sigmaColor;
    }

    @SetJIPipeDocumentation(name = "Sigma (Space)", description = "Filter sigma in the coordinate space. A larger value of the parameter means that farther pixels will influence each other as long as their colors are close enough (see sigmaColor). " +
            "When d>0, it specifies the neighborhood size regardless of sigmaSpace. Otherwise, d is proportional to sigmaSpace. ")
    @JIPipeParameter("sigma-space")
    public double getSigmaSpace() {
        return sigmaSpace;
    }

    @JIPipeParameter("sigma-space")
    public void setSigmaSpace(double sigmaSpace) {
        this.sigmaSpace = sigmaSpace;
    }

    @SetJIPipeDocumentation(name = "Border type", description = "Border mode used to extrapolate pixels outside of the image")
    @JIPipeParameter("border-type")
    public BilateralBorderType getBorderType() {
        return borderType;
    }

    @JIPipeParameter("border-type")
    public void setBorderType(BilateralBorderType borderType) {
        this.borderType = borderType;
    }

    @SetJIPipeDocumentation(name = "Diameter", description = "Diameter of each pixel neighborhood that is used during filtering. If it is non-positive, it is computed from sigmaSpace.")
    @JIPipeParameter("diameter")
    public int getDiameter() {
        return diameter;
    }

    @JIPipeParameter("diameter")
    public void setDiameter(int diameter) {
        this.diameter = diameter;
    }
}
