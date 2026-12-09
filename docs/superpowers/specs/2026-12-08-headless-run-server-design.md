# Headless Run Server: Design

**Date:** 2026-12-08
**Status:** Design (approved for implementation)
**Work item:** #1444 (parent: jipipe milestone "Run server (J-AST v3)")
**Implemented by:** #1445 (server module), #1446 (run request), #1447 (progress streaming), #1448 (cancellation/lifecycle), #1449 (auth/packaging)
**Consumers:** J-AST v3 (first), future JIPipe GUI as a client

---

## 1. Intent and why

JIPipe is used as a batch executor by external applications. Today every such application
follows the same pattern: export input files, spawn a JVM (often a whole Fiji/ImageJ install
under `xvfb`), load a `.jip` project, run it via the launcher's headless `run` command, wait
for the process to exit, then re-import the output folder. The cost that dominates small and
medium runs is the fixed process start: JVM boot, ImageJ/SciJava context creation, plugin
registration, and settings load. J-AST measured about 30 seconds per run and issues up to six
sequential JIPipe runs per preparation task.

The fix is a **long-running headless JIPipe that accepts pipeline runs over a network API**,
in the shape popularized by ComfyUI: the client starts the server once, waits for health,
submits work, follows progress, collects artifacts, and cancels. Server startup is paid once
per deployment, not once per run.

The milestone requires this to be **future-proof for a later split of JIPipe into a server
component and a GUI component**. That is the constraint that shapes this whole document: the
job model, the protocol, and the artifact handling must be things a future GUI can consume as
a client, not things that only make sense as a side door bolted onto the desktop.

### 1.1 Goals

- A headless-only server process that executes JIPipe projects on request and returns results.
- A job model (submit / status / progress / results / cancel) that is a first-class part of
  jipipe-core, independent of any client.
- A protocol that a non-Java client (J-AST, a shell script, `curl`) can drive, and that a
  future GUI can drive equally.
- Multiple server instances per deployment, each independent, each individually addressable.
- Restart safety: a server restart does not silently lose queued or completed work.
- Reuse of the infrastructure JIPipe already has (see section 11) rather than a parallel
  stack.

### 1.2 Non-goals (v1)

- No GUI and no pipeline editor on the server.
- No multi-host orchestration, scheduling, or load balancing across instances. The deployment
  (J-AST) picks an instance and addresses it directly; the server never talks to another server.
- No user management, no OAuth, no TLS termination. Authentication is a shared secret on a
  trusted network boundary (section 9).
- No distributed job store (no database). Persistence is filesystem-based (section 4.6).
- No live editing of a running project.

### 1.3 Anti-goals (would mean the design failed)

- A protocol that leaks desktop concepts (windows, focused project, Swing runnables, the MCP
  "focused project window" routing) into the server API.
- A job model defined inside the HTTP layer, so the future GUI would have to reimplement it.
- Artifact exchange that assumes client and server share a filesystem, which would make a
  remote deployment later a rewrite instead of a configuration change.
- A second auth, discovery, or process-supervision mechanism that duplicates the MCP layer's.

---

## 2. Constraints

- **Repo conventions** (`AGENTS.md`): all registration IDs are stable string literals;
  vertical layout; no em/en dashes in code or user-facing strings; UI/AWT-machinery tests
  never gate CI; tests cover non-trivial logic and contracts only.
- **Headless only.** The server entry point must never touch the desktop package. The
  launcher/dependency structure must enforce this, not just convention (section 3).
- **Java 21.** No new heavyweight frameworks: Jetty 12 and the JDK HttpServer are already
  dependencies (section 11).
- **MariaDB constraints do not apply here** (no SQL in this feature), but JSON payload
  schemas do carry a version (section 7.4).
- **JIPipe's `JIPipeRunnableWorker` extends `SwingWorker`** even in headless mode. That is
  acceptable (it is toolkit-free when headless), but any new job-execution code must not
  depend on a display; the queue-based executor already runs headless.

---

## 3. Where the code lives (module boundary)

The run server is **not** a new top-level Maven module whose job is the protocol. It is split
into two pieces so the job model is reusable and the transport is replaceable:

```
jipipe-core (no desktop, no launcher dependency)
  org.hkijena.jipipe.api.runs               <- NEW: job model (client-agnostic)
    JIPipeRunJob            immutable job record (request + state + timestamps)
    JIPipeRunJobState        QUEUED | RUNNING | SUCCEEDED | FAILED | CANCELED
    JIPipeRunRequest         the request value object (section 5)
    JIPipeRunResult          terminal outcome (status, artifacts, failure detail)
    JIPipeRunJobManager      submission, dispatch, concurrency, persistence, cancellation
    JIPipeRunJobStore        persistence interface (+ default file implementation)

  org.hkijena.jipipe.servers.run          <- NEW: transport (HTTP)
    RunServerProcess         extends SharedServerProcess (main() + lifecycle)
    RunServer                Jetty wiring + servlets (thin: maps HTTP <-> JIPipeRunJobManager)
    RunServerSettings        bind host, port, token, worker limit, storage dirs
```

