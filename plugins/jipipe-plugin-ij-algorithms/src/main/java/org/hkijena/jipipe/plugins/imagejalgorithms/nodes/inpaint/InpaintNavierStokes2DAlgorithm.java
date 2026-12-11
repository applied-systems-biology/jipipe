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

import ij.process.ByteProcessor;
import ij.process.FloatProcessor;
import org.hkijena.jipipe.api.AddJIPipeCitation;
import org.hkijena.jipipe.api.ConfigureJIPipeNode;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.taxonomy.frameworks.ImageJ1Framework;
import org.hkijena.jipipe.api.nodes.taxonomy.functions.images.PreprocessingFunction;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.ImagePlusData;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.greyscale.ImagePlusGreyscaleMaskData;

import static org.hkijena.jipipe.api.nodes.taxonomy.JIPipeNodeTaxonomySpatialDimension.SPATIAL_2D;

/**
 * Native inpainting with the Navier-Stokes method of Bertalmio et al., ported from OpenCV 4.9.0.
 * Replaces the retired OpenCV inpainting node (Navier-Stokes method).
 * <p>
 * Mask note: this node fills every non-zero mask pixel. The retired OpenCV node built its mask
 * with a conversion that treated only values greater than 1 as fill area, so a saved mask that
 * contains pixels with the value exactly 1 fills slightly more after migrating to this node.
 */
@SetJIPipeDocumentation(name = "Inpaint image (Navier-Stokes) 2D", description = "Applies an algorithm for inpainting (content-aware fill) that attempts to fill in masked areas based on the surrounding image information. This node replaces the retired OpenCV inpainting node and applies the Navier-Stokes method. Supported inputs are 8-bit, 16-bit unsigned, and 32-bit float 1-channel images, and 8-bit 3-channel images; if higher-dimensional data is provided, the inpainting is applied to each 2D slice. A mask with a single slice is applied to all slices. Unlike the retired OpenCV node, which treated only mask values greater than 1 as fill area, every non-zero mask value is inpainted: masks migrated from saved projects may therefore fill slightly more.")
@ConfigureJIPipeNode(function = PreprocessingFunction.class, framework = ImageJ1Framework.class, spatialDimensions = {SPATIAL_2D})
@AddJIPipeInputSlot(value = ImagePlusData.class, name = "Input", create = true, description = "Input 8-bit, 16-bit unsigned or 32-bit float 1-channel or 8-bit 3-channel image. ")
@AddJIPipeInputSlot(value = ImagePlusGreyscaleMaskData.class, name = "Mask", create = true, description = "Inpainting mask, 8-bit 1-channel image. Non-zero pixels indicate the area that needs to be inpainted.")
@AddJIPipeOutputSlot(value = ImagePlusData.class, name = "Output", create = true)
@AddJIPipeCitation("Bertalmio, M.; Bertozzi, A.; Sapiro, G.: \"Navier-Stokes, Fluid Dynamics, and Image and Video Inpainting\", IEEE CVPR 2001")
public class InpaintNavierStokes2DAlgorithm extends Inpaint2DAlgorithm {

    public InpaintNavierStokes2DAlgorithm(JIPipeNodeInfo info) {
        super(info);
    }

    public InpaintNavierStokes2DAlgorithm(InpaintNavierStokes2DAlgorithm other) {
        super(other);
    }

    @Override
    protected void inpaint(FloatProcessor image, ByteProcessor mask, int radius, OutputDepth depth) {
        inpaintNavierStokes(image, mask, radius, depth);
    }
}
