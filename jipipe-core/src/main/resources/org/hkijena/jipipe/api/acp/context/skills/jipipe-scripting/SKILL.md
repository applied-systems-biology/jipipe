---
name: jipipe-scripting
description: Load when the request needs custom logic in the pipeline, for example expression functions, Python scripts, or Groovy scripts.
---

# jipipe-scripting

This skill covers custom code inside a pipeline: the JIPipe expression language for parameters and columns, and Python or Groovy script nodes for logic no built-in node covers.

## Workflow

1. Prefer a built-in node. search_nodes and list_algorithms search the installed node catalog, and get_node_docs shows how a candidate node computes; a node is faster to build, parameterize, and validate than a script.
2. Use the expression language for small logic. Expressions parameterize nodes and compute table columns (table-apply-expression-per-row-v2 in the jipipe-data-tables skill) and annotation filters; search_knowledge with the expressions domain lists the function catalog, and get_knowledge_entry opens one entry by key.
3. Use a script node for real code. cpython-script-iterating runs a Python function per data row or per table and is the standard choice in the example workflows (20 of the 60 ship it, for example Angela_Roots_38.jip for nearest-neighbor distances and Annamaria_16_ERphagy.jip for custom statistics that no node provides); Groovy script nodes cover the JVM side.
4. Read before you write. get_node_docs documents the script node's API and the variables its inputs bind; search_knowledge in the integration domain has worked examples.

## Typical pipeline shape

- A script node sits between node chains, not instead of them: import and preprocess images with nodes, hand the measured tables to cpython-script-iterating for the custom statistic, and return a results table that continues into the plot and export chain (Delgir_06.jip computes per-object distances in Python and plots the result with plot-table:plot-histogram).

## Deeper knowledge

Search the knowledge base with the search_knowledge operation in the domains integration, expressions, and plugin-dev. Expect kinds concept for the expression language and the script APIs, and pattern for when a script is the right tool.
