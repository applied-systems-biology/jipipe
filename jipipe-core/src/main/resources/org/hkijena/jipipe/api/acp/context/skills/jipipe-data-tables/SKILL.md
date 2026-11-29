---
name: jipipe-data-tables
description: Load when the request works on measurement tables, for example merging tables, adding expression columns, filtering rows, or cleaning up results.
---

# jipipe-data-tables

This skill covers results tables: how measurements become tables, how tables are merged, shaped, and filtered, and how they reach a plot or an export.

## Workflow

1. Find the table source. Measurements arrive as results-table data; query_graph finds the measuring nodes (ij1-roi-statistics, ij3d-measure-roi3d, trackmate-measure-spots), and query_data or describe_data on an output slot shows the current columns.
2. Shape the table. table-remove-columns drops noise columns, table-add-annotation-columns turns annotations into columns, table-apply-expression-per-row-v2 computes one column per row (the expression syntax is in the jipipe-scripting skill), table-filter-2 keeps matching rows, table-sort orders them, and table-integrate-columns aggregates.
3. Combine branches. table-merge-tables stacks tables with the same columns; annotate-data-with-table-values and annotation-merge attach measurement values back to the data stream so a split-by-annotation fan-out can rejoin.
4. Verify the numbers where they are visible (see Validate visually), then export with iji-export-table-v2 or iji-export-table-as-xlsx-v2.

## Typical pipeline shape

- Measurements become one merged, annotated table and then a plot: ij3d-measure-roi3d with annotate-data-with-table-values and data-to-annotation-table, table-remove-columns, table-merge-tables, plot-table:plot-histogram (measured in Annamaria_12.jip, Annamaria_16_ERphagy.jip, and ConfrontationAssay_Mohamed_Jaime_v17.jip).
- Per-channel spectra and profiles: table-integrate-columns and table-add-annotation-columns feed plot-table:plot-xy-line (Delgir_06.jip, Mona_06.jip), while group comparisons use plot-table:plot-xy-scatter (Angela_Roots_38.jip, BloodVessels_04.jip).

## Validate visually

After every measurement stage, produce something a human can check: a plot-table node (histogram for size distributions, xy-scatter or xy-line for trends and groups) on the merged table, opened with open_data_viewer, plus goto_viewer_row to inspect single rows and export_data or a plot export to hand the user a file. A result the user cannot see is not validated; do not declare an analysis done before its visual check exists.

## Deeper knowledge

Search the knowledge base with the search_knowledge operation in the domains tables, expressions, and data-management. Expect kinds concept for table and data-type semantics, pattern for recurring measurement chains, and mistake for typical table-shaping errors.
