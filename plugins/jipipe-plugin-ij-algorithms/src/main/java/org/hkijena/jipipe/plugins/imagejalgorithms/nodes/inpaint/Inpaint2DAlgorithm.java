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
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.ShortProcessor;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.ImagePlusData;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.greyscale.ImagePlusGreyscaleMaskData;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.ImageJIterationUtils;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.dimensions.ImageSliceIndex;

import java.util.Arrays;
import java.util.PriorityQueue;

/**
 * Abstract base for the native JIPipe inpainting nodes. The numerics are ported from OpenCV 4.9.0
 * ({@code photo/src/inpaint.cpp}) and replace the retired OpenCV inpainting node (the ShiftMap
 * variant is not ported). Both methods flood the masked area in the fast marching method (FMM)
 * order: the Telea method ({@link #inpaintTelea}) computes a weighted average of known neighbors
 * plus a directional gradient correction, and the Navier-Stokes method
 * ({@link #inpaintNavierStokes}) weights the neighbors by their gradient alignment.
 * <p>
 * The port keeps the exact OpenCV machinery: the image and mask work on arrays padded with a
 * one-pixel border; the flag image uses KNOWN (0), BAND (1), INSIDE (2), and CHANGE (3); the
 * distance map starts at 1.0e6; the initial queue holds the dilated-mask ring at distance 0. Every
 * INSIDE pixel is promoted to BAND and processed exactly once, so the queue always drains. This
 * also holds for masks that touch the image border: the padded border ring is KNOWN, so the FMM
 * never promotes or reads beyond the padded arrays.
 * <p>
 * Deliberate OpenCV behaviors that are kept: the radius is clamped to 1..100; the Telea result
 * carries the {@code +0.5} rounding offset of the 8-bit path (also applied to float images); the
 * distance-map gradient stencil reads the central difference with a factor of 2; a mask that
 * covers the whole image leaves the image unchanged (the queue initialization finds no ring).
 * A mask with a single slice applies to all slices, like in the retired node.
 * <p>
 * Like OpenCV's {@code data_type} template parameter, the output depth selects the write
 * semantics: the float path stores every filled value unchanged, while the integer depths
 * (8-bit, 16-bit, and each RGB channel) quantize each written pixel with
 * {@code cv::saturate_cast} (cvRound, which rounds half-to-even, saturated into the value
 * range), so all later stencil reads see the quantized values, exactly as the uchar and ushort
 * instantiations of {@code icvTeleaInpaintFMM} and {@code icvNSInpaintFMM} do.
 */
public abstract class Inpaint2DAlgorithm extends JIPipeIteratingAlgorithm {

    /**
     * The quantization of filled pixels, mirroring OpenCV's {@code data_type} template parameter.
     */
    enum OutputDepth {

        /** 32-bit float output: filled values are stored unchanged. */
        FLOAT,

        /** 8-bit unsigned output: filled values are quantized with saturate_cast to 0..255. */
        U8,

        /** 16-bit unsigned output: filled values are quantized with saturate_cast to 0..65535. */
        U16
    }

    /**
     * Flag of the padded flag image: pixel outside the mask and already processed (ported from
     * OpenCV's {@code KNOWN}).
     */
    private static final byte FMM_KNOWN = 0;

    /**
     * Flag of the padded flag image: pixel on the narrow band that will be processed next (ported
     * from OpenCV's {@code BAND}).
     */
    private static final byte FMM_BAND = 1;

    /**
     * Flag of the padded flag image: unknown pixel inside the mask (ported from OpenCV's
     * {@code INSIDE}).
     */
    private static final byte FMM_INSIDE = 2;

    /**
     * Flag of the padded flag image: temporarily marks processed pixels of the negative (outside)
     * distance flood (ported from OpenCV's {@code CHANGE}).
     */
    private static final byte FMM_CHANGE = 3;

    /**
     * Initial value of the distance map (ported from OpenCV, where {@code t} is set to
     * {@code 1.0e6f}).
     */
    private static final float DISTANCE_INIT = 1.0e6f;

    private int radius = 3;

    protected Inpaint2DAlgorithm(JIPipeNodeInfo info) {
        super(info);
    }

    protected Inpaint2DAlgorithm(Inpaint2DAlgorithm other) {
        super(other);
        this.radius = other.radius;
    }

    /**
     * Fills the masked (non-zero mask) pixels of the image in place with the node's method,
     * quantizing written pixels for the given output depth.
     */
    protected abstract void inpaint(FloatProcessor image, ByteProcessor mask, int radius, OutputDepth depth);