Rules:

- `org.hkijena.jipipe.api.runs` may not import anything from `org.hkijena.jipipe.desktop`,
  from `jipipe-launcher`, or from the HTTP classes. A future GUI builds a `JIPipeRunJobManager`
  in-process; the HTTP server is one front end.
- `org.hkijena.jipipe.servers.run` contains no run logic: it parses/validates HTTP, calls
  the job manager, and serializes results.
- The transport could in principle be swapped (e.g. a UDS transport) without touching the job
  model. v1 ships HTTP only.
- Entry point: the launcher gets a new subcommand `server run` (parallel to `run`), so the
  same distribution boots the server. The launcher command does: initialize the headless
  service exactly as `HeadlessRunCommand` does, construct the job manager, start
  `RunServerProcess`, block. This keeps one bootstrap implementation for headless service
  init; the server code itself lives in jipipe-core, not the launcher.

Dependency check (fail the build if violated): a test asserts that no class in
`api.runs` or `servers.run` references `org.hkijena.jipipe.desktop` (reflection scan of the
compiled classes). This is a contract test, not a UI test.

---

## 4. The job model (`org.hkijena.jipipe.api.runs`)

### 4.1 `JIPipeRunRequest`

The client-visible description of a run. Immutable once submitted.

| Field | Type | Required | Notes |
|-|-|-|-|
| `project` | `ProjectSource` | yes | Inline path (shared filesystem) or `upload-id` (section 6.2). |
| `parameters` | `Map<String,String>` | no | Key `"<nodeId>/<parameterId>"`, value = JSON text, exactly the semantics of the launcher's `--overwrite-parameters`. Empty node id = global parameter. |
| `userPaths` | `Map<String,String>` | no | Exactly `--overwrite-user-directories`/`--overwrite-user-paths`. |
| `numThreads` | int | no (default 1) | `>= 1`. |
| `storeToDisk` | enum | no (default `NONE`) | `ALL`, `NONE`, `ONLY_COMPARTMENT_OUTPUTS` (mirrors `--output-results`). |
| `labels` | `Map<String,String>` | no | Free-form client tags, echoed back; the server never interprets them (J-AST uses them for its own correlation, but the server must not know what "task" means). |
| `profile` | string | no | Baseline/override profile directory, per `--profile-dir`; advanced, may be omitted in v1 and added without breaking the schema. |

The request deliberately mirrors only the headless CLI's *semantics*, with the CLI as the
reference implementation for "what a run can be told". New request fields are additive and
optional; the schema version (section 7.4) bumps only on breaking changes.

### 4.2 `JIPipeRunJob`

State record; the manager owns the only mutable instance and publishes immutable snapshots.

| Field | Type | Notes |
|-|-|-|
| `id` | string (UUID) | Server-assigned, stable, returned by submit. |
| `state` | enum | `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELED`. |
| `request` | `JIPipeRunRequest` | As submitted (normalized). |
| `createdAt`, `startedAt`, `finishedAt` | ISO-8601 | null until reached. |
| `progress` | derived | Not stored in the job record; read from the run's NDJSON store (section 8). |
| `result` | `JIPipeRunResult` | null until terminal. |
| `failure` | string | Human-readable terminal error, null unless FAILED. |

State transitions: `QUEUED -> RUNNING -> {SUCCEEDED, FAILED, CANCELED}`, and
`QUEUED -> CANCELED`. No other transitions. A restart converts any `RUNNING` job to `FAILED`
with failure `"interrupted by server shutdown"` (section 4.6). Terminal states never change.

### 4.3 `JIPipeRunJobManager`

One per server process (and, in the future, one per in-process GUI session).

Responsibilities:

- **Submit**: validate the request, persist a `QUEUED` job, enqueue.
- **Dispatch**: run at most `workerLimit` jobs concurrently (default 1, configurable). Each
  job occupies one worker; a worker executes exactly one `JIPipeGraphRun`. Project load,
  parameter application, and project close happen inside the worker, so a slow load cannot
  starve the queue.
- **Progress**: before the run starts, obtain the job's run UUID and progress log file from
  the run's storage base, so that progress is observable for the whole job lifetime, not just
  after it succeeds. The progress store is per run (`<runUuid>.ndjson`, section 8).
