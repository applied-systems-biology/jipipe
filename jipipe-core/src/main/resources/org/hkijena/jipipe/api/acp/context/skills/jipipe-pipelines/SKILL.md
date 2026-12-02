---
name: jipipe-pipelines
description: Load when the request builds, edits, or explains the pipeline graph itself, its compartments, node parameters, or annotation-based data routing.
---

# jipipe-pipelines

This skill covers the graph itself: nodes, connections, compartments, parameters, and the annotation system that routes data through a pipeline.

## Workflow

1. Read the graph before you change it. query_compartments lists the compartments (each is one functional stage), query_graph returns nodes and connections of one compartment or of all, find_nodes locates nodes by name or type, query_node returns the parameters and slots of one node, and get_node_docs explains what a node type does.
2. Edit through the operations. search_nodes or list_algorithms finds the right node type, add_node places it, set_parameter changes a parameter (query_node first - it reports the storage paths set_parameter accepts - and get_parameter_diff shows what changed). HTML text parameters (for example the node description) take formatted HTML; plain text renders literally. add_connection and remove_connection rewire slots, move_node and arrange_nodes tidy the layout (arrange_nodes fits the compartment into view after applying), create_note documents a decision in the graph. clear_cache discards cached results of a node, a compartment, or the project (it asks for its own permission); re-run afterwards to recompute.
3. Build in stages, data management first. Set up the file sources, user paths, and the annotation layer first (which annotation identifies each item at every branch point), run that stage, and verify it with query_data before any processing node exists. Then add one workflow task at a time: before running it, state what the stage's output must look like (expected row count and annotations); run the chain's last node with run_node, query_data the output, and compare. Probe expensive nodes with the batch limit (jipipe:data-batch-generation/limit, for example 0-2) and a small input file before full runs, and check every input slot of a multi-input node (an empty branch pairs with nothing). Never build past a stage whose output does not match; fix annotations and parameters at that stage.
4. Verify against a run. run_node executes the pipeline up to one node, run_compartment runs one compartment, run_pipeline runs everything; get_job_status polls the async job, cancel_job stops it, get_errors and get_log explain a failure.
5. Keep the project consistent. Removing nodes or slots cleans up dangling connections; arrange_nodes, node naming, and notes come after a stage is verified, not at the end; save_project persists a finished, verified change.

## Typical pipeline shape

- Compartments separate the stages: File handler or Preprocessing, then Segmentation, then Analysis or Measurements, then Visualization, then Export (RemoveNoise_v5.jip has file-handling, processing, and postprocessing; FindPores_DL_09.jip separates preprocessing, Cellpose training, prediction, and 3D preparation).
- jipipe:compartment-output hands data from one compartment to the next; it is the most used bridge node across the 60 example workflows shipped with JIPipe.
- Data is routed by annotations, not by graph spaghetti: path-to-annotation-simple tags each file at import, image-properties-to-annotation tags channel metadata, annotate-split-by-annotation fans a stream out per group, and annotation-merge or annotate-data-with-table-values joins branches back. This import, split, and annotate entry pattern appears in about 40 of the 60 example workflows (for example Mona_06.jip, Delgir_06.jip, BacteriaOnAgarPad_Kerstin_26.jip).
- Iteration is annotation-driven: one image pairs with its own ROI list, and merges group rows, by matching #-prefixed text annotation columns. Annotate at the source and let the annotations propagate; a branch that rejoins without the shared annotation fans out (N images x M ROI lists = N times M outputs) or collapses (per-image tables merged into one row). Fix the annotations at the source; never set a merge node's annotation matching to a custom expression such as TRUE, which merges everything into one batch and destroys the per-image grouping. Verify counts after a run: N input images must give N outputs on every branch. The knowledge base entry core-semantics/concepts/annotations-and-batch-processing has the full semantics.

## Deeper knowledge

Search the knowledge base with the search_knowledge operation in the domains core-semantics, running-pipelines, project-management, and parameters. Expect kinds concept and mistake for graph and data-flow questions, decision-tree for how to structure a new pipeline, and node-note for caveats about specific nodes.
