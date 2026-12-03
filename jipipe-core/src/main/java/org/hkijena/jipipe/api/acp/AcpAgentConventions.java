/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichwein-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.api.acp;

import java.util.List;

/**
 * The per-agent context conventions: which instruction file an agent reads,
 * which skill root it discovers skills in, and the discovery route named in
 * the skill bodies.
 * <p>
 * Before per-agent injection, the provisioner wrote the UNION of every
 * agent's conventions to every agent (an opencode session received a CLAUDE.md
 * it never read, a Claude session received .opencode/skills). This table is
 * the JIPipe-side mapping from a launched agent to exactly its own
 * conventions, so a session only receives the files its agent actually picks
 * up.
 * <p>
 * The registry document carries no convention field (id, name, version,
 * description, distribution, icon only), so this mapping is JIPipe's own data:
 * every id and directory here is a stable string literal, never derived from
 * code names. {@link #forLaunchConfig(AcpLaunchConfig)} resolves by registry
 * id first (bare, or with the {@link AcpAgentInstaller#LAUNCH_CONFIG_ID_PREFIX
 * acp:agent:} prefix that installed agents get), then by the launch command's
 * basename, else {@link #GENERIC} (the open interop format, plus the MCP
 * {@code list_skills} route every agent has).
 *
 * @param instructionFile the instruction file name the agent reads in the
 *                        context directory ({@code AGENTS.md}, {@code CLAUDE.md})
 * @param skillRoot       the skill root relative to the context directory the
 *                        agent discovers skills in ({@code .opencode/skills},
 *                        {@code .claude/skills}, {@code .agents/skills})
 * @param discoveryNote   the discovery route for the skill bodies: where this
 *                        agent finds skills, and the MCP {@code list_skills}
 *                        fallback when it does not
 */
public record AcpAgentConventions(String instructionFile, String skillRoot, String discoveryNote) {

    /** The instruction file that follows the open agents.md convention. */
    public static final String AGENTS_MD = "AGENTS.md";
    /** The instruction file Claude Code reads. */
    public static final String CLAUDE_MD = "CLAUDE.md";

    /** The skill root opencode discovers natively. */
    public static final String OPENCODE_SKILLS = ".opencode/skills";
    /** The skill root Claude Code discovers natively. */
    public static final String CLAUDE_SKILLS = ".claude/skills";
    /** The interop skill root (agentskills.io; Gemini discovers it natively). */
    public static final String AGENTS_SKILLS = ".agents/skills";
    /** The skill root Kiro CLI discovers natively. */
    public static final String KIRO_SKILLS = ".kiro/skills";
    /** The skill root Windsurf discovers natively. */
    public static final String WINDSURF_SKILLS = ".windsurf/skills";

    /**
     * Every convention root in provisioning order. This list is ALSO the
     * MCP skill catalog's read-back set: the skills' discovery notes name
     * the {@code list_skills} fallback route, so a root the provisioner
     * writes must be readable by the catalog (pinned by
     * {@code AcpAgentSkillCatalogTest.everyConventionRootIsReadableByTheMcpCatalog}).
     */
    public static final List<String> ALL_SKILL_ROOTS =
            List.of(OPENCODE_SKILLS, CLAUDE_SKILLS, AGENTS_SKILLS, KIRO_SKILLS, WINDSURF_SKILLS);

    /** The opencode registry id. */
    public static final String OPENCODE_ID = "opencode";
    /** The Claude Code (ACP) registry id. */
    public static final String CLAUDE_ID = "claude-acp";
    /** The Gemini registry id. */
    public static final String GEMINI_ID = "gemini";
    /** The Claude Code (ACP) id the launch registry uses for the bundled distribution. */
    public static final String CLAUDE_REPO_ID = "claude-agent-acp";
    /** The Kiro CLI registry id. */
    public static final String KIRO_ID = "kiro";
    /** The registry's legacy OpenCode id. */
    public static final String OPENCODE_V2_ID = "opencode-v2";

    /** opencode: reads AGENTS.md, discovers skills in .opencode/skills. */
    public static final AcpAgentConventions OPENCODE = new AcpAgentConventions(AGENTS_MD, OPENCODE_SKILLS,
            "Your client discovers skills in " + OPENCODE_SKILLS + "/; if it does not, use the MCP list_skills tool.");
    /** Claude Code: reads CLAUDE.md, discovers skills in .claude/skills. */
    public static final AcpAgentConventions CLAUDE = new AcpAgentConventions(CLAUDE_MD, CLAUDE_SKILLS,
            "Your client discovers skills in " + CLAUDE_SKILLS + "/; if it does not, use the MCP list_skills tool.");
    /** Gemini: reads AGENTS.md, discovers skills in .agents/skills. */
    public static final AcpAgentConventions GEMINI = new AcpAgentConventions(AGENTS_MD, AGENTS_SKILLS,
            "Your client discovers skills in " + AGENTS_SKILLS + "/; if it does not, use the MCP list_skills tool.");
    /**
     * Kiro CLI: reads AGENTS.md, discovers skills in .kiro/skills. Custom
     * Kiro agents do not load skills by default, so the note leans on the
     * MCP route in that case.
     */
    public static final AcpAgentConventions KIRO = new AcpAgentConventions(AGENTS_MD, KIRO_SKILLS,
            "Your client discovers skills in " + KIRO_SKILLS + "/; custom agents may not load them by default,"
                    + " in that case use the MCP list_skills tool.");
    /** Windsurf: reads AGENTS.md, discovers skills in .windsurf/skills. */
    public static final AcpAgentConventions WINDSURF = new AcpAgentConventions(AGENTS_MD, WINDSURF_SKILLS,
            "Your client discovers skills in " + WINDSURF_SKILLS + "/; if it does not, use the MCP list_skills tool.");
    /**
     * The generic fallback for every other agent (including the debug agent
     * and unknown ids): AGENTS.md plus the interop root, with the MCP route as
     * the guaranteed discovery path.
     */
    public static final AcpAgentConventions GENERIC = new AcpAgentConventions(AGENTS_MD, AGENTS_SKILLS,
            "Skills are provisioned in " + AGENTS_SKILLS + "/; use the MCP list_skills tool to discover them.");