- **Terminal handling**: persist result, artifacts, and timestamps; release the worker.
- **Cancel**: `QUEUED` jobs are removed from the queue and marked `CANCELED` (no run ever
  starts). `RUNNING` jobs are canceled through the run's cooperative cancellation path: the
  executor holds the run's progress info (`JIPipeRunJobExecutor.cancel`), the manager cancels
  it (`progressInfo.cancel()`; the flag is shared down the progress tree), the graph run
  stops between algorithm batches, and child processes spawned by algorithms (R, python,
  ImageJ macros) are terminated by the existing `RunCancellationWatchdog` (10.3). The worker
  thread interrupt is the backstop. After the worker thread has stopped, the job becomes
  `CANCELED`.
- **Reclaim**: on startup, every job loaded from the store in `RUNNING` state is converted to
  `FAILED` ("interrupted by server shutdown") and every `QUEUED` job is re-enqueued (a queued
  job never started, so it is safe to run). This is the restart-safety contract.

The manager does not own threads directly; it drives a small executor and delegates each run
to `JIPipeGraphRun`, which is already the headless execution unit (section 11.1).

### 4.4 Applying a request to a project

This is a straight port of the logic in `HeadlessRunCommand` (lines 171-262 of the current
launcher command, from `JIPipeProject.loadProject` through `project.close`), moved into a
reusable class `JIPipeRunProjectApplier` in `api.runs` so both the CLI and the server share
it:

1. `JIPipeProject.loadProject(file, context, issues, notifications, progress)`.
2. Apply parameter overrides via `JIPipeParameterTree`, exactly as the CLI does, including
   the two error messages (unknown node id, unknown parameter id) and the global-parameter
   branch (`empty node id`).
3. Apply user path overrides via `project.getMetadata().getUserPaths()`.
4. If `storeToDisk == ONLY_COMPARTMENT_OUTPUTS`, disable store-to-disk for every node that
   is not a `JIPipeProjectCompartmentOutput`, exactly as the CLI does.
5. Build a `JIPipeGraphRunConfiguration` (`numThreads`, output path, `storeToDisk`,
   `storeToCache=false`) and return it with the project.

Validation failures are **job failures** (`FAILED` with the message), not HTTP 400, once the
job has been accepted: the client must be able to correlate "my run failed" with the job id
it was given. Only malformed requests (unparseable JSON, missing required fields, bad
`upload-id`) are rejected at submit time with 400 and produce no job.

### 4.5 Output layout

Each job gets a server-owned job directory:

```
<storageRoot>/jobs/<jobId>/
  project/project.jip      (a copy; the client's file is never modified)
  project/<inputs...>      (input artifacts at their relative names, so relative paths
                            inside the pipeline resolve against the project directory)
  output/<runUuid>/        (the JIPipeGraphRun output path)
  JIPipe.tmp.dir/<random>/ (JIPipe per-run temporary data incl. the live progress store;
                            cleaned with the job)
  logs/<runUuid>.ndjson    (the progress store, moved here when the job settles)
  job.json                 (the job record, incl. the terminal result; written atomically)
```

`storageRoot` is configured (default: `<JIPipe user dir>/run-server`). Artifacts are
described by references into `output/` (section 6.3); clients download them by reference,
never by path.

### 4.6 Persistence

`JIPipeRunJobStore` with a file implementation:

- `<storageRoot>/jobs/<jobId>/job.json` holds the `JIPipeRunJob` (credentials and uploads
  excluded). Written on every state transition, atomically (write temp, `ATOMIC_MOVE`).
- The job record is the source of truth for state; the NDJSON progress store is the source of
  truth for progress.
- On startup the manager scans `jobs/*/job.json`, applies the reclaim rules (4.3), and
  resumes dispatching queued jobs.