    @Override
    public boolean supportsParallelization() {
        return false;
    }

    @Override
    protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext, JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
        ImagePlusData inputData = iterationStep.getInputData("Input", ImagePlusData.class, progressInfo);
        ImagePlusData maskData = iterationStep.getInputData("Mask", ImagePlusGreyscaleMaskData.class, progressInfo);
        ImagePlus inputImage = inputData.getImage();
        ImagePlus maskImage = maskData.getImage();
        if (maskImage.getWidth() != inputImage.getWidth() || maskImage.getHeight() != inputImage.getHeight()) {
            throw new IllegalArgumentException("Mask and input image must have the same size! (mask: " + maskImage.getWidth() + "x" + maskImage.getHeight() + ", image: " + inputImage.getWidth() + "x" + inputImage.getHeight() + ")");
        }
        ImagePlus outputImage = ImageJIterationUtils.generateForEachIndexedZCTSlice(inputImage,
                (ip, index) -> inpaintSlice(ip, maskProcessorForSlice(maskImage, index)), progressInfo);
        iterationStep.addOutputData(getFirstOutputSlot(), new ImagePlusData(outputImage), progressInfo);
    }

    /**
     * Returns the mask processor for the given slice index. A single-slice mask applies to all
     * slices, which is the mask expansion the retired OpenCV node applied via
     * {@code getImageOrExpand} (same pattern as the JIPipe mask utilities).
     */
    private static ImageProcessor maskProcessorForSlice(ImagePlus maskImage, ImageSliceIndex index) {
        if (maskImage.getStackSize() > 1) {
            return maskImage.getStack().getProcessor(index.zeroSliceIndexToOneStackIndex(maskImage));
        } else {
            return maskImage.getProcessor();
        }
    }

    /**
     * Inpaints a single 2D slice and returns a new processor of the same type. All supported
     * types are converted to float (per channel for RGB), inpainted, and converted back.
     */
    private ImageProcessor inpaintSlice(ImageProcessor ip, ImageProcessor maskProcessor) {
        int width = ip.getWidth();
        int height = ip.getHeight();
        ByteProcessor mask = toMaskProcessor(maskProcessor);

        if (ip instanceof ColorProcessor cp) {
            float[] red = new float[width * height];
            float[] green = new float[width * height];
            float[] blue = new float[width * height];
            int[] alpha = new int[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int pixel = cp.getPixel(x, y);
                    red[y * width + x] = (pixel >> 16) & 0xff;
                    green[y * width + x] = (pixel >> 8) & 0xff;
                    blue[y * width + x] = pixel & 0xff;
                    alpha[y * width + x] = (pixel >>> 24) & 0xff;
                }
            }
            // Each RGB channel is inpainted separately with the uchar write semantics. The
            // Telea weights derive from the distance map and the mask only; the Navier-Stokes
            // weights additionally involve the gradient of the channel being inpainted (still
            // that channel's own data only, so the channels stay independent).
            inpaint(new FloatProcessor(width, height, red), mask, radius, OutputDepth.U8);
            inpaint(new FloatProcessor(width, height, green), mask, radius, OutputDepth.U8);
            inpaint(new FloatProcessor(width, height, blue), mask, radius, OutputDepth.U8);
            int[] pixels = new int[width * height];
            for (int i = 0; i < width * height; i++) {
                pixels[i] = ((alpha[i] & 0xff) << 24) | ((saturate8(red[i]) & 0xff) << 16)
                        | ((saturate8(green[i]) & 0xff) << 8) | (saturate8(blue[i]) & 0xff);
            }
            return new ColorProcessor(width, height, pixels);
        }

        float[] data = new float[width * height];
        if (ip instanceof FloatProcessor fp) {
            data = ((float[]) fp.getPixels()).clone();
        } else {
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    data[y * width + x] = ip.getf(x, y);
                }
            }
        }
        inpaint(new FloatProcessor(width, height, data), mask, radius, outputDepthOf(ip));

        if (ip instanceof ByteProcessor) {
            ByteProcessor result = new ByteProcessor(width, height);
            for (int i = 0; i < width * height; i++) {
                result.set(i, saturate8(data[i]));
            }
            return result;
        }
        if (ip instanceof ShortProcessor) {
            ShortProcessor result = new ShortProcessor(width, height);
            for (int i = 0; i < width * height; i++) {
                result.set(i, saturate16(data[i]));
            }
            return result;
        }
        if (ip instanceof FloatProcessor) {
            return new FloatProcessor(width, height, data);
        }
        throw new IllegalArgumentException("The inpainting only supports 8-bit, 16-bit unsigned, and 32-bit float greyscale images, and 8-bit RGB images, but got: " + ip.getClass().getSimpleName());
    }

    /**
     * Returns the output quantization of OpenCV's {@code data_type} instantiation for the slice
     * type: integer depths quantize each written pixel, float stores it unchanged.
     */
    private static OutputDepth outputDepthOf(ImageProcessor ip) {
        if (ip instanceof ByteProcessor || ip instanceof ColorProcessor) {
            return OutputDepth.U8;
        }
        if (ip instanceof ShortProcessor) {
            return OutputDepth.U16;
        }
        return OutputDepth.FLOAT;
    }

    /**
     * Returns the mask as 8-bit processor (non-zero = fill). Non-8-bit masks are converted.
     */
    private static ByteProcessor toMaskProcessor(ImageProcessor maskProcessor) {
        if (maskProcessor instanceof ByteProcessor bp) {
            return bp;
        }
        ByteProcessor result = new ByteProcessor(maskProcessor.getWidth(), maskProcessor.getHeight());
        for (int y = 0; y < maskProcessor.getHeight(); y++) {
            for (int x = 0; x < maskProcessor.getWidth(); x++) {
                result.setf(x, y, maskProcessor.getf(x, y));
            }
        }
        return result;
    }

    /**
     * Applies OpenCV's write of the {@code data_type} instantiation: integer depths quantize the
     * value with {@code saturate_cast} (cvRound rounds half-to-even, saturated into the value
     * range), the float instantiation stores it unchanged.
     */
    private static float quantizeWrite(double value, OutputDepth depth) {
        switch (depth) {
            case U8:
                return Math.max(0, Math.min(255, (int) Math.rint(value)));
            case U16:
                return Math.max(0, Math.min(65535, (int) Math.rint(value)));
            default:
                return (float) value;
        }
    }

    private static int saturate8(float value) {
        int rounded = (int) Math.rint(value);
        return Math.max(0, Math.min(255, rounded));
    }

    private static int saturate16(float value) {
        int rounded = (int) Math.rint(value);
        return Math.max(0, Math.min(65535, rounded));
    }

    /**
     * Telea (2004) inpainting: fills the masked pixels along the FMM order with the
     * radius-weighted contribution of known neighbors plus a gradient correction. This is the
     * 32-bit float path: filled values are stored unrounded.
     *
     * @param image the image, modified in place
     * @param mask  the mask, non-zero pixels are filled
     * @param radius the neighborhood radius, clamped to 1..100
     */
    public static void inpaintTelea(FloatProcessor image, ByteProcessor mask, int radius) {
        inpaintFMM(image, mask, radius, true, OutputDepth.FLOAT);
    }

    /**
     * Telea (2004) inpainting with the write semantics of OpenCV's integer-depth instantiations:
     * every filled pixel is quantized ({@code saturate_cast} with half-to-even cvRound) so
     * subsequent reads see the quantized values.
     *
     * @param image the image, modified in place
     * @param mask  the mask, non-zero pixels are filled
     * @param radius the neighborhood radius, clamped to 1..100
     * @param depth the output quantization of the written pixels
     */
    static void inpaintTelea(FloatProcessor image, ByteProcessor mask, int radius, OutputDepth depth) {
        inpaintFMM(image, mask, radius, true, depth);
    }

    /**
     * Navier-Stokes (Bertalmio et al.) inpainting: fills the masked pixels along the FMM order,
     * weighting known neighbors by their isophote (gradient) alignment. This is the 32-bit float
     * path: filled values are stored unrounded.
     *
     * @param image the image, modified in place
     * @param mask  the mask, non-zero pixels are filled
     * @param radius the neighborhood radius, clamped to 1..100
     */
    public static void inpaintNavierStokes(FloatProcessor image, ByteProcessor mask, int radius) {
        inpaintFMM(image, mask, radius, false, OutputDepth.FLOAT);
    }

    /**
     * Navier-Stokes (Bertalmio et al.) inpainting with the write semantics of OpenCV's
     * integer-depth instantiations: every filled pixel is quantized ({@code saturate_cast} with
     * half-to-even cvRound) so subsequent reads see the quantized values.
     *
     * @param image the image, modified in place
     * @param mask  the mask, non-zero pixels are filled
     * @param radius the neighborhood radius, clamped to 1..100
     * @param depth the output quantization of the written pixels
     */
    static void inpaintNavierStokes(FloatProcessor image, ByteProcessor mask, int radius, OutputDepth depth) {
        inpaintFMM(image, mask, radius, false, depth);
    }

    /**
     * The shared FMM inpainting (ported from {@code icvInpaint}), parameterized by the method.
     */
    private static void inpaintFMM(FloatProcessor image, ByteProcessor mask, int radius, boolean telea, OutputDepth depth) {
        final int rows = image.getHeight();
        final int cols = image.getWidth();
        final float[] out = (float[]) image.getPixels();
        final byte[] maskPixels = (byte[]) mask.getPixels();

        // OpenCV clamps the radius into [1, 100].
        int range = Math.max(Math.min((int) Math.round(radius), 100), 1);

        final int erows = rows + 2;
        final int ecols = cols + 2;

        // The padded work arrays of icvInpaint: flag image (f), distance map (t), mask, and band.
        byte[] f = new byte[erows * ecols];
        float[] t = new float[erows * ecols];
        Arrays.fill(t, DISTANCE_INIT);
        byte[] maskP = new byte[erows * ecols];
        byte[] band = new byte[erows * ecols];

        // COPY_MASK_BORDER1_C1: non-zero mask pixels become INSIDE, shifted by the border.
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                if (maskPixels[y * cols + x] != 0) {
                    maskP[(y + 1) * ecols + (x + 1)] = FMM_INSIDE;
                }
            }
        }

        // band = dilate(mask, cross), then band -= mask: the ring around the mask.
        dilateCross(maskP, band, erows, ecols);
        if (countNonZero(band) <= 0) {
            return; // OpenCV: Heap->Init(band) fails for an empty mask; the output stays the copy.
        }
        subtract(band, maskP);
        clearBorder1(band, erows, ecols);

        // cvSet(f, BAND, band); cvSet(f, INSIDE, mask); cvSet(t, 0, band): the band and the mask
        // are disjoint, so one pass sets all three.
        for (int idx = 0; idx < f.length; idx++) {
            if (band[idx] != 0) {
                f[idx] = FMM_BAND;
                t[idx] = 0;
            } else if (maskP[idx] != 0) {
                f[idx] = FMM_INSIDE;
            }
        }

        // Heap->Add(band): the ring enters the queue at distance 0.
        FMMQueue heap = new FMMQueue();
        for (int y = 0; y < erows; y++) {
            for (int x = 0; x < ecols; x++) {
                if (band[y * ecols + x] != 0) {
                    heap.push(y, x, 0f);
                }
            }
        }

        if (telea) {
            // out = dilate(mask, rect) - mask - band: the region whose (negative) distances the
            // Telea weights need. The queue pool of OpenCV is sized before the band subtraction,
            // so the emptiness check must run at the same point.
            byte[] ring = new byte[erows * ecols];
            dilateRect(maskP, ring, erows, ecols, range);
            subtract(ring, maskP);
            if (countNonZero(ring) <= 0) {
                return; // OpenCV: Out->Init(out) fails; the output stays the copy.
            }
            FMMQueue outHeap = new FMMQueue();
            for (int y = 0; y < erows; y++) {
                for (int x = 0; x < ecols; x++) {
                    if (band[y * ecols + x] != 0) {
                        outHeap.push(y, x, 0f);
                    }
                }
            }
            subtract(ring, band);
            clearBorder1(ring, erows, ecols);
            calcFMM(ring, t, outHeap, erows, ecols, true);
            teleaInpaintFMM(f, t, out, heap, range, erows, ecols, cols, depth);
        } else {
            navierStokesInpaintFMM(f, t, out, heap, range, erows, ecols, cols, depth);
        }
    }

    /**
     * Ported from {@code icvCalcFMM}: floods the distance map over the INSIDE pixels of f, queued
     * at the outside of the band. With {@code negate}, processed pixels end with a negative
     * distance (the signed distance outside the mask, used by the Telea level-set weight).
     */
    private static void calcFMM(byte[] f, float[] t, FMMQueue heap, int erows, int ecols, boolean negate) {
        while (true) {
            FMMQueue.Entry entry = heap.pop();
            if (entry == null) {
                break;
            }
            int ii = entry.i();
            int jj = entry.j();
            f[ii * ecols + jj] = negate ? FMM_CHANGE : FMM_KNOWN;
            for (int q = 0; q < 4; q++) {
                int i = q == 0 ? ii - 1 : q == 2 ? ii + 1 : ii;
                int j = q == 1 ? jj - 1 : q == 3 ? jj + 1 : jj;
                // OpenCV checks (i<=0)||(j<=0)||(i>f->rows)||(j>f->cols) here. The tighter bound is
                // equivalent: the padded border of f is KNOWN (it is cleared before the call), so
                // the border pixels would fail the INSIDE check below anyway.
                if (i <= 0 || j <= 0 || i >= erows - 1 || j >= ecols - 1) {
                    continue;
                }
                int idx = i * ecols + j;
                if (f[idx] == FMM_INSIDE) {
                    float dist = min4(
                            solveEikonal(f, t, i - 1, j, i, j - 1, ecols),
                            solveEikonal(f, t, i + 1, j, i, j - 1, ecols),
                            solveEikonal(f, t, i - 1, j, i, j + 1, ecols),
                            solveEikonal(f, t, i + 1, j, i, j + 1, ecols));
                    t[idx] = dist;
                    f[idx] = FMM_BAND;
                    heap.push(i, j, dist);
                }
            }
        }
        if (negate) {
            for (int idx = 0; idx < f.length; idx++) {
                if (f[idx] == FMM_CHANGE) {
                    f[idx] = FMM_KNOWN;
                    t[idx] = -t[idx];
                }
            }
        }
    }

    /**
     * Ported from {@code FastMarching_solve}: the eikonal solution of the two diagonal neighbors.
     */
    private static float solveEikonal(byte[] f, float[] t, int i1, int j1, int i2, int j2, int ecols) {
        double a11 = t[i1 * ecols + j1];
        double a22 = t[i2 * ecols + j2];
        double m12 = Math.min(a11, a22);
        double sol;
        if (f[i1 * ecols + j1] != FMM_INSIDE) {
            if (f[i2 * ecols + j2] != FMM_INSIDE) {
                if (Math.abs(a11 - a22) >= 1.0) {
                    sol = 1 + m12;
                } else {
                    sol = (a11 + a22 + Math.sqrt(2 - (a11 - a22) * (a11 - a22))) * 0.5;
                }
            } else {
                sol = 1 + a11;
            }
        } else if (f[i2 * ecols + j2] != FMM_INSIDE) {
            sol = 1 + a22;
        } else {
            sol = 1 + m12;
        }
        return (float) sol;
    }

    /**
     * Ported from the 1-channel {@code icvTeleaInpaintFMM<float>}: drains the queue and fills each
     * promoted pixel with the radius-weighted contribution of known neighbors plus the
     * gradient-derived correction term.
     */
    private static void teleaInpaintFMM(byte[] f, float[] t, float[] out, FMMQueue heap, int range, int erows, int ecols, int cols, OutputDepth depth) {
        while (true) {
            FMMQueue.Entry entry = heap.pop();
            if (entry == null) {
                break;
            }
            int ii = entry.i();
            int jj = entry.j();
            f[ii * ecols + jj] = FMM_KNOWN;
            for (int q = 0; q < 4; q++) {
                int i = q == 0 ? ii - 1 : q == 2 ? ii + 1 : ii;
                int j = q == 1 ? jj - 1 : q == 3 ? jj + 1 : jj;
                if (i <= 0 || j <= 0 || i > erows - 1 || j > ecols - 1) {
                    continue;
                }
                int idx = i * ecols + j;
                if (f[idx] == FMM_INSIDE) {
                    float dist = min4(
                            solveEikonal(f, t, i - 1, j, i, j - 1, ecols),
                            solveEikonal(f, t, i + 1, j, i, j - 1, ecols),
                            solveEikonal(f, t, i - 1, j, i, j + 1, ecols),
                            solveEikonal(f, t, i + 1, j, i, j + 1, ecols));
                    t[idx] = dist;

                    // The distance-map gradient at the inpainted pixel (inpaint_point's gradT).
                    float gradTx;
                    if (f[i * ecols + (j + 1)] != FMM_INSIDE) {
                        if (f[i * ecols + (j - 1)] != FMM_INSIDE) {
                            gradTx = (t[i * ecols + (j + 1)] - t[i * ecols + (j - 1)]) * 0.5f;
                        } else {
                            gradTx = t[i * ecols + (j + 1)] - t[idx];
                        }
                    } else {
                        if (f[i * ecols + (j - 1)] != FMM_INSIDE) {
                            gradTx = t[idx] - t[i * ecols + (j - 1)];
                        } else {
                            gradTx = 0;
                        }
                    }
                    float gradTy;
                    if (f[(i + 1) * ecols + j] != FMM_INSIDE) {
                        if (f[(i - 1) * ecols + j] != FMM_INSIDE) {
                            gradTy = (t[(i + 1) * ecols + j] - t[(i - 1) * ecols + j]) * 0.5f;
                        } else {
                            gradTy = t[(i + 1) * ecols + j] - t[idx];
                        }
                    } else {
                        if (f[(i - 1) * ecols + j] != FMM_INSIDE) {
                            gradTy = t[idx] - t[(i - 1) * ecols + j];
                        } else {
                            gradTy = 0;
                        }
                    }

                    float ia = 0;
                    float jx = 0;
                    float jy = 0;
                    float s = 1.0e-20f;
                    for (int k = i - range; k <= i + range; k++) {
                        // OpenCV shifts the stencil rows/cols at the image boundary so the
                        // 3-point stencils stay in bounds (km/kp/lm/lp in inpaint.cpp).
                        int km = k - 1 + (k == 1 ? 1 : 0);
                        int kp = k - 1 - (k == erows - 2 ? 1 : 0);
                        for (int l = j - range; l <= j + range; l++) {
                            int lm = l - 1 + (l == 1 ? 1 : 0);
                            int lp = l - 1 - (l == ecols - 2 ? 1 : 0);
                            if (k > 0 && l > 0 && k < erows - 1 && l < ecols - 1) {
                                int kIdx = k * ecols + l;
                                if (f[kIdx] != FMM_INSIDE && (l - j) * (l - j) + (k - i) * (k - i) <= range * range) {
                                    float ry = i - k;
                                    float rx = j - l;
                                    float len2 = rx * rx + ry * ry;
                                    float dst = (float) (1.0 / (len2 * Math.sqrt(len2)));
                                    float lev = (float) (1.0 / (1 + Math.abs(t[kIdx] - t[idx])));
                                    float dir = rx * gradTx + ry * gradTy;
                                    if (Math.abs(dir) <= 0.01) {
                                        dir = 0.000001f;
                                    }
                                    float w = Math.abs(dst * lev * dir);

                                    // The image gradient at the neighbor (inpaint_point's gradI),
                                    // read from the output image (already-filled pixels included).
                                    float gradIx;
                                    if (f[k * ecols + (l + 1)] != FMM_INSIDE) {
                                        if (f[k * ecols + (l - 1)] != FMM_INSIDE) {
                                            gradIx = (out[km * cols + (lp + 1)] - out[km * cols + (lm - 1)]) * 2.0f;
                                        } else {
                                            gradIx = out[km * cols + (lp + 1)] - out[km * cols + lm];
                                        }
                                    } else {
                                        if (f[k * ecols + (l - 1)] != FMM_INSIDE) {
                                            gradIx = out[km * cols + lp] - out[km * cols + (lm - 1)];
                                        } else {
                                            gradIx = 0;
                                        }
                                    }
                                    float gradIy;
                                    if (f[(k + 1) * ecols + l] != FMM_INSIDE) {
                                        if (f[(k - 1) * ecols + l] != FMM_INSIDE) {
                                            gradIy = (out[(kp + 1) * cols + lm] - out[(km - 1) * cols + lm]) * 2.0f;
                                        } else {
                                            gradIy = out[(kp + 1) * cols + lm] - out[km * cols + lm];
                                        }
                                    } else {
                                        if (f[(k - 1) * ecols + l] != FMM_INSIDE) {
                                            gradIy = out[kp * cols + lm] - out[(km - 1) * cols + lm];
                                        } else {
                                            gradIy = 0;
                                        }
                                    }
                                    ia += w * out[km * cols + lm];
                                    jx -= w * gradIx * rx;
                                    jy -= w * gradIy * ry;
                                    s += w;
                                }
                            }
                        }
                    }
                    // OpenCV adds the 0.5 rounding offset of the 8-bit path for all depths, and
                    // the data_type instantiation quantizes the written value.
                    float sat = (float) (ia / s + (jx + jy) / (Math.sqrt((double) (jx * jx + jy * jy)) + 1.0e-20f) + 0.5f);
                    out[(i - 1) * cols + (j - 1)] = quantizeWrite(sat, depth);

                    f[idx] = FMM_BAND;
                    heap.push(i, j, dist);
                }
            }
        }
    }

    /**
     * Ported from the 1-channel {@code icvNSInpaintFMM<float>}: drains the queue and fills each
     * promoted pixel with the weighted contribution of known neighbors, where the weights come
     * from the neighbor distances and the isophote (gradient) alignment.
     */
    private static void navierStokesInpaintFMM(byte[] f, float[] t, float[] out, FMMQueue heap, int range, int erows, int ecols, int cols, OutputDepth depth) {
        while (true) {
            FMMQueue.Entry entry = heap.pop();
            if (entry == null) {
                break;
            }
            int ii = entry.i();
            int jj = entry.j();
            f[ii * ecols + jj] = FMM_KNOWN;
            for (int q = 0; q < 4; q++) {
                int i = q == 0 ? ii - 1 : q == 2 ? ii + 1 : ii;
                int j = q == 1 ? jj - 1 : q == 3 ? jj + 1 : jj;
                if (i <= 0 || j <= 0 || i > erows - 1 || j > ecols - 1) {
                    continue;
                }
                int idx = i * ecols + j;
                if (f[idx] == FMM_INSIDE) {
                    float dist = min4(
                            solveEikonal(f, t, i - 1, j, i, j - 1, ecols),
                            solveEikonal(f, t, i + 1, j, i, j - 1, ecols),
                            solveEikonal(f, t, i - 1, j, i, j + 1, ecols),
                            solveEikonal(f, t, i + 1, j, i, j + 1, ecols));
                    t[idx] = dist;

                    float ia = 0;
                    float s = 1.0e-20f;
                    for (int k = i - range; k <= i + range; k++) {
                        int km = k - 1 + (k == 1 ? 1 : 0);
                        int kp = k - 1 - (k == erows - 2 ? 1 : 0);
                        for (int l = j - range; l <= j + range; l++) {
                            int lm = l - 1 + (l == 1 ? 1 : 0);
                            int lp = l - 1 - (l == ecols - 2 ? 1 : 0);
                            if (k > 0 && l > 0 && k < erows - 1 && l < ecols - 1) {
                                int kIdx = k * ecols + l;
                                if (f[kIdx] != FMM_INSIDE && (l - j) * (l - j) + (k - i) * (k - i) <= range * range) {
                                    float ry = i - k;
                                    float rx = j - l;
                                    float len2 = rx * rx + ry * ry;
                                    float dst = 1 / (len2 * len2 + 1);

                                    // The absolute image gradient at the neighbor, one-sided at
                                    // the mask boundary.
                                    float gradIx;
                                    if (f[(k + 1) * ecols + l] != FMM_INSIDE) {
                                        if (f[(k - 1) * ecols + l] != FMM_INSIDE) {
                                            gradIx = Math.abs(out[(kp + 1) * cols + lm] - out[kp * cols + lm])
                                                    + Math.abs(out[kp * cols + lm] - out[(km - 1) * cols + lm]);
                                        } else {
                                            gradIx = Math.abs(out[(kp + 1) * cols + lm] - out[kp * cols + lm]) * 2.0f;
                                        }
                                    } else {
                                        if (f[(k - 1) * ecols + l] != FMM_INSIDE) {
                                            gradIx = Math.abs(out[kp * cols + lm] - out[(km - 1) * cols + lm]) * 2.0f;
                                        } else {
                                            gradIx = 0;
                                        }
                                    }
                                    float gradIy;
                                    if (f[k * ecols + (l + 1)] != FMM_INSIDE) {
                                        if (f[k * ecols + (l - 1)] != FMM_INSIDE) {
                                            gradIy = Math.abs(out[km * cols + (lp + 1)] - out[km * cols + lm])
                                                    + Math.abs(out[km * cols + lm] - out[km * cols + (lm - 1)]);
                                        } else {
                                            gradIy = Math.abs(out[km * cols + (lp + 1)] - out[km * cols + lm]) * 2.0f;
                                        }
                                    } else {
                                        if (f[k * ecols + (l - 1)] != FMM_INSIDE) {
                                            gradIy = Math.abs(out[km * cols + lm] - out[km * cols + (lm - 1)]) * 2.0f;
                                        } else {
                                            gradIy = 0;
                                        }
                                    }

                                    gradIx = -gradIx;
                                    float dir = rx * gradIx + ry * gradIy;
                                    if (Math.abs(dir) <= 0.01) {
                                        dir = 0.000001f;
                                    } else {
                                        float gradI2 = gradIx * gradIx + gradIy * gradIy;
                                        dir = (float) (Math.abs(dir) / Math.sqrt((double) (len2 * gradI2)));
                                    }
                                    float w = dst * dir;
                                    ia += w * out[km * cols + lm];
                                    s += w;
                                }
                            }
                        }
                    }
                    // OpenCV's NS instantiation divides in double and quantizes the written
                    // value (saturate_cast of the double result).
                    out[(i - 1) * cols + (j - 1)] = quantizeWrite((double) ia / s, depth);

                    f[idx] = FMM_BAND;
                    heap.push(i, j, dist);
                }
            }
        }
    }

    private static float min4(float a, float b, float c, float d) {
        float ab = Math.min(a, b);
        float cd = Math.min(c, d);
        return Math.min(ab, cd);
    }

    /**
     * Dilates the source into the destination with the 3x3 cross element (OpenCV
     * {@code cv::dilate} with {@code MORPH_CROSS}). Out-of-image pixels do not contribute to the
     * maximum (OpenCV's default dilation border).
     */
    private static void dilateCross(byte[] src, byte[] dst, int erows, int ecols) {
        for (int y = 0; y < erows; y++) {
            for (int x = 0; x < ecols; x++) {
                int v = src[y * ecols + x];
                if (y > 0) {
                    v = Math.max(v, src[(y - 1) * ecols + x]);
                }
                if (y < erows - 1) {
                    v = Math.max(v, src[(y + 1) * ecols + x]);
                }
                if (x > 0) {
                    v = Math.max(v, src[y * ecols + (x - 1)]);
                }
                if (x < ecols - 1) {
                    v = Math.max(v, src[y * ecols + (x + 1)]);
                }
                dst[y * ecols + x] = (byte) v;
            }
        }
    }

    /**
     * Dilates the source into the destination with the square element of radius {@code range}
     * (OpenCV {@code cv::dilate} with the {@code MORPH_RECT} element of size
     * {@code 2*range+1 x 2*range+1}).
     */
    private static void dilateRect(byte[] src, byte[] dst, int erows, int ecols, int range) {
        for (int y = 0; y < erows; y++) {
            for (int x = 0; x < ecols; x++) {
                int v = 0;
                int yFrom = Math.max(0, y - range);
                int yTo = Math.min(erows - 1, y + range);
                int xFrom = Math.max(0, x - range);
                int xTo = Math.min(ecols - 1, x + range);
                for (int ky = yFrom; ky <= yTo && v == 0; ky++) {
                    for (int kx = xFrom; kx <= xTo; kx++) {
                        if (src[ky * ecols + kx] != 0) {
                            v = src[ky * ecols + kx];
                            break;
                        }
                    }
                }
                dst[y * ecols + x] = (byte) v;
            }
        }
    }

    /**
     * Saturated elementwise subtraction of the second padded array from the first (OpenCV
     * {@code cvSub} on 8-bit images).
     */
    private static void subtract(byte[] dst, byte[] src) {
        for (int idx = 0; idx < dst.length; idx++) {
            dst[idx] = (byte) Math.max(0, dst[idx] - src[idx]);
        }
    }

    /**
     * Zeroes the one-pixel border ring (OpenCV's {@code SET_BORDER1_C1}).
     */
    private static void clearBorder1(byte[] image, int erows, int ecols) {
        for (int x = 0; x < ecols; x++) {
            image[x] = 0;
            image[(erows - 1) * ecols + x] = 0;
        }
        for (int y = 1; y < erows - 1; y++) {
            image[y * ecols] = 0;
            image[y * ecols + (ecols - 1)] = 0;
        }
    }

    private static int countNonZero(byte[] image) {
        int count = 0;
        for (byte v : image) {
            if (v != 0) {
                count++;
            }
        }
        return count;
    }

    /**
     * The FMM priority queue, ported from OpenCV's {@code CvPriorityQueueFloat}: entries pop in
     * ascending distance order, and entries with equal distance pop in insertion order.
     */
    private static final class FMMQueue {

        private final PriorityQueue<Entry> queue = new PriorityQueue<>();
        private long sequence;

        void push(int i, int j, float t) {
            queue.add(new Entry(t, i, j, sequence++));
        }

        Entry pop() {
            return queue.poll();
        }

        private static final class Entry implements Comparable<Entry> {
            private final float t;
            private final int i;
            private final int j;
            private final long sequence;

            private Entry(float t, int i, int j, long sequence) {
                this.t = t;
                this.i = i;
                this.j = j;
                this.sequence = sequence;
            }

            private int i() {
                return i;
            }

            private int j() {
                return j;
            }

            @Override
            public int compareTo(Entry other) {
                int c = Float.compare(t, other.t);
                return c != 0 ? c : Long.compare(sequence, other.sequence);
            }
        }
    }

    @SetJIPipeDocumentation(name = "Radius", description = "Radius of a circular neighborhood of each point inpainted that is considered by the algorithm.")
    @JIPipeParameter("radius")
    public int getRadius() {
        return radius;
    }

    @JIPipeParameter("radius")
    public void setRadius(int radius) {
        this.radius = radius;
    }
}
