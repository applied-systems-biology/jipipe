---
name: jipipe-app
description: Load when the request is about the JIPipe application itself, for example UI automation, settings, project files, running jobs, or error diagnosis.
---

# jipipe-app

This skill covers the application around the pipeline: reading project state, diagnosing errors, and driving the UI that has no dedicated operation.

## Workflow

1. Read the project state. get_project_info and describe_project summarize the open project, get_project_report renders a report, get_errors lists pipeline errors, and get_log returns the run log of a job.
2. Diagnose a failed run in a loop. get_errors or get_job_status names the problem, find_nodes locates the node, query_node shows its parameters, set_parameter fixes them, run_node or run_compartment re-runs the affected part, and get_errors confirms the fix.
3. Drive the UI when no operation exists. list_ui_actions and fire_action trigger menu and toolbar actions, ui_click, ui_type_text, and ui_scroll operate dialogs, list_docks and set_dock_visible arrange panels, and screenshot_ui or screenshot_window show the result; get_ui_state reads the current UI state.
4. Manage project-level resources. list_user_paths and set_user_path configure the data folders the project references, list_capabilities and install_capability manage optional extensions, and open_project, create_project, and save_project handle the project files themselves.

## Typical pipeline shape

- This skill has no graph shape of its own; it wraps the diagnose-then-fix loop above around whatever pipeline the other skills build (run the affected compartment, read get_errors, fix set_parameter, re-run).

## Deeper knowledge

Search the knowledge base with the search_knowledge operation in the domains core-semantics, project-management, running-pipelines, and parameters. Expect kinds concept for project and data-path semantics, mistake for run and cache problems, and node-note for per-node caveats.
