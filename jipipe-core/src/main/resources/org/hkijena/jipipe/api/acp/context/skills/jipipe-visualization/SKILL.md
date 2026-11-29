---
name: jipipe-visualization
description: Load when the request needs plots, overlay images, LUTs, viewer windows, or exports of results.
---

# jipipe-visualization

This skill covers making results visible: plot nodes on tables, overlays of ROIs on images, LUTs, the viewer windows, and the export nodes. The domain skills (jipipe-image-analysis, jipipe-data-tables, jipipe-machine-learning) name when a visual check is mandatory; this skill explains the mechanics.

## Workflow

1. Pick the plot for the question. plot-table:plot-histogram for distributions, plot-table:plot-xy-scatter and plot-table:plot-xy-line for relations and trends, plot-table:plot-category-bar and plot-table:plot-category-line for grouped comparisons, plot-table:plot-box-and-whisker for spread per group. Every plot node consumes a results table and produces an image.
2. Build overlay images. ij1-roi-set-properties assigns colors, ij1-roi-to-rgb draws the ROIs onto an image, ij1-color-blend-images composites channels, ij1-set-lut-from-color-map applies a LUT before display, and ij1-calibration-copy-physical-dimensions keeps the pixel size of the source (in 3D: ij3d-roi-change-properties and ij3d-roi-convert-to-rgb).
3. Show and export. open_data_viewer opens a data result, goto_viewer_row jumps to a table row, get_viewer_state reads what is on screen, and export_data writes results to files. The graph nodes iji-export-image-v2, iji-export-table-v2 (or iji-export-table-as-xlsx-v2), and export-data-by-parameter-v2 export from the pipeline itself, and export_graph_image renders the pipeline graph. screenshot_canvas, screenshot_minimap, and screenshot_window capture the app for the user.

## Typical pipeline shape

- The standard result tail: table-merge-tables, plot-table:plot-histogram, iji-export-image-v2 (26 of the 60 example workflows, for example Angela_Roots_38.jip and Annamaria_12.jip).
- The standard overlay tail: ij1-roi-set-properties, ij1-roi-to-rgb, ij1-color-blend-images, ij1-calibration-copy-physical-dimensions, iji-export-image-v2 (Clara_09.jip, Mona_04.jip, AdrianFeile_VibrioOnChip_06.jip).
- Group comparisons: table-merge-tables into plot-table:plot-xy-scatter (BloodVessels_04.jip) or plot-table:plot-xy-line for spectra (FISH_19.jip, Mona_06.jip).

## Plot limits and how to go beyond them

- Plot grouping is annotation-driven: the tables that arrive together in one iteration step (matched #-annotation values) become the series of ONE plot; tables with different annotation values become separate plots (4 per-image tables give 4 single-series plots - which is often the better deliverable). A combined multi-series plot needs the tables in one group; a merged single table gives one series.
- The JFreeChart plot nodes cover the standard statistics plots. For anything beyond them (custom aesthetics, annotated heatmaps, complex statistical figures), do not force the plot nodes: use the Python nodes (the JIPipe-shipped CPython runtime comes with matplotlib; see https://applied-systems-biology.github.io/JIPipe-Documentation/python-integration.html), the R integration for statistical figures (https://applied-systems-biology.github.io/JIPipe-Documentation/r-integration.html), or the ImageJ macro nodes when the user has a macro or needs an ImageJ function (https://applied-systems-biology.github.io/JIPipe-Documentation/imagej-macro-support.html).

## Deeper knowledge

Search the knowledge base with the search_knowledge operation in the domains bioimage-analysis and tables. Expect kinds pattern for the plot and overlay chains and node-note for LUT and calibration caveats.