- Cleanup: clients delete individual terminal jobs via the API (5.4), and the server sweeps
  on its own (#1448): on start (before the listener opens) and then every sweep interval
  (default 15 min), terminal jobs whose `finishedAt` and upload sessions whose `createdAt`
  are older than the retention window (default 24h, `--retention-hours` for jobs and
  sessions alike) are removed from the manager and the disk. Running and queued jobs are
  never swept; an open upload session older than the window is treated as abandoned.

Rationale for "FAILED on restart" for `RUNNING` jobs rather than "resume": a partially
executed pipeline cannot be resumed safely in v1 (JIPipe caches to the project's temporary
directory, which is per job directory and may be incomplete). Marking the job failed and
letting the client resubmit is honest and simple, and is compatible with a future "resume
from checkpoint" if JIPipe ever provides it.

---

## 5. Protocol (`servers.run` over HTTP)

Base path `/api/v1`. All request/response bodies are JSON (UTF-8) unless stated. Errors use a
single envelope (section 7.4). Every route except `/health` requires auth (section 9).

### 5.1 Submit a run

```
POST /api/v1/runs
Content-Type: application/json

{ "project": {"path": "/data/proj.jip"}, "parameters": {...}, "numThreads": 4, ... }
```

- Returns `201 Created` with the full `JIPipeRunJob` snapshot (so the caller sees the state
  it is now tracking, even if the job started instantly).
- `Location: /api/v1/runs/<id>`.
- Optional `Prefer: respond-async` is implicit; the call never blocks on the run.

### 5.2 Inspect a run

```
GET /api/v1/runs                     list (all jobs, newest first; filters below)
GET /api/v1/runs/<id>                one job snapshot
GET /api/v1/runs/<id>/progress       progress (section 8)
GET /api/v1/runs/<id>/stream         SSE progress stream (section 8.3)
GET /api/v1/runs/<id>/artifacts      artifact list (section 6.3)
```

List filters: `state=`, `label.<key>=<value>` (matches the request's `labels`), `since=`,
`limit=`, `after=` (opaque cursor). Listing is cheap (reads job records), so clients that do
not want SSE can poll the list.

Unknown job id: `404` with the error envelope, never an empty 200.

### 5.3 Cancel a run

```
POST /api/v1/runs/<id>/cancel
```

- `QUEUED`: removed from queue, `CANCELED` immediately.
- `RUNNING`: interrupt requested; the response is `202 Accepted` with the job snapshot in
  state `RUNNING` but flagged `cancelRequested: true`. The job becomes `CANCELED` once the
  worker stops; the client polls or waits on the stream.
- Already terminal: `409 Conflict` with the current snapshot in the error envelope.
- Idempotent once `CANCELED` (canceling a canceled job returns `200` with the snapshot).

`cancelRequested` is a derived boolean on the snapshot, not a state, so the state machine in
4.2 stays simple.

### 5.4 Delete a finished run

```
DELETE /api/v1/runs/<id>
```

- Terminal jobs only (`204`). Running jobs: `409`. Deleting removes the job directory.
- This is the client-driven alternative to retention (4.6).

### 5.5 Uploads (for clients without a shared filesystem)

```
POST /api/v1/uploads                 start an upload session -> { "uploadId": "..." }
PUT  /api/v1/uploads/<uploadId>/<name>   upload one file (name is a relative path segment)
POST /api/v1/uploads/<uploadId>/complete -> the upload becomes a project source or artifact
GET  /api/v1/uploads/<uploadId>      session state and file list
DELETE /api/v1/uploads/<uploadId>    remove the session (client-driven cleanup)
```

- Uploads are staged under `<storageRoot>/uploads/<uploadId>/` and referenced from a request
  as `{"uploadId": "..."}` (project) or as input artifacts (section 6.2).
- Sessions are created `OPEN` and must be completed before they can be referenced; submit
  with an unknown or open session id is rejected with 400 (section 4.4). Further uploads to
  a completed session are rejected with 409.
- `*.zip` uploads are unpacked into the session verbatim (the internal layout is preserved,
  the entries become the stored files, the archive itself is not kept; a `*.jip` project
  archive is a zip by content but is stored verbatim - only the `*.zip` name unpacks).
  Unpacking is staged, so a rejected archive (e.g. a zip-slip entry) leaves nothing behind.
- Every stored file's size and sha256 are recorded and reported to the client.
- Per-request uploads larger than the configured limit are rejected with 413
  (default 2 GiB, `--max-upload-mb`).
- When a run request references a session as its project, the whole session content is
  materialized next to the project copy (section 4.5), so bundle layouts keep working with
  relative pipeline paths.
- Upload sessions expire (default 24h, `--retention-hours`) and are swept like jobs (4.6):
  on start and on a fixed 15-minute cadence.

Shared-filesystem clients (J-AST deployed next to the server) use `{"path": "..."}` and skip
uploads entirely. The schema carries both forms from v1 so a later remote deployment is a
client configuration change, not a protocol change.

### 5.6 Health and server info

```
GET /health               200 "ok" (open, no auth) - matches the MCP broker convention
GET /api/v1/server        JIPipe version, API schema version, workerLimit, busy workers,
                          queued count, storage root, features (e.g. ["uploads","sse"])
GET /api/v1/features      optional: same feature list, for cheap capability probing
```

`/health` is liveness only (process is up and the job manager is initialized). Readiness for
*scheduling* is `server.state == "ready"` in `/api/v1/server`; the client's startup contract
is "poll `/health`, then check `/api/v1/server` reports `ready`". The `state` field follows
the lifecycle (10.1): `starting` until the store was reclaimed and the listener is bound,
then `ready`, and `stopping` once a shutdown began - during `stopping` the listener still
answers, and submits get `503`. The feature list contains `shutdown` when
`POST /api/v1/shutdown` is enabled (10.2); the route answers `404` when it is not.

```
POST /api/v1/shutdown     graceful stop: 202, then drain per configuration and stop the
                          listener; only when started with --allow-shutdown (off by default)
```

### 5.7 Idempotency (optional, additive)

A submit may carry `Idempotency-Key: <string>`. The manager keeps the key -> job id mapping
for the retention window; a repeat returns the original job instead of a second run. This
matters because a lost response must not cause a double execution. Clients are encouraged to
send it; absence means "no deduplication".

---

## 6. Artifacts

### 6.1 Model

An artifact is `{ "id", "name", "kind", "size", "sha256" }` where `id` is an opaque handle
and `name` is the relative path inside `output/<runUuid>/`. `kind` is a coarse classification
(`image`, `table`, `text`, `other`) computed on the **server** from file type so clients do
not parse extensions; clients may still inspect `name`.

The server does not know about domain conventions. In particular, J-AST's `raw_updated/`,
`<slot>_updated/`, `results/`, and `metadata.csv` layouts are **J-AST's business**: J-AST
uploads whatever it needs as input artifacts and interprets the output artifact list itself.
No J-AST-flavored field, route, or artifact name appears in this protocol.

### 6.2 Inputs

```json
"project": { "path": "/data/proj.jip" }        // or { "uploadId": "u-123" }
"inputs":  [ { "name": "raw/0001.png", "path": "/data/raw/0001.png" },
             { "name": "metadata.csv", "path": "/data/metadata.csv" } ]
```

Each input is materialized under the job's project directory at its relative name before the
project runs (see the layout in 4.5), so pipelines that address data relatively (the common
workshop-project pattern: a file-list or folder datasource next to the `.jip`) work without
rewriting. Pipelines that address data absolutely are pointed at the materialized locations
through the normal `userPaths`/`parameters` mechanism. Inputs from an upload are
`{ "name": ..., "uploadId": ... }` referencing a completed upload session. Input names are
relative and validated (no `..`, no absolute paths, no symlink escape).

### 6.3 Outputs

`GET /api/v1/runs/<id>/artifacts` lists artifacts; `GET /api/v1/runs/<id>/artifacts/<artifactId>`
streams one with `Content-Disposition: attachment` and `sha256`/`size` headers. The complete
artifact list is also embedded in the terminal `JIPipeRunResult`, so a client that already
saw the job finish needs one call.

Files are enumerated from `output/<runUuid>/` after the run terminates. Very large outputs
are streamed from disk; nothing is held in memory.

### 6.4 Why file-based

This is the future-proofing bedrock. Process-local object handoff (the MCP automation layer's
in-process data) ties client and server to one JVM; a stable, checksummed, relative-path
artifact model works today over a shared filesystem and tomorrow over the network, and it is
the same model a future GUI uses to present "results of a remote run". JIPipe already exports
data to folders (`JIPipeData.exportData`, `JIPipeDataTable.exportData`); the artifact layer
sits on top of that existing output, it does not replace it.

---

## 7. Conventions and errors

### 7.1 Methods, status codes

- `2xx` success, `4xx` client error, `5xx` server error. `201` create, `202` accepted,
  `204` no content, `409` state conflict, `400` malformed, `401` unauthenticated,
  `404` unknown, `413` upload too large, `507` storage full.

### 7.2 Timestamps, IDs

- Timestamps: ISO-8601 with offset, UTC preferred.
- Job ids and upload ids: server-assigned UUID strings, opaque to the client.
- Artifact ids: opaque; do not assume they are file paths.

### 7.3 Concurrency

- `workerLimit` jobs run concurrently. Queued jobs run FIFO.
- Two projects with the same path are allowed to run concurrently; each job loads its own
  copy of the project, so there is no shared mutation. The copy is taken at submit time and
  stored as `project.jip` in the job directory.
- Upload and job operations on the same id are serialized by the manager.

### 7.4 Error envelope and schema version

```json
{ "error": { "code": "NOT_FOUND", "message": "Unknown run id 'x'", "detail": {...} } }
```

`code` is a stable string (machine-readable; `message` is for humans). The API schema version
is reported by `/api/v1/server` and embedded in every job record as `schemaVersion`; breaking
changes bump the path (`/api/v2`) **and** the embedded version, so clients can detect a
mismatch instead of parsing errors.

---

## 8. Progress and logs

### 8.1 Source of truth

The per-run NDJSON progress store (`api.progress`: `JIPipeProgressLog`,
`FileJIPipeProgressLog`, `openReadOnly`, the line-sequence wire contract). This store already
exists and is written by every `JIPipeGraphRun` root run. The server does **not** invent a
progress format.

Location: while a job runs, the store is written into the project's temporary base, which the
executor pins to the job directory (`<jobDir>/JIPipe.tmp.dir/<random>/logs/<runUuid>.ndjson`;
JIPipe creates a random per-instance subdirectory and caches it per project). When the job
settles, the executor moves the store to `<jobDir>/logs/<runUuid>.ndjson` so the finished job
is self-contained and cleanup can remove the whole directory. Readers resolve the store by
trying the settled location first, then any store in the settled directory, then the live
one by pattern - the run UUID is only attached to the job record when it settles, but there
is exactly one run per job directory, so pattern resolution is unambiguous and makes live
reading (polling and streaming) during RUNNING possible.

### 8.2 Polling

```
GET /api/v1/runs/<id>/progress?from=<line>
```

Returns records with sequence numbers `>= from` plus the current maximum line and the job
state. The client keeps the last line number and resumes. This is the same contract
consumers of the store already use; it survives disconnects and server restarts (the file
persists). While a job is RUNNING the store is resolved by pattern (8.1), so polling
delivers live records, not only the settled ones.

### 8.3 Streaming

```
GET /api/v1/runs/<id>/stream          text/event-stream
Last-Event-ID: <line>
```

Server-sent events: one `record` event per progress record (the raw NDJSON line as data),
`state` events on job state changes, and one `event: end` carrying the final job snapshot
when the job is terminal and drained. An event's `id:` is the from value that resumes after
it (one past the record's zero-based line index), identical to the polling endpoint's `to`,
so the standard SSE reconnect (`Last-Event-ID`) resumes without gaps and without duplicates,
and a client can switch between streaming and polling at any line. An explicit
`?from=<line>` parameter overrides the header (useful for non-SSE clients and curl). The
stream is written from the request thread, heartbeats (`: hb` comments, every 15 idle
seconds) keep proxies from closing an idle stream, and a client disconnect ends it. SSE is
chosen over WebSocket because it is one-way, trivially proxied, and resumable by the
browser/client without custom framing. The feature is advertised as
`progress-streaming` in `/api/v1/server` so a client on a proxy that buffers SSE can fall
back to polling 8.2.

### 8.4 Server log

```
GET /api/v1/logs?from=<line>
```

The server's own log (startup, job lifecycle, warnings) from the `ServerLogRingBuffer`
precedent. This is operator-facing, distinct from a run's progress.

---

## 9. Authentication, binding, and deployment

- **Auth**: a shared secret. `Authorization: Bearer <token>` or the MCP layer's
  `X-JIPipe-Endpoint-Secret` header on every route except `/health`. Constant-time
  comparison (`MessageDigest.isEqual`), the existing `X-JIPipe-Endpoint-Secret` pattern
  applied as a bearer token (section 11.4). Token source: a file `<storageRoot>/token`
  generated on first start with owner-only permissions (the MCP token-file precedent), or a
  fixed token from configuration; a client is given the file path in the startup contract.
  Mismatch/missing: `401`, no processing, logged to the ring buffer (without the token value).
- **Binding**: default `127.0.0.1`; `bindHost` configurable to a LAN interface for a
  remote deployment. TLS is a deployment responsibility (reverse proxy); this is stated in
  the packaging doc (`docs/run-server.md`), not implemented in v1.
- **Ports**: `PortManager` auto-assignment (`assignFreePort`, tracked and released on stop)
  or an explicit port (tracked via `reservePort`). The chosen port is written to the
  discovery file (section 10.2) so a client that let the server pick a port can find it.
- **Packaging**: the run server ships inside the JIPipe distribution - `dist-info.json`
  already lists `jipipe-launcher`, whose `server run` subcommand forwards to
  `RunServerProcess`. Deployment steps, the flag reference, and the startup contract for
  callers live in `docs/run-server.md`.
- **Startup contract for clients** (J-AST implements exactly this): start the process with
  `--storage-dir` and optional `--port`; poll `/health` until 200 (timeout configurable,
  default 60s; the server starts the JIPipe service like the headless `run` command, so this
  is the JIPipe boot time, not per-run); then `GET /api/v1/server` until `ready`; read the
  token file; submit. If the server exits during startup, its stdout/stderr contain the
  reason (the launcher prints the stack trace and a startup failure must exit non-zero).

---

## 10. Lifecycle

### 10.1 Server state

`Stopped -> Starting -> Ready -> Stopping -> Stopped`, plus `Failed`. Implemented with the
existing `AbstractMicroservice` state machine (section 11.3). `Ready` means the job manager
is initialized, the store was reclaimed, and the HTTP listener is bound. It does **not** mean
a particular heavy artifact (e.g. a python environment) is warm; that is per-algorithm
concern and out of scope.

### 10.2 Process lifecycle and discovery

`RunServerProcess extends SharedServerProcess` (section 11.2): writes
`<storageRoot>/run-server/discovery.json` (`pid`, `port`, `startedAt`, `version`) so a client
that did not fix the port can discover it, registers a shutdown hook, and stops the server on
SIGTERM. Parent-PID monitoring and instance-count auto-exit are **not** used here: a run
server is meant to outlive its client connection. It exits on SIGTERM, on an explicit
`POST /api/v1/shutdown` (operator convenience, only with `--allow-shutdown`), or when killed.

### 10.3 Graceful shutdown and cancellation

- SIGTERM / stop: enter `Stopping` (new submits get `503`; the listener stays up during the
  drain), signal `RUNNING` jobs to cancel (or, per config, wait up to a drain timeout,
  `--drain-seconds`, default 0 = cancel immediately; queued jobs are canceled at once),
  wait for workers to stop, persist `CANCELED`/`FAILED` terminal states, stop the listener,
  exit. A cancel or shutdown settles every job even when its worker task was dropped before
  it could run; worker settles are idempotent for terminal states.
- Child processes spawned by algorithms are terminated through the run's cooperative
  cancellation: canceling the run's progress info stops the graph run between algorithm
  batches, and the `RunCancellationWatchdog` used by the process-running algorithms (R,
  python, ImageJ macros) kills the child process tree on the same signal. No orphaned
  JVM/python/R process survives a cancel or shutdown. This replaces J-AST's current
  "delete a lockfile so a watchdog kills the process tree" mechanism; the server must
  guarantee the same non-orphan property.

### 10.4 Concurrency and resources

- `workerLimit` (default 1) jobs in parallel. Each worker runs one `JIPipeGraphRun` with the
  requested `numThreads` internal parallelism.
- Memory: the server is one JVM for all runs; the JVM heap is configured at launch (same
  `--memory`-style setting the launcher already accepts for headless runs). The packaging doc
  states the sizing rule: heap >= workerLimit * per-run working set.
- A job that throws an `OutOfMemoryError` fails that job (the worker catches `Throwable`),
  is marked `FAILED`, and the worker is replaced; if the JVM itself dies, the reclaim rule
  (4.3) marks in-flight work as failed on the next start.

---

## 11. Reuse map (build on, do not duplicate)

### 11.1 Execution

- `JIPipeProject.loadProject(...)` + `JIPipeGraphRunConfiguration` + `JIPipeGraphRun(...).run()`
  (already headless; used by `HeadlessRunCommand`).
- Parameter/user-path application: ported from `HeadlessRunCommand` into
  `JIPipeRunProjectApplier` (shared by CLI and server; the CLI is refactored to call it, so
  there is exactly one implementation).
- Queueing: `JIPipeQueuedRunnableExecutor` / `JIPipeRunnableExecutor` and the
  `JIPipeRunnable` event model (Started/Progress/Finished/Interrupted) as the transition
  source inside a worker.
- Run options: `--num-threads`, `--output-results` semantics from the headless command.

### 11.2 Process and discovery

- `api.servers`: `SharedServerProcess` (discovery file, shutdown hook),
  `SharedServerDiscoveryFile`, `PortManager`, `ProcessSupervisor`, `ServerLogRingBuffer`,
  `HttpHealthCheck` (`/health` 200).
- Pattern: `MCPServerProcess` / `MCPBrokerServer` as the closest existing server process,
  but note that the broker is a *routing* server (many instances to one broker). The run
  server is the opposite shape (one execution server per instance), so only the process,
  discovery, auth, and logging patterns are reused, not the routing model.

### 11.3 Service state

- `api.microservice.AbstractMicroservice` / `MicroserviceState` for the `Ready` contract.

### 11.4 Auth

- The bearer-token filter and constant-time compare from `MCPBrokerServer`, and the MCP
  token-file convention (`<user dir>/mcp/token` -> `<storageRoot>/token`).

### 11.5 Progress

- `api.progress` NDJSON store and its read-only access (`openReadOnly`, line sequence).

### 11.6 Explicitly NOT reused

- **MCP automation operations as the submission mechanism.** The MCP layer is designed for
  agent-facing *interactive control of a running GUI* (permission prompts, focused project
  windows, project-bound routing). A batch run server needs none of that and would inherit
  its coupling to desktop windows. Sharing the transport (Jetty) and the auth/discovery
  patterns is right; sharing the operation model is not.
- **The daemon manager** from the external-server-process addenda. That manager hosts servers
  that *JIPipe consumes*. A run server is a server that *consumes JIPipe projects*. If the
  daemon ever becomes a general process supervisor, a run server could be hosted by it, but
  that is not assumed here.

---

## 12. Future-proofing: the server/GUI split

The milestone demands that this work not be thrown away when JIPipe gains a server/GUI split.
Concretely, this design already places the seams on the right lines:

1. **The job model is client-agnostic** (`api.runs`, no HTTP, no desktop). A future GUI runs
   the same `JIPipeRunJobManager` in-process and renders it; no protocol adapter is needed for
   the local case, and the remote case uses this HTTP client unchanged.
2. **Artifacts are file/reference based** (section 6.4), so moving execution to another host
   is a transport concern. The `path` vs `uploadId` duality is in the schema from v1.
3. **The protocol is a sibling of MCP, not a fork** (section 11.4/11.6): it shares auth,
   discovery, process supervision, and progress stores, so a future "JIPipe server" that
   speaks both (agent control + batch execution) does not have two auth systems and two
   progress formats.
4. **Headless-only enforcement is mechanical** (section 3 dependency check), so the GUI
   client becomes a *new* front end over a core that never needed a display.
5. **Reclaim semantics are explicit** (4.6), which is the part of "server and GUI in separate
   processes" that bites people later: jobs in flight when one side restarts. The contract is
   written down and testable.

What is deliberately deferred and why it does not hurt: distributed job stores, cross-instance
scheduling, TLS, and checkpoint/resume. Each is additive behind the schema version (7.4) and
none changes the job model's shape.

---

## 13. Testing

Per repo policy: test non-trivial logic and contracts; no UI/AWT-machinery tests.

Unit/contract tests (fast, no pipeline execution):

- Request normalization and rejection rules (malformed body, bad `upload-id`, `numThreads<1`,
  input name traversal `..`/absolute).
- State machine: only legal transitions; `cancelRequested` flag semantics; terminal states
  immutable; cancel of terminal -> conflict, cancel twice -> idempotent.
- Restart reclaim: a store containing `QUEUED`/`RUNNING` jobs is reclaimed to re-enqueued /
  FAILED respectively.
- Parameter application: unknown node / unknown parameter / global parameter produce the CLI's
  documented behavior (ported tests around `JIPipeRunProjectApplier` where existing CLI tests
  cover it).
- Persistence round-trip of `JIPipeRunJob` (including `schemaVersion`).
- Dependency check (section 3): no desktop/launcher references in `api.runs`/`servers.run`.
- Error envelope codes and status mappings.
- Idempotency key: repeat submit returns the same job id.

Integration tests (headless, no display; these are allowed because they assert contracts, not
UI):

- Start `RunServer` on an ephemeral port, submit a trivial project, poll to `SUCCEEDED`, list
  and download an artifact, verify the checksum.
- Cancel a running job: reaches `CANCELED`, no worker leak (subsequent job still runs).
- SSE resume: disconnect after N events, reconnect with `Last-Event-ID`, no gap/duplicate.
- Unauthenticated request -> 401; bad token -> 401; `/health` open.
- Two concurrent jobs with `workerLimit=1`: second stays `QUEUED` until the first finishes.

Field test (manual, not CI): run the reference projects in `/data/JIPipe/jsc_workflows/`
(the JSC workshop projects and the Cryogels/Neutrophils/PerinuclearSignal/Supramolecular
projects) through the server and compare their outputs with the same projects run via the
headless CLI `run` command. Bit-for-bit equality of output folders is the acceptance signal;
this is documented in the implementation issue, not automated in CI (the data is large and
outside the repo).

---

## 14. Delivery order

1. `api.runs` job model + manager + file store + reclaim (unit-testable, no HTTP). Refactor
   `HeadlessRunCommand` onto `JIPipeRunProjectApplier` so the CLI keeps working unchanged.
2. `servers.run` transport: submit/status/list/cancel/delete + auth + health; launcher
   `server run` subcommand.
3. Progress: polling (`/progress`) then SSE (`/stream`); server log route.
4. Artifacts: listing and download; upload sessions.
5. Packaging and the startup contract doc (how J-AST launches it, sizing rule, token,
   discovery file).
6. Field test on `/data/JIPipe/jsc_workflows/`; parity vs CLI.

Each step leaves the server useful (after 2 a client can submit and poll; after 3 it can
follow progress; after 4 it can retrieve results without a shared filesystem).

---

## 15. Open questions (resolved where possible)

| Question | Resolution |
|-|-|
| Should the server be one module or two (model + transport)? | Two packages inside jipipe-core (section 3); the model must be reusable by a future in-process GUI. |
| SSE, WebSocket, or polling? | Polling + SSE (section 8). WebSocket rejected as unnecessary framing for one-way streams. |
| How are jobs found after a restart? | File store scanned at startup, reclaim rules (4.6). |
| Do running jobs resume after a restart? | No; they fail and the client resubmits (4.6 rationale). |
| Does the server need the MCP layer? | No; it reuses auth/discovery/log conventions only (11.6). |
| Shared filesystem or uploads? | Both in the schema from v1; J-AST uses paths first (6.1, 5.5). |
| Should J-AST-specific directory conventions appear in the protocol? | No; J-AST maps them client-side (6.1). |
| TLS and remote exposure? | Deployment responsibility (reverse proxy), documented in packaging (#1449). |
| Idempotency? | Optional `Idempotency-Key` header (5.7). |