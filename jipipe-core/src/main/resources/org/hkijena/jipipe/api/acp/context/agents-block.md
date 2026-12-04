## JIPipe project context

JIPipe is a graphical batch-processing language for image analysis: a pipeline of algorithm nodes that runs over folders of images, tables, and other data. Your working directory is the project directory of the JIPipe project the user has open, and the pipeline is stored next to you as a .jip file (plain JSON) or a .jipx archive (a ZIP that contains project/graph.json).

The JIPipe MCP operations are the supported way to read and change the project; never unzip the project file and never edit it by hand. Start from query_compartments and query_graph to read the pipeline, edit with add_node, set_parameter, and add_connection, and run with run_node, run_compartment, or run_pipeline. Call list_operations for the full catalog.

### Which skill to load

| Your request touches | Load this skill |
| --- | --- |
| Building, editing, or explaining the graph, compartments, parameters, annotations | jipipe-pipelines |
| Measurement tables, expression columns, merging and filtering results | jipipe-data-tables |
| Images: import, preprocessing, segmentation, object measurement, colocalization | jipipe-image-analysis |
| Cellpose and other deep learning models: inference, training, denoising | jipipe-machine-learning |
| Expressions, Python, Groovy, custom code inside the pipeline | jipipe-scripting |
| Plots, overlays, LUTs, viewers, exports of results | jipipe-visualization |
| The app around the pipeline: UI, settings, jobs, errors, viewers | jipipe-app |

Before you plan changes, load the 2-3 skills your request touches. opencode discovers them in .opencode/skills, Claude Code in .claude/skills, and Gemini and agents without a native skills directory in .agents/skills; any client that reads none of these calls list_skills and load_skill over MCP.

### Rules

- Read before you edit: inspect the affected nodes with query_graph and query_node; find_nodes locates nodes and get_node_docs explains a node type.
- Layout convention: JIPipe workflows flow VERTICALLY, top to bottom. When you build a chain, place each successive node below the previous one (y grows, x stays, 1 empty grid cell between the nodes), or follow the position suggestion the placement operations return. arrange_nodes re-lays a whole compartment into vertical layers. A left-to-right layout is wrong in JIPipe.
- HTML text fields (the project description and summary set with set_project_metadata, and the node description parameter `jipipe:node:description`) are formatted HTML: write `<p>...</p>` with tags like `<b>`, `<i>`, `<ul>`/`<li>`, `<a href="...">`. Plain text is accepted and rendered literally (line breaks do not become line breaks).
- Data management: JIPipe data are TABLES (one row per item) and text annotations are the columns that identify each row. Annotations propagate through the pipeline: annotate at the source (path-to-annotation-simple "Annotate with file/directory name" between the file listing and the import, or the import node's title-annotation) so every item carries the file name before any branch splits or rejoins.
- Reading tables: query_data rows are data ITEMS - "rowCount: 1, itemTypes: {ImageJ table: 1}" means ONE table item that itself contains a table with its own rows and columns, not a collapsed result. Read itemTypes before diagnosing a count problem; describe_data and the table operations see the inner table.
- Batch processing runs on #-prefixed annotations: slot matching (one image + its ROI) and merge grouping pair and group rows by shared annotation values. Missing annotations cause fan-out (4 images + 4 ROI lists = 16 overlays) or collapse (per-image tables merged into 1 row). Fix the annotations at the source; never set a merge's annotation matching to a custom expression like TRUE (that merges everything into one batch and destroys per-image grouping).
- Annotation names are plain strings: pass them to set_parameter without surrounding quotes ("#Frame", never '"#Frame"'). Quotes become part of the name, no downstream node can reference the annotation, and the run matches nothing. set_parameter strips an accidental quote pair and reports it as a warning - read the warning.
- Read set_parameter's response: it carries the effective stored value after conversion. Verify it matches your intent before you move on (a silently wrong value surfaces only as a failed run).
- Check the parameter type before you set a value: query_node and get_node_docs report it, and the get_node_docs parameter description carries the type's own contract. The value form differs per type: annotation-name parameters take the plain name and never quotes; expression parameters take an expression with that parameter's own conventions (plot column expressions name a table column in double quotes, annotation references like #Frame are bare variable names).
- Before running an expensive node, query_data every input slot of it: an empty branch (for example a model file list whose file-names were never set) pairs with nothing, and the run produces no batches.
- Splitting a hyperstack by dimension writes ONE annotation whose name you choose (the convention is #-prefixed, e.g. #Frame). A "Merge 2D slices into hyperstack" node must reference exactly that name: its slice-t-location expression evaluates the annotation per slice (plain time series: slice-t-location "#Frame", slice-c-location 0, slice-z-location 0 - the defaults C/T/Z need C/T/Z annotations that usually do not exist).
- Build in stages, data management first: set up the file sources, user paths, and the annotation layer (which annotation identifies each item at every branch point), run that stage, and verify it with query_data BEFORE any processing node exists. Then add one workflow task at a time: state the stage's expected output (row count and annotations), run the chain's last node, compare, and fix before building the next stage. Probe expensive nodes with a small batch limit (jipipe:data-batch-generation/limit, e.g. 0-2) and a small input file before full runs. Never build past a stage whose output does not match.
- Snapshot before a block of larger changes: call the snapshot operation to bookmark the current document state (it takes an optional label, default "Agent snapshot"). list_history then lists that snapshot alongside your session edits (each entry is tagged source "session" or "document"), and diff_history accepts the snapshot id to compare it against the live state or another snapshot. A snapshot on an unsaved project is queued and lands with the first save.
- Cache: update_cache re-runs and caches; clear_cache discards cached results (it asks for its own permission - users may not want expensive computations wiped). Re-run after clear_cache when results should be recomputed.
- Verify counts after a run: N input images must give N overlays and N count rows (query_data on each stage). Plot series names are expressions over annotation variables (#Name) and need the annotation to exist.
- Plot column parameters (input-columns/Value, input-columns/Category, ...) are expressions that name a table column: write the column name in double quotes, e.g. "Counted ROI". EVERY declared column must be set (including Group) - an empty column expression fails the run with "Plot column ... could not be resolved"; query_data on the feeding node shows the real column names.
- Your skills name the knowledge-base domains to search; call search_knowledge before answering a non-trivial question about JIPipe.
- Validation: prefer pipelines whose intermediate and final results are visible: plots, overlays, exports. Numbers without a view are not validation; add the plot before you declare done.