    /**
     * Resolves the conventions of a launch config.
     * <p>
     * Resolution order: the registry id (bare or with the
     * {@link AcpAgentInstaller#LAUNCH_CONFIG_ID_PREFIX} prefix that
     * {@link AcpAgentInstaller#launchConfigFor} gives installed agents, so
     * {@code acp:agent:opencode} and {@code opencode} resolve the same), then
     * the launch command's basename (for agents installed by hand, whose id
     * carries no registry information), else {@link #GENERIC}.
     * <p>
     * Never throws: a null config, a null or blank command, or an unrecognized
     * id and basename all resolve to {@link #GENERIC} - a session open must
     * never fail on convention resolution.
     *
     * @param config the launch config, may be null
     * @return the conventions of that agent, never null
     */
    public static AcpAgentConventions forLaunchConfig(AcpLaunchConfig config) {
        if (config == null) {
            return GENERIC;
        }
        String id = config.getId();
        if (id != null) {
            String registryId = id.startsWith(AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX)
                    ? id.substring(AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX.length())
                    : id;
            switch (registryId) {
                case OPENCODE_ID:
                case OPENCODE_V2_ID:
                    return OPENCODE;
                case CLAUDE_ID:
                case CLAUDE_REPO_ID:
                    return CLAUDE;
                case GEMINI_ID:
                    return GEMINI;
                case KIRO_ID:
                    return KIRO;
                case "codex-acp":
                case "cursor":
                case "github-copilot-cli":
                case "goose":
                case "amp-acp":
                    // These agents read AGENTS.md and discover skills in the
                    // interop root natively (the agent-skills survey): the
                    // generic convention IS their convention.
                    return GENERIC;
                default:
                    // No registry match (custom or JIPipe-internal id like the
                    // debug agent): fall back to the command basename below.
                    break;
            }
        }
        String basename = commandBasename(config.getCommand());
        if (basename != null) {
            switch (basename) {
                case OPENCODE_ID:
                    return OPENCODE;
                case "claude":
                case "claude-acp":
                case CLAUDE_REPO_ID:
                    return CLAUDE;
                case GEMINI_ID:
                    return GEMINI;
                case KIRO_ID:
                case "kiro-cli":
                    return KIRO;
                case "windsurf":
                    return WINDSURF;
                case "codex":
                case "cursor":
                case "goose":
                case "copilot":
                case "amp":
                    return GENERIC;
                default:
                    break;
            }
        }
        return GENERIC;
    }

    /**
     * Returns the last path component of a launch command.
     *
     * @param command the launch command (may be a path), null or blank
     * @return the last path component of the command (Windows-aware), or null
     *         when the command is null or blank
     */
    private static String commandBasename(String command) {
        if (command == null) {
            return null;
        }
        String trimmed = command.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        int lastSlash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        String base = lastSlash >= 0 ? trimmed.substring(lastSlash + 1) : trimmed;
        return base.isEmpty() ? null : base;
    }

    /**
     * One entry of the MCP-side supported-agent registry: the stable id an
     * outside agent passes to the {@code initialize_project} operation, its
     * display name, and the conventions that id provisions.
     */
    public record SupportedAgent(String id, String displayName, AcpAgentConventions conventions) {
    }

    /**
     * The MCP-side supported-agent registry: the ids the
     * {@code initialize_project} operation accepts in its required
     * {@code agent} parameter, in listing order. This is the MCP path's id
     * list, not the ACP launch resolution: over ACP the launched agent is
     * known, over MCP the agent states its own id (the ids are stable string
     * literals persisted into agent configurations). Agents without their own
     * conventions (codex, cursor, goose, copilot, amp and unknown clients)
     * pass {@code generic}, which is exactly their convention.
     */
    public static final List<SupportedAgent> SUPPORTED_AGENTS = List.of(
            new SupportedAgent("opencode", "OpenCode", OPENCODE),
            new SupportedAgent("claude", "Claude Code", CLAUDE),
            new SupportedAgent("gemini", "Gemini CLI", GEMINI),
            new SupportedAgent("kiro", "Kiro CLI", KIRO),
            new SupportedAgent("windsurf", "Windsurf", WINDSURF),
            new SupportedAgent("generic", "Generic", GENERIC));

    /**
     * Resolves the conventions of a supported-agent id (exact match over
     * {@link #SUPPORTED_AGENTS}).
     *
     * @param id the supported-agent id, as carried by the
     *           {@code initialize_project} operation's {@code agent} parameter
     * @return the conventions of that agent, never null
     * @throws IllegalArgumentException when the id is not supported (the
     *                                  message names the supported ids; the
     *                                  operation schema's enum rejects unknown
     *                                  ids before dispatch, so this guards
     *                                  direct callers)
     */
    public static AcpAgentConventions forSupportedAgentId(String id) {
        for (SupportedAgent agent : SUPPORTED_AGENTS) {
            if (agent.id().equals(id)) {
                return agent.conventions();
            }
        }
        List<String> ids = SUPPORTED_AGENTS.stream().map(SupportedAgent::id).toList();
        throw new IllegalArgumentException("Unknown agent '" + id + "'. Supported agents: " + String.join(", ", ids));
    }
}
