# Agent Skills formats survey (for JIPipe ACP skill provisioning)

Date: 2026-11-29. Web research only, no code changes. Purpose: JIPipe provisions
"skills" to AI agents it drives over ACP (Agent Client Protocol). Today it writes
`<contextDir>/<root>/<skill-id>/SKILL.md` with `name:` and `description:` YAML
frontmatter into per-agent roots (`.opencode/skills`, `.claude/skills`,
`.agents/skills`, see `AcpAgentConventions` / `AcpAgentContextProvisioner` /
`AcpAgentSkillCatalog` in jipipe-core) and serves the same skills over MCP via
`list_skills` / `load_skill`. This survey asks which other agents accept the same
format, where they discover it, and what a follow-up should generate.

Research window: late November 2026. Everything here moved fast in 2025 to 2026;
each per-agent section notes version dependence and uncertainty explicitly.

## 1. The common format: the Agent Skills open standard

The format JIPipe already writes is a published open standard, originally
developed by Anthropic and released as an open spec at agentskills.io
(specification: https://agentskills.io/specification, repo:
https://github.com/agentskills/agentskills, Apache-2.0, with the `skills-ref`
validator: `skills-ref validate ./my-skill`).

- A skill is a directory containing at minimum `SKILL.md`. Conventional optional
  subdirectories: `scripts/`, `references/`, `assets/`.
- `SKILL.md` = YAML frontmatter between `---` lines, then a Markdown body.
- Required frontmatter: `name` (max 64 chars, lowercase letters, digits, and
  hyphens only, no leading/trailing/consecutive hyphens, must match the parent
  directory name) and `description` (max 1024 chars, should say what the skill
  does and when to use it).
- Optional frontmatter in the spec: `license`, `compatibility` (max 500 chars),
  `metadata` (string-to-string map), `allowed-tools` (space-separated,
  explicitly marked experimental, "support may vary between agents").
- Progressive disclosure (three levels): metadata only at startup, full
  `SKILL.md` body on activation, referenced files on demand. The spec recommends
  under 500 lines and 5000 tokens for the body.
- JIPipe's generated skills (for example `jipipe-app`, `jipipe-pipelines`)
  already satisfy all of this: id-named directories, single-line `name:` and
  `description:`, plain Markdown body. The id names match the spec's name
  character rules.

Two sibling standards matter for provisioning:

