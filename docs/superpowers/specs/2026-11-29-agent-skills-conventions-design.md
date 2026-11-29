# Skills for all agents: registry rows and frontmatter guard

Date: 2026-11-29. Status: approved (owner picked the approach in
conversation; duplicates over symlinks and multi-agent readiness were
the owner's explicit input).

## Intent and why

JIPipe provisions agent skills (SKILL.md directories) only for the
agents it has convention rows for; every other agent falls back to the
generic convention. The agent-skills survey
(`docs/investigations/agent-skills-formats-survey.md`) found that all
surveyed agents read the SKILL.md standard, most of them natively from
`.agents/skills`, and gave the exact ids the live ACP registry uses.
The branch must be ready so that users' agents work as expected
regarding skills, on data drives that Windows and Linux share (NTFS).

## Goals

- Sessions of Codex, Cursor, GitHub Copilot, Goose, and Amp receive the
  files their agents read (AGENTS.md + `.agents/skills`).
- Sessions of Kiro and Windsurf receive their own roots
  (`.kiro/skills`, `.windsurf/skills`).
- Hand-installed agents resolve through the launch command's basename.
- The shipped skills stay SKILL.md-standard conformant (description
  length, no agent-only frontmatter fields), pinned by a test.

## Non-goals

- No symlinks and no hard links: plain duplicated files only (owner
  ruling: symlinks break when users move directories and do not work
  on Windows; project data often sits on NTFS drives shared between
  Windows and Linux).
- No multi-root provisioning and no cross-root refresh: a session
  provisions exactly its own agent's root (the existing rule; the
  unknown-agent test pins it). Opening the same project with different
  agents accumulates per-agent roots as plain copies.
- No MCP operation renames to the SEP-2640 shape and no
  additionalDirectories route (draft RFD): the file roots and the MCP
  `list_skills` fallback work today.

## Approaches

- **Picked: extend the convention registry.** Add rows for the real
  registry ids and common basenames; two new convention constants for
  the Kiro and Windsurf roots. Smallest change that makes every known
  agent's session provision the right files; the generic fallback keeps
  covering everything else.
- **Rejected: symlink farms** (one skill tree, linked into every
  agent's root): breaks on moved directories, is a Windows/NTFS
  non-starter, and saves a few kilobytes at most.
- **Rejected: write every root for every session**: violates the
  per-agent provisioning rule and sprays files the session's agent
  never reads.

## Decided how

- `AcpAgentConventions.forLaunchConfig` resolves these registry ids to
  {@link GENERIC}-equivalent conventions: `codex-acp`, `cursor`,
  `github-copilot-cli`, `goose`, `amp-acp` (all read AGENTS.md +
  `.agents/skills` natively). Basenames: `codex`, `cursor`, `goose`,
  `copilot`, `amp`.
- New convention constants: `KIRO` (`AGENTS.md` + `.kiro/skills`) for
  the registry id `kiro` and the basenames `kiro`, `kiro-cli`;
  `WINDSURF` (`AGENTS.md` + `.windsurf/skills`) for the basename
  `windsurf` (no registry id yet).
- `opencode-v2` (the registry's legacy OpenCode id) resolves to the
  existing OpenCode convention.
- All ids and directories stay stable string literals.
- New test in the skill catalog suite: every shipped SKILL.md carries
  only `name` and `description` frontmatter fields, and the description
  is at most 1024 characters (trigger style). Current state: 95 to 147
  characters, no agent-only fields - the test pins it.

## Left to the builder

- Exact switch/case placement in the existing resolution order.
- Whether the Kiro/Windsurf conventions share a factory or are separate
  constants (trivial either way; pick one).
