# MCP tool-layer findings from a real agent session (evidence base)

Source: real OpenCode session log `~/Downloads/session-fa51f5b7-6497-4d4f-bf05-e9e48ff86a39.md`
(24,798 lines, 19-23 Nov 2026). The session drove JIPipe over MCP for 5 days:
opening/summarizing projects, building a PPT from live screenshots, profiling a
slow project, debugging a Cellpose crash, a 4-model A/B, building a filament
analysis branch, and more. 225 JIPipe MCP invocations + ~21 tools/list calls.

This document is the evidence base for the ledgered MCP follow-ups
(see `2026-11-23-desktop-fixes-queue.md`, items x/y, environment system,
auto-placer, and the MCP performance item). Line references `L<n>` point into
the session log. The full per-tool inventory and all evidence live in the
analysis conversation; this doc records the conclusions and the ranked actions.

## Cross-check against the second agent's bug list (2026-11-23)

The user relayed an independent bug list from another agent session (some
already filed as GitLab #1393). Cross-check result:

- **Confirmed by both sessions**: set_parameter list params broken
  (FIXED 8b0cb21c22 - their root cause matches: convertParameterValue
  falls through returning the raw String), set_parameter enums broken
  (FIXED 8b0cb21c22 - their root cause matches: Enum.valueOf with
  toUpperCase), export_data silent no-op on uncached slots (ledgered
  below, item 2), permission asks never surfaced (already #1393 bug 3).
- **New, verified by the second session**:
  - `query_data` returns empty results (rowCount 0) for cached slots that
    DO have data (Cellpose ROI/Labels, ResultsTableData outputs) while
    export_data writes the full data - clients cannot inspect cached data
    without exporting (added to the queue as I-a).
  - set_parameter key errors don't hint at nested paths: flat key
    `custom-annotation-matching` fails; the working key is
    `jipipe:data-batch-generation/custom-annotation-matching`; the error
    should enumerate sibling keys (queue item I-b).
  - `arrange_nodes` PREVIEW timed out for a 20-node compartment over MCP -
    worth a look since the op is advertised as cheap (queue item I-c).
  - Multiple exports to one target dir silently overwrite each other
    (fixed `data.ome.tif` filename) - fold into the export_data item.
- **Process note (not a bug)**: remove_node's argument was renamed
  `node` -> `node-id` between snapshots 2566 and 2596; schema stability
  across snapshots should be a release consideration (queue item I-d).

## Hard defects found (fix directly, not in a brainstorm)

1. **`set_parameter` value conversion is broken for non-primitive types**
   (L11085, L11777, L23632-23653, L23907-23995). Three distinct bugs:
   list-type parameters reject every encoding with a raw
   `argument type mismatch` (the raw String reaches reflection); the enum
   converter does `Enum.valueOf(value.trim().toUpperCase())`, which can never
   match CamelCase constants (the agent proved it by `javap`-ing the running
   jar); and the enum error text advertises `toString()` values, not accepted
   inputs. Consequence: a model A/B nearly derailed, ~2,500 lines of
   spelunking, a "fresh node with the right constructor default" workaround,
   and one manual GUI click by the user.
2. **Mutations are not trustworthy under load**: timeouts silently do not
   apply - `remove_node` timed out twice AND did not apply while sibling ops
   succeeded (L24772, L24798); `arrange_nodes` timed out during an active run
   (L19828); 1 of 5 `move_node` in a batch timed out (L20174). And
   `export_data` on an uncached slot returned `ok` with save-to paths but
   wrote ZERO files (L13718-13739) - noticed only via a filesystem listing.
3. **`query_graph` compartment filter is ignored**: two different filters
   returned byte-identical 29,824-byte payloads (L4867).
4. **`open_project` schema paradox**: requires the id of a project that is
   already open to open a new one (L856, L3500).
5. **`add_node` x/y units undocumented in the schema** (the tool meant grid
   cells; the agent passed pixels): 5 nodes landed 43,000-54,000 px off-canvas
   (L18588); the agent did it AGAIN later (L24682). Fixed for descriptions in
   5352f74e57; the deeper x/y redesign is ledgered separately.

## Token-efficiency findings (where the budget went)

- Tool outputs: 742 KB of the 2,158 KB log (34%).
- Worst single offender: when the MCP namespace died, the agent hand-rolled a
  raw-HTTP MCP client repeated in 48 execute blocks: ~233 KB = 11% of the
  entire log. (Reconnect gap + no persistent state between calls.)
- `describe_data` preview inline as base64 text: 131.7 KB in two lines (6.1%).
- Full-project `query_graph` dumps: ~30 KB each, 21 calls, several hundred KB
  churned - most re-reads existed only to verify a single mutation.
- Tool-signature re-fetching: 56.5 KB across 13 calls (schemas not persisted
  in context - harness-side, but shorter schemas help directly).

## Missing capabilities (the agent's own feedback, confirmed by behavior)

- `export_graph_image` (whole-graph renderer): documenting one compartment
  cost 6-8 view-state-mutating calls (navigate, select-all, crop-view,
  zoom-out x4-6, get_ui_state, screenshot); the agent rated it "the single
  biggest gap" (L3542). Plus `zoom-to-fit` and `clear-selection` actions.
- Response shaping for `query_graph`: fields filter, connections-only,
  omit-positions, per-node compartmentId (x/y "never used", L3347).
- No wait/notify for async jobs: the agent alternated `sleep 30-120s` +
  `get_job_status` for runs lasting 2-15 min (L7671, L10756).
- No move-node-between-compartments; fixing a wrong-compartment add required
  remove + re-add (L24744).
- No application-settings write (the disabled-CPython workaround, L24502).
- No composite project report (metadata + wiring + annotations in one call
  instead of ~8-10).
- `get_pipeline_map` is hollow: `edges: []` always, statuses UNKNOWN (L3308).
- No mid-session MCP reconnect: a broker restart orphaned the client for the
  last 6,000 lines of the session (L18760-18869).

## What worked (do not break)

- One-shot full-graph `query_graph` reconstruction (96 nodes/3 compartments
  from one call + 8 query_node).
- The screenshot pipeline for documentation-quality captures.
- `run_node` job-id + `get_job_status` progress messages (rich enough to watch
  inner Python progress bars).
- Name/alias/UUID resolution for nodes and compartments, everywhere.
- `export_data` -> offline analysis as the quantitative workhorse (once the
  format id was known).
- Structured errors that name the fix (unknown-format listing accepted values,
  export-root refusals) repeatedly saved round-trips.
- Read latency when healthy: 10-25 ms per call on a loaded project (L4867).
- Fast turnaround on session feedback: `find_nodes` and `query_annotations`
  were requested in-session and used within a day (L3583).

## Ranked action list (evidence strength)

1. Fix `set_parameter` conversion (lists, enums, error text). Hard blocker.
2. Make mutations reliable/fail loudly (timeouts that apply, export_data
   truthfulness).
3. Close the reconnect gap (stable endpoint + reconnect guidance).
4. `query_graph` semantics + response shaping; real edges/status in
   `get_pipeline_map`.
5. `export_graph_image` + zoom-to-fit + clear-selection.

Honorable mentions: `open_project` project id optional; `describe_data`
previews as image attachments (save-to) instead of inline base64; a
recommended poll interval or wait option for jobs; shorter tool descriptions
(signatures are re-fetched at 2.6% of the log).
