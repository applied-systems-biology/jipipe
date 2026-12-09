# Run server: deployment and startup contract

The run server is a headless HTTP service that executes JIPipe projects from run requests:
clients submit a project (path or upload), stream progress, and download output artifacts.
It ships with the JIPipe distribution (the launcher's `server run` subcommand) and is what
J-AST's backend drives for its analysis workloads.

Design and protocol: `docs/superpowers/specs/2026-12-08-headless-run-server-design.md`.

## Start

```
jipipe server run --storage-dir /srv/jipipe-run-server
```

The storage directory holds everything the server owns: job directories (`jobs/`), upload
sessions (`uploads/`), the token file, and the discovery file. Create it on a filesystem
with enough room for the queued runs (each job keeps a project copy, its temporary data,
and its outputs until it is deleted or swept).

| Flag | Default | Meaning |
|---|---|---|
| `--storage-dir <dir>` | required | storage root (job data, uploads, token) |
| `--port <n>` | `0` | TCP port; `0` picks a free port (PortManager pattern) |
| `--host <addr>` | `127.0.0.1` | bind address; use a LAN interface for remote deployments |
| `--workers <n>` | `1` | concurrent runs |
| `--token <secret>` | generated | bearer token; the generated one lands in `<storage-dir>/token` |
| `--no-token` | off | disable auth (only sensible on loopback) |
| `--max-upload-mb <n>` | `2048` | per-request upload limit |
| `--drain-seconds <n>` | `0` | shutdown grace for running jobs before they are canceled |
| `--retention-hours <n>` | `24` | age after which terminal jobs and upload sessions are swept |
| `--allow-shutdown` | off | enables `POST /api/v1/shutdown` (operator convenience) |

A failed startup exits non-zero and prints the reason to stderr.

## Startup contract for callers

1. Start the process with `--storage-dir` (and `--port`, unless the client reads the
   discovery file).
2. Poll `GET /health` until it answers `200` ("ok"; open, no auth). This takes JIPipe's
   boot time (service initialization like a headless `run`), not per-run time.
3. Poll `GET /api/v1/server` until `state` is `ready`. The response also carries the
   JIPipe version, API schema version, worker limit, busy workers, and the feature list.
4. Read the token from `<storage-dir>/token` (owner-only permissions; created on first
   start) or use the token you passed via `--token`.
5. Submit runs (`POST /api/v1/runs`). Every route except `/health` requires the token as
   `Authorization: Bearer <token>` or as the MCP layer's `X-JIPipe-Endpoint-Secret` header,
   so MCP tooling can reuse its plumbing.
6. If the server let the OS pick the port, read `<storage-dir>/run-server/discovery.json`
   (`pid`, `port`, `startedAt`, `version`).

The server outlives client connections by design: it exits on SIGTERM (draining per
`--drain-seconds`; new submits get `503` while it drains), on `POST /api/v1/shutdown` when
enabled, or when killed. One server instance per storage directory; run more instances with
separate storage directories.

## Where things live

- Server log: stdout/stderr of the process. The recent log is also in memory and served at
  `GET /api/v1/logs`.
- Per-job progress: `GET /api/v1/runs/<id>/progress` and `/stream` (NDJSON; the run's
  progress log is kept in `<storage-dir>/jobs/<id>/logs/`).
- Job data: `<storage-dir>/jobs/<id>/` with `job.json`, `project/` (the project copy plus
  input artifacts), `output/` (run outputs), `logs/`. Clients delete jobs via
  `DELETE /api/v1/runs/<id>`; otherwise terminal jobs and upload sessions are swept after
  `--retention-hours` (default 24 h), on start and every 15 minutes.
- Upload sessions: `<storage-dir>/uploads/<id>/`.
- Discovery: `<storage-dir>/run-server/discovery.json` (removed on clean shutdown).

## Security notes

- Default bind is loopback. For remote deployments bind a LAN interface (`--host`) and put
  TLS in front (reverse proxy); TLS is a deployment responsibility, not implemented in the
  server itself.
- Keep `--no-token` off unless the server is unreachable from other machines.
- The per-request upload limit (`--max-upload-mb`) bounds what a client can stage; the
  retention sweep bounds what accumulates on disk.

## Sizing

The server is one JVM for all runs: size the heap as at least
`--workers` x per-run working set (the same rule as running the projects headless), plus
base overhead. Memory-hungry algorithms should keep `--workers` small; queueing is cheap.
