---
name: jipipe-image-analysis
description: Load when the request touches images, for example importing, preprocessing, thresholding, segmentation, object measurement, or colocalization.
---

# jipipe-image-analysis

This skill covers classical image analysis in JIPipe: importing images, preprocessing, segmentation, object measurement, and colocalization. For deep learning segmentation use the jipipe-machine-learning skill.

## Workflow

1. Import with metadata. import-imagej-bioformats reads microscopy formats, import-folder-list with folder-list-files reads plain image folders, and image-properties-to-annotation plus path-to-annotation-simple tag channel and file metadata so downstream branches can split by annotation.
2. Preprocess minimally. ij1-blur-gaussian2d or ij1-blur-median2d for noise (sigma 2 is the common choice in the example workflows), ij1-contrast-histogram-enhancer to stretch and normalize, ij1-background-rollingball2d for uneven background, and ij1-contrast-illumination-correction2d when illumination drifts across the plate.
3. Segment. For z-stacks first project with ij1-dimensions-extended-depth-of-focus (in Mona_06.jip and Mona_04.jip), then ij1-threshold-auto2d (Otsu is the dominant method), ij1-morph-binary-fillholes2d and ij1-morph-operation2d (erode with a disk of radius 1) to clean the mask, and ij1-analyze-find-particles2d or ij1-binary-connected-component-labeling-3d for objects. In 3D use the ij1-morph-operation3d and ij3d-labels-to-roi family.
4. Measure and hand over. ij1-roi-statistics measures 2D objects, ij3d-measure-roi3d measures 3D objects; route the results tables through the jipipe-data-tables skill.

## Typical pipeline shape

- Classic 2D segmentation: import-imagej-bioformats, image-properties-to-annotation, ij1-blur-median2d, ij1-threshold-auto2d, ij1-analyze-find-particles2d, ij1-roi-to-rgb (Delgir_06.jip, Angela_Roots_38.jip, BacteriaOnAgarPad_Kerstin_26.jip).
- Overlay export at the end: ij1-roi-set-properties, ij1-roi-to-rgb, ij1-color-blend-images, ij1-calibration-copy-physical-dimensions, iji-export-image-v2 (Clara_09.jip, ConfrontationAssay_Mohamed_Jaime_v17.jip); the 3D variant uses ij3d-roi-convert-to-rgb (Manuel_08_3D.jip, Annamaria_16_ERphagy.jip).
- Colocalization: ij1-labels-to-mask on one channel, then ij1-colocalization-coloc2 into the table chain (Franzi_Lara_06.jip, Lukas_CFranke_09.jip).

## Validate visually

Every segmentation must be seen against its input: route the mask or ROIs back over the source image with ij1-roi-to-rgb (2D) or ij3d-roi-convert-to-rgb (3D), blend with ij1-color-blend-images, and check the overlay with open_data_viewer, get_thumbnail, or screenshot_canvas; check measured object sizes as a plot-table:plot-histogram on the results table. A result the user cannot see is not validated; do not declare an analysis done before its visual check exists.

## Deeper knowledge

Search the knowledge base with the search_knowledge operation in the domains bioimage-analysis, file-formats, and data-management. Expect kinds pattern for recurring segmentation and measurement chains, mistake for parameter and calibration traps, and decision-tree for choosing a segmentation method.