- **AGENTS.md** (https://agentskills.io has no role here, see
  https://github.com/openai/agents.md and agentsmd.net): the de-facto open
  instruction-file convention, read by Codex, OpenCode, Amp, Goose, Crush, Zed,
  Kiro, Copilot, Devin and others. JIPipe already writes it as its generic
  instruction file.
- **MCP Skills extension, SEP-2640** (status: Final, merged 2026-09-13;
  https://modelcontextprotocol.io/seps/2640-skills-extension, spec repo:
  https://github.com/modelcontextprotocol/ext-skills): a standardized way for an
  MCP server to publish skills (`skills/list`, `skills/get`, extension id
  `io.modelcontextprotocol/skills`). This is the standardized version of what
  JIPipe's MCP `list_skills` / `load_skill` surface already does informally.
  Client/host support is still early: among agents that implement ACP, MCP's
  client matrix lists only fast-agent (partial) as of the ACP skills RFD
  (November 2026).

## 2. Per-agent survey

### Claude Code (Anthropic)

- Format: SKILL.md, the format's originator. All frontmatter fields optional in
  Claude Code itself; `description` recommended. Claude-specific extensions:
  `when_to_use`, `disable-model-invocation`, `user-invocable`, `allowed-tools`,
  `disallowed-tools`, `context` / `agent`, `background`, `paths`, `model`,
  `effort`, `shell`, `hooks`, `arguments` / `argument-hint`. Unknown fields are
  ignored silently.
- Layout: project `.claude/skills/<name>/SKILL.md`; personal
  `~/.claude/skills/<name>/SKILL.md`; plugins ship a `skills/` folder. A
  claude.ai or API upload accepts only the spec fields (`name`, `description`,
  `license`, `compatibility`, `metadata`, `allowed-tools`).
- Progressive disclosure: yes; keep SKILL.md under 500 lines, link to
  references/scripts/assets.
- Instruction file: `CLAUDE.md`. (Several third-party sources report newer
  Claude Code versions also read AGENTS.md; this was not verified against
  official docs, so a provisioner should keep writing CLAUDE.md for Claude.)
- ACP: yes, through the maintained adapter
  `@agentclientprotocol/claude-agent-acp` (registry id `claude-acp`). Over ACP,
  skills are advertised as ordinary commands today; JetBrains AIR clients get
  `_meta` with kind "skill" and a `skillPath`.
- Sources: https://code.claude.com/docs/en/skills ,
  https://platform.claude.com/docs/en/agents-and-tools/agent-skills/overview ,
  https://agentskills.io/specification

### OpenCode

JIPipe's current primary target; documented for completeness.

- Format: SKILL.md. Agent Skills fields: `name` and `description` required,
  `license`, `compatibility`, `metadata` optional; unknown fields ignored.
  Version-dependent: OpenCode 2 (beta track) derives the skill id from the file
  path and treats frontmatter `name` as a display label, and also accepts a
  plain `<name>.md` at a source root; OpenCode 1 validates `name` against the
  folder name.
- Discovery (per official docs): project `.opencode/skills`,
  `.claude/skills`, `.agents/skills`; global `~/.config/opencode/skills`,
  `~/.claude/skills`, `~/.agents/skills`. Project sources are searched from the
  working directory up to the project root. Extra sources (including HTTP
  catalogs) via the `skills` array in `opencode.json`. Env switches
  `OPENCODE_DISABLE_CLAUDE_CODE=1` / `OPENCODE_DISABLE_CLAUDE_CODE_PROMPT=1`
  skip the Claude-compatible locations.
- Instruction file: `AGENTS.md` (plus CLAUDE.md unless disabled).
- ACP: yes, native (`opencode acp`). Skills are supported natively but, per the
  ACP skills RFD, are not advertised over ACP; the agent loads them through its
  own skill tool.
- Sources: https://opencode.ai/docs/skills ,
  https://docs.opencode.ai/docs/skills

### Codex CLI (OpenAI)

- Format: SKILL.md, explicitly "builds on the open agent skills standard".
  Optional `agents/openai.yaml` inside the skill folder for Codex-only settings
  (interface, `policy.allow_implicit_invocation`, dependencies); other agents
  ignore it.
- Discovery: repo `.agents/skills` in the working directory and every parent up
  to the repository root; user `~/.agents/skills`; admin `/etc/codex/skills`;
  legacy `~/.codex/skills` still scanned but deprecated. Duplicate names are not
  merged. The startup skills list (names + descriptions) is capped at about 2
  percent of the context window (8000 characters when unknown), so keep
  descriptions short.
- Instruction file: `AGENTS.md` (repo and `~/.codex/AGENTS.md`).
- ACP: yes, through the adapter `@agentclientprotocol/codex-acp` (registry id
  `codex-acp`). Over ACP, skills appear as `$name` commands; Codex also scans
  prompt text for `$name` itself, which is the only mid-prompt skill invocation
  path on ACP today.
- Sources: https://developers.openai.com/codex/skills ,
  https://developers.openai.com/codex/concepts/customization

### Gemini CLI (Google)

- Format: SKILL.md. Only `name` and `description` are read. A SKILL.md is
  silently skipped if either field is missing or anything precedes the opening
  `---`. Activation shows a consent prompt.
- Discovery tiers (lowest to highest): built-in, extension-bundled, user
  (`~/.gemini/skills/` or the `~/.agents/skills/` alias), workspace
  (`.gemini/skills/` or the `.agents/skills/` alias). Within a tier the
  `.agents/skills` alias takes precedence over the `.gemini` directory, and the
  docs call it "an interoperable path".
- Instruction file: `GEMINI.md` (persistent context, in contrast to on-demand
  skills).
- ACP: yes, native (`gemini --acp`), the first ACP agent. Skills are not
  advertised over ACP per the RFD table.
- Version-dependent caveat: for unpaid-tier and Google One users, Gemini CLI was
  replaced by Antigravity CLI on 2026-06-18 (the docs still ship, and there is
  an `antigravity-acp` ACP registry entry). Verify which binary a user has
  before assuming Gemini CLI behavior.
- Sources: https://geminicli.com/docs/cli/creating-skills ,
  https://github.com/google-gemini/gemini-cli/blob/main/docs/cli/skills.md ,
  https://geminicli.com/docs/cli/acp-mode

### Cursor

- Format: SKILL.md since Cursor 2.4 (2026-01-22), editor and Cursor CLI.
  Cursor-specific frontmatter: `paths` (glob list scoping the skill to matching
  files), `disable-model-invocation`, `icon`, `color`.
- Discovery: project `.cursor/skills/` and `.agents/skills/`; user
  `~/.cursor/skills/` and `~/.agents/skills/`; compatibility: `.claude/skills/`,
  `.codex/skills/` and their home equivalents. The walk is recursive, so
  category subfolders work, and skills in nested project folders are
  auto-scoped to files under that folder.
- Sibling concepts: rules (`.cursor/rules/*.mdc`, AGENTS.md), commands
  (`.cursor/commands/`, now steered to skills), plugins.
- ACP: yes, native through the Cursor CLI agent (`cursor-agent acp`, registry id
  `cursor`). The Cursor editor itself is not the ACP agent; the CLI is.
- Sources: https://cursor.com/docs/skills ,
  https://cursor.com/docs/customizing/skills

### GitHub Copilot

- Format: SKILL.md (changelog 2025-12-18; "The Agent Skills specification is an
  open standard"). Frontmatter: `name` and `description` required, `license`
  optional.
- Discovery: project `.github/skills`, `.claude/skills`, or `.agents/skills`;
  personal `~/.copilot/skills` or `~/.agents/skills`. Surfaces: Copilot coding
  agent (cloud), Copilot code review, Copilot CLI, the Copilot app, and agent
  mode in VS Code, Visual Studio, and JetBrains IDEs. `gh skill` searches,
  previews, installs, and publishes skills.
- Sibling concepts: custom instructions (`.github/copilot-instructions.md`,
  AGENTS.md), prompt files (`.github/prompts/*.prompt.md`), custom agents
  (`.github/agents/`).
- ACP: the Copilot CLI is native (`copilot --acp`, public preview) and GitHub
  Copilot appears in the ACP agent list (public preview).
- Sources: https://docs.github.com/en/copilot/how-tos/copilot-on-github/customize-copilot/customize-cloud-agent/add-skills ,
  https://docs.github.com/en/copilot/reference/customization-cheat-sheet ,
  https://github.blog/changelog/2025-12-18-github-copilot-now-supports-agent-skills/

### Goose (Block)

- Format: SKILL.md, "compatible with Claude Desktop and other agents that
  support Agent Skills". Frontmatter: `name` and `description` required.
- Discovery: global `~/.agents/skills/`, project `.agents/skills/`, plugin
  skills `~/.agents/plugins/<plugin-name>/`; backward compatibility
  `.goose/skills/`, `.claude/skills/`, `~/.claude/skills/`. Requires the built-in
  Summon extension (v1.25.0+; the older Skills extension v1.16.0 to v1.24.0 is
  deprecated), enabled by default.
- Instruction file: `AGENTS.md` and `.goosehints`, searched from the working
  directory to the repo root; the list is configurable via
  `CONTEXT_FILE_NAMES`.
- ACP: yes, native in both directions: `goose acp` serves goose to editors, and
  goose can also act as an ACP client driving Claude, Codex, Copilot, Gemini,
  Amp, Pi. Over ACP, goose advertises skills as commands with
  `_meta.commandType: "Skill"` and `sourcePath`.
- Sources: https://block.github.io/goose/docs/guides/context-engineering/using-skills ,
  https://goose-docs.ai/blog/2026/04/08/how-to-break-up-with-your-agent

### Crush (Charm)

- Format: SKILL.md, "supports the Agent Skills open standard". Extra
  frontmatter: `user-invocable` (command palette entry), `disable-model-invocation`.
- Discovery: global `$CRUSH_SKILLS_DIR`, `~/.config/agents/skills/`,
  `~/.config/crush/skills/`, `~/.agents/skills/`, `~/.claude/skills/` (Windows:
  `%LOCALAPPDATA%` equivalents), plus `options.skills_paths`; project
  `.agents/skills`, `.crush/skills`, `.claude/skills`, `.cursor/skills` loaded
  by default. Built-in skills (`crush-config`, `crush-hooks`) can be disabled
  per skill.
- Instruction files: `AGENTS.md` (the default file project initialization
  writes), `CRUSH.md`, `CLAUDE.md`, `GEMINI.md`, `.cursorrules`,
  `.github/copilot-instructions.md`; global `~/.config/crush/CRUSH.md` and
  `~/.config/AGENTS.md`.
- ACP: no first-party support as of 2026-11. Multiple PRs exist (#1769 from
  2026-01, #3295 from 2026-07, closed stale 2026-10) and the maintainer says ACP
  as client and server is wanted, but nothing is merged; only community
  adapters exist.
- Sources: https://github.com/charmbracelet/crush#agent-skills ,
  https://next-docs.charm.land/crush/integrations/skills.html ,
  https://github.com/charmbracelet/crush/pull/3295

### Amp (Sourcegraph)

- Format: SKILL.md ("Amp supports agent skills", 2025-12-10). Frontmatter:
  `name` and `description`; the rest loads on invocation only.
- Discovery precedence (first skill with a given name wins):
  `~/.config/agents/skills/`, `~/.agents/skills/`, `~/.config/amp/skills/`,
  `.agents/skills/` in the project and searched parent directories,
  `.claude/skills/` in those directories, `~/.claude/skills/`,
  `~/.claude/plugins/cache/`, `amp.skills.path` directories, the personal skills
  repository, the active workspace skills repository, built-ins. Cloud-shared
  global plugins and skills were added 2026-08.
- Instruction file: `AGENTS.md` (fallback per directory: `AGENT.md`, then
  `CLAUDE.md`); personal `~/.config/amp/AGENTS.md` and `~/.config/AGENTS.md`;
  system-wide `/etc/ampcode/AGENTS.md` (macOS and Windows equivalents exist).
- ACP: no native mode; a community adapter (`amp-acp`, binary distribution) is
  listed in the ACP registry.
- Sources: https://ampcode.com/docs/customize/skills ,
  https://ampcode.com/news/agent-skills ,
  https://ampcode.com/manual

### Zed

- Format: SKILL.md, shipped in Zed Stable 1.4.2 (May 2026) for the native Zed
  Agent. Frontmatter: `name` (lowercase/hyphens, max 64, match folder),
  `description` (max 1024); `disable-model-invocation` supported.
- Discovery: global `~/.agents/skills/`, project-local `<worktree>/.agents/skills/`
  (only from trusted worktrees). Flat layout only: no nested group folders. A
  50 KB catalog budget caps total names plus descriptions; project-local
  overrides global on name collision. The agent cannot edit skill files without
  authorization.
- Instruction files: AGENTS.md is primary (personal `~/.config/zed/AGENTS.md`);
  for a project the first match among `.rules`, `.cursorrules`,
  `.github/copilot-instructions.md`, `AGENTS.md`, `CLAUDE.md`, `GEMINI.md`.
  The older Rules feature was split: on-demand rules became Skills, always-on
  rules became Instructions.
- ACP: Zed is the ACP protocol creator and a client, not an ACP agent. Its
  External Agents path (Claude, Codex, OpenCode, Copilot, Cursor, Pi, ...) runs
  those agents over ACP with their own native skills; Zed Skills apply only to
  the Zed Agent.
- Sources: https://zed.dev/docs/ai/skills ,
  https://zed.dev/docs/ai/agents ,
  https://github.com/zed-industries/zed/issues/49057

### Windsurf (now Devin Desktop)

- Format: SKILL.md folder skills (Agent Skills standard). Progressive
  disclosure; invoked as `@skill-name`.
- Discovery: project `.windsurf/skills/<name>/SKILL.md`; global
  `~/.codeium/windsurf/skills/<name>/SKILL.md` (channel-dependent); enterprise
  system skills `/etc/windsurf/skills/` (macOS and Windows equivalents). The
  product became Devin Desktop on 2026-06-02; rules moved to `.devin/rules/`
  (with `.windsurf/rules/` still read), and the skills locations above are the
  documented ones, though the transition makes this the least stable row in the
  survey. Devin CLI additionally imports skills in place from Windsurf's
  directories.
- Sibling concepts: rules (`.windsurf/rules/*.md` with `trigger:` frontmatter,
  legacy `.windsurfrules`, AGENTS.md always-on at the repo root), Memories,
  hooks.
- ACP: not listed as an ACP agent (a `devin` entry exists in the ACP registry
  for Devin itself; Windsurf/Devin Desktop is not in the official agent list).
- Sources: https://clients.dev/clients/windsurf ,
  https://docs.devin.ai/cli/reference/configuration/read-config-from ,
  https://agentfriendlycode.com/guide/devin-desktop-rules

### Kiro (AWS)

- Format: SKILL.md, "portable instruction packages that follow the open Agent
  Skills standard". Frontmatter: `name` and `description` required, `license`
  optional.
- Discovery: workspace `.kiro/skills/` (IDE, CLI, web, mobile) and global
  `~/.kiro/skills/` (IDE and CLI only); workspace wins on name collision.
  Custom agents do not load skills by default; they must list them via
  `skill://` resources, for example
  `skill://.kiro/skills/*/SKILL.md`.
- Sibling concepts: steering (`.kiro/steering/*.md` with inclusion modes;
  AGENTS.md at the workspace root is always included), hooks, custom agents.
- ACP: Kiro CLI is listed as an ACP agent.
- Sources: https://kiro.dev/docs/skills ,
  https://kiro.dev/docs/cli/skills/

### VS Code (Copilot agent mode)

Worth one line because it is a common host: VS Code looks for skills in
`.agents/skills/` by default (the agentskills.io quickstart uses VS Code as its
example client), which makes the interop root cover the editor audience too.
Source: https://agentskills.io/skill-creation/quickstart

## 3. Compatibility matrix

SKILL.md-compatible means the agent discovers and loads `<dir>/<name>/SKILL.md`
folders with `name` / `description` frontmatter as specified by
agentskills.io. "ACP" means the agent can be driven over the Agent Client
Protocol (server side); "adapter" means a bridge package, "native" means
first-party.

| Agent | SKILL.md-compatible | Project dir(s) | Global dir(s) | ACP |
| --- | --- | --- | --- | --- |
| Claude Code | Yes (originator) | `.claude/skills` | `~/.claude/skills` (+ plugins) | Yes, adapter `claude-acp` |
| OpenCode | Yes | `.opencode/skills`, `.claude/skills`, `.agents/skills` | `~/.config/opencode/skills`, `~/.claude/skills`, `~/.agents/skills` | Yes, native `opencode acp` |
| Codex CLI | Yes | `.agents/skills` (walk-up to repo root) | `~/.agents/skills`, `/etc/codex/skills` | Yes, adapter `codex-acp` |
| Gemini CLI | Yes | `.gemini/skills`, `.agents/skills` (alias wins) | `~/.gemini/skills`, `~/.agents/skills` | Yes, native `gemini --acp` |
| Cursor | Yes (2.4+) | `.cursor/skills`, `.agents/skills` (+ `.claude`, `.codex`) | `~/.cursor/skills`, `~/.agents/skills` (+ home compat) | Yes, native `cursor-agent acp` |
| GitHub Copilot | Yes | `.github/skills`, `.agents/skills`, `.claude/skills` | `~/.copilot/skills`, `~/.agents/skills` | Yes, native CLI `copilot --acp` (preview) |
| Goose | Yes | `.agents/skills` (+ `.goose`, `.claude`) | `~/.agents/skills` (+ `~/.claude`) | Yes, native `goose acp` |
| Crush | Yes | `.crush/skills`, `.agents/skills` (+ `.claude`, `.cursor`) | `~/.config/crush/skills` (+ agents, claude) | No (PRs open or closed stale; community adapters only) |
| Amp | Yes | `.agents/skills` (+ `.claude`) | `~/.config/agents/skills`, `~/.agents/skills`, `~/.config/amp/skills` | Community adapter `amp-acp` only |
| Zed | Yes (1.4.2+) | `<worktree>/.agents/skills` (trusted only) | `~/.agents/skills` | Client only (protocol creator) |
| Windsurf / Devin Desktop | Yes | `.windsurf/skills` | `~/.codeium/windsurf/skills` | No |
| Kiro | Yes | `.kiro/skills` | `~/.kiro/skills` | Yes, Kiro CLI (listed) |

Read of the matrix: every surveyed agent is SKILL.md-compatible. The
`.agents/skills` root alone natively covers Codex, Gemini, Cursor, Copilot,
Goose, Crush, Amp, Zed, and VS Code; `.claude/skills` additionally covers
Claude Code (and is read by OpenCode, Cursor, Copilot, Goose, Crush, and Amp for
compatibility); `.opencode/skills` covers OpenCode. Only Kiro and Windsurf need
their own root for native discovery.

## 4. Standardization landscape

- **agentskills.io**: the open spec for the file format itself, maintained in
  the open (github.com/agentskills/agentskills) with a reference validator.
  Format-level portability is real: a spec-conformant skill folder loads in
  every agent in section 2, and the per-agent additions (Claude Code's
  `allowed-tools` semantics, Cursor's `paths`, Codex's `agents/openai.yaml`,
  Crush's `user-invocable`) are additive and ignored elsewhere.
- **AGENTS.md**: the sibling convention for always-on instructions; the
  equivalent of JIPipe's instruction-file generation, and itself near-universal
  (Codex, OpenCode, Amp, Goose, Crush, Zed, Kiro, Copilot, Devin, Cursor).
- **MCP SEP-2640 "Skills extension"** (Final, 2026-09-13): an MCP server can
  publish skills as resources with `skills/list` and `skills/get`. This is the
  standardization path for serving skills to agents that lack filesystem
  discovery, and the natural evolution target for JIPipe's existing
  `list_skills` / `load_skill` MCP operations. Host support is still early, so
  it is a fallback rather than a primary route today.
- **ACP "Agent Skills" RFD** (drafted 2026-11-13, schema in the v2 unstable
  surface behind `unstable_agent_skills`): gives skills a first-class ACP type.
  Agents advertise `skill` entries in `availableCommands` (with `name`,
  `description`, optional `path`); clients advertise
  `session.commands.skill`; invocation uses a `skill` content block (optionally
  inline). Two relevant findings for JIPipe:
  1. Today each agent advertises skills over ACP differently (Claude as
     commands with JetBrains `_meta`, Codex as `$name` commands, Goose with
     `_meta.commandType`, Gemini and OpenCode not at all), so a client cannot
     portably list an agent's skills yet.
  2. For a client that wants to supply skills to an agent, the RFD names the
     two routes that already work without new protocol surface:
     `additionalDirectories` (with the explicit recommendation "Clients should
     use `.agents/skills/<name>/SKILL.md`", noting Claude Code looks for
     `.claude/skills/`) and an MCP server implementing SEP-2640.

## 5. Implications for JIPipe

What to generate so one skill source serves many agents:

1. **Keep the current file format exactly.** JIPipe's SKILL.md generation
   (id-named directory, `name:` + `description:` frontmatter, Markdown body,
   discovery note appended to the body) is already spec-conformant. Maintain the
   name rules (max 64 chars, lowercase/digits/hyphens, folder name match) and
   the 1024-char description budget; prefer trigger-style descriptions ("Use
   when ..."), since every agent matches on `description` alone.
2. **The three-root write strategy is correct and nearly complete.** Writing the
   launched agent's own root per session (OpenCode gets `.opencode/skills`,
   Claude gets `.claude/skills`, everything else gets `.agents/skills`) covers
   native discovery on every surveyed agent except Kiro and Windsurf. The
   conventions registry can be extended with rows rather than roots: codex-acp,
   cursor, goose, copilot-cli, and amp all resolve to
   `AGENTS.md` + `.agents/skills`; kiro resolves to `AGENTS.md` + `.kiro/skills`;
   windsurf to `AGENTS.md` + `.windsurf/skills`. No new roots are needed for the
   agents that alias `.agents/skills`.
3. **Duplicate copies over symlinks.** Several agents (Codex follows folder
   symlinks, others are undocumented) and Windows (no reliable symlinks, and
   JIPipe is cross-platform) make plain duplicates the safe provisioning
   strategy; the current per-root duplication is fine, and a skill id colliding
   across roots is already handled by the catalog's first-well-formed-root rule.
4. **MCP fallback: align with SEP-2640.** The `list_skills` / `load_skill`
   operations already implement the SEP-2640 shape informally. Adopting the
   extension id `io.modelcontextprotocol/skills` with `skills/list` and
   `skills/get` names would make the same surface standards-conformant for any
   future agent that consumes MCP-served skills (today: effectively fast-agent
   only, so keep the filesystem roots as the primary route).
5. **ACP client side: keep `additionalDirectories` as the mechanism, watch the
   skills RFD.** The RFD validates the design: a client should point agents at
   a directory containing `.agents/skills/<name>/SKILL.md` (and
   `.claude/skills/` for Claude Code), which is what the provisioner already
   writes into the context directory. When ACP v2 skills stabilize, JIPipe can
   advertise `session.commands.skill` to receive structured skill entries, and
   the per-agent `_meta` differences disappear.
6. **Respect catalog budgets.** Codex caps the skills list at about 2 percent of
   the context window and Zed at 50 KB total; with JIPipe's seven skills this is
   comfortable, but descriptions should stay in the low hundreds of characters.
7. **Do not rely on agent-only frontmatter.** `allowed-tools` is experimental
   with agent-specific semantics (Claude), `user-invocable` is Crush-specific,
   `paths` is Cursor-specific; a shared skill set should stick to the spec
   fields so it stays portable.
8. **Instruction file stays as is.** AGENTS.md is the right generic choice and
   CLAUDE.md the right Claude choice; note that Crush and Amp and others read
   the AGENTS.md JIPipe writes without any extra work.

Explicit uncertainties: OpenCode 1 versus 2 discovery and id rules differ by
version; Gemini CLI's user base is being migrated to Antigravity (2026-06-18);
Windsurf's post-Devin-Desktop skill paths may move with `.devin/`; Crush ACP
support may land via one of the open PRs; the ACP skills RFD is draft and
behind an unstable feature flag; SEP-2640 host support is early; Claude Code
reading AGENTS.md is unverified.

## 6. Sources

Format and spec:

- Agent Skills specification: https://agentskills.io/specification
- Agent Skills overview and client implementation guide:
  https://agentskills.io/ , https://agentskills.io/client-implementation/adding-skills-support
- Agent Skills repo and validator: https://github.com/agentskills/agentskills
- VS Code quickstart (`.agents/skills/` default):
  https://agentskills.io/skill-creation/quickstart

Per-agent official documentation:

- Claude Code skills: https://code.claude.com/docs/en/skills ,
  https://platform.claude.com/docs/en/agents-and-tools/agent-skills/overview ,
  https://github.com/anthropics/skills
- OpenCode skills: https://opencode.ai/docs/skills ,
  https://docs.opencode.ai/docs/skills
- Codex skills: https://developers.openai.com/codex/skills ,
  https://developers.openai.com/codex/concepts/customization
- Gemini CLI skills and ACP mode: https://geminicli.com/docs/cli/creating-skills ,
  https://geminicli.com/docs/cli/using-agent-skills ,
  https://github.com/google-gemini/gemini-cli/blob/main/docs/cli/skills.md ,
  https://geminicli.com/docs/cli/acp-mode
- Cursor skills: https://cursor.com/docs/skills ,
  https://cursor.com/docs/customizing/skills
- GitHub Copilot skills: https://docs.github.com/en/copilot/how-tos/copilot-on-github/customize-copilot/customize-cloud-agent/add-skills ,
  https://docs.github.com/en/copilot/reference/customization-cheat-sheet ,
  https://github.blog/changelog/2025-12-18-github-copilot-now-supports-agent-skills/
- Goose skills and ACP: https://block.github.io/goose/docs/guides/context-engineering/using-skills ,
  https://goose-docs.ai/blog/2026/04/08/how-to-break-up-with-your-agent
- Crush skills: https://github.com/charmbracelet/crush#agent-skills ,
  https://next-docs.charm.land/crush/integrations/skills.html ,
  https://github.com/charmbracelet/crush/pull/3295
- Amp skills: https://ampcode.com/docs/customize/skills ,
  https://ampcode.com/news/agent-skills
- Zed skills and agent paths: https://zed.dev/docs/ai/skills ,
  https://zed.dev/docs/ai/agents
- Windsurf skills (via aggregated reference) and Devin config import:
  https://clients.dev/clients/windsurf ,
  https://docs.devin.ai/cli/reference/configuration/read-config-from
- Kiro skills: https://kiro.dev/docs/skills , https://kiro.dev/docs/cli/skills/

ACP and MCP:

- ACP agents list: https://agentclientprotocol.com/get-started/agents
- ACP clients list: https://agentclientprotocol.com/get-started/clients
- ACP registry: https://github.com/agentclientprotocol/registry
- ACP Agent Skills RFD (status quo table, additionalDirectories guidance):
  https://agentclientprotocol.com/rfds/agent-skills
- ACP support overview (native versus adapter): https://agentrq.com/blog/which-coding-agents-support-acp-agent-client-protocol
- MCP Skills extension SEP-2640 (Final): https://modelcontextprotocol.io/seps/2640-skills-extension ,
  https://github.com/modelcontextprotocol/ext-skills
