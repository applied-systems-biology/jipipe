---
name: jipipe-machine-learning
description: Load when the request uses Cellpose or other deep learning models for segmentation, denoising, or training inside a pipeline.
---

# jipipe-machine-learning

This skill covers deep learning in JIPipe, mostly Cellpose: importing pretrained models, running inference, denoising, and training on your own data. For classical thresholding use the jipipe-image-analysis skill.

## Workflow

1. Import the model first. import-cellpose-4.x-pretrained-segmentation-model, import-cellpose-3.x-pretrained-segmentation-model, or import-cellpose-2.x-pretrained-model loads a pretrained segmentation model, import-cellpose-3.x-pretrained-denoise-model a denoising model. The model is data that flows into the inference node.
2. Run inference. cellpose-segmentation-inference-4.x or cellpose-segmentation-inference-3.x for recent models (cellpose-inference-2.x for old ones), cellpose-denoise-inference-3.x to denoise first. The output is ROIs or label images, not a plain mask.
3. Post-filter the objects. ij1-roi-filter-statistics drops objects by size or shape before anything is measured, then the mask and ROI family (ij1-roi-to-mask, ij1-morph-operation2d, ij1-roi-from-mask) cleans up as in the jipipe-image-analysis skill.
4. Train only when the user asks for it. Training pairs images and ground-truth masks with distribute-data and annotate-with-data, then cellpose-segmentation-training-4.x or cellpose-segmentation-training-3.x (CellposeTraining.jip and FindPores_DL_09.jip both keep training in their own compartment).

## Typical pipeline shape

- Inference and cleanup: import the pretrained model, cellpose-segmentation-inference-3.x, ij1-roi-filter-statistics, then ROI cleanup and overlay (FindPores_DL_09.jip runs prediction in its own compartment and keeps training separate; Phagocytosis_Simran_07.jip applies the same shape to spore data).
- Training: import-imagej-imgplus-from-file and import-imagej-roi-from-file, ij1-roi-to-mask, ij1-morph-operation2d, distribute-data with annotate-with-data, cellpose-segmentation-training-3.x (CellposeTraining.jip).

## Validate visually

Inference quality is invisible in numbers alone: overlay the predicted ROIs on the raw image with ij1-roi-to-rgb and ij1-color-blend-images, and compare with the input side by side using open_data_viewer or screenshot_canvas; plot the object size distribution with plot-table:plot-histogram and look for degenerate tiny or huge objects that a filter should drop. A result the user cannot see is not validated; do not declare an analysis done before its visual check exists.

## Deeper knowledge

Search the knowledge base with the search_knowledge operation in the domains bioimage-analysis, integration, and data-management. Expect kinds pattern for the inference and training chains and mistake for model version and input-size traps.
