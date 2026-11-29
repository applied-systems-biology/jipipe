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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Provisions the agent context of an ACP session into a project directory:
 * the managed JIPipe block (upserted between markers) in the launched agent's
 * instruction file, plus the seven agent skills into that agent's own skill
 * root, each written skill body ending with a {@code Discovery: } line that
 * names the convention's discovery route (and the MCP {@code list_skills}
 * fallback). Which files are written comes from the
 * {@link AcpAgentConventions} of the launched agent; the single-arg overload
 * provisions the {@link AcpAgentConventions#GENERIC generic fallback}. The
 * block and the skills are classpath resources under
 * {@code org/hkijena/jipipe/api/acp/context/}; the skill layout is what
 * {@link AcpAgentSkillCatalog} reads back and what the {@code list_skills}
 * and {@code load_skill} operations serve.
 * <p>
 * Plain I/O on the directory it is given (the session cwd, see
 * {@link AcpAgentContextDirectories}): no Swing, no project object, nothing
 * re-resolved. Every failure is logged with the path and swallowed: a broken
 * context must never block opening a session.
 */
public final class AcpAgentContextProvisioner {

    private static final Logger logger = LoggerFactory.getLogger(AcpAgentContextProvisioner.class);

    /**
     * Opens the managed block. Edits between this marker and
     * {@link #END_MARKER} are replaced on the next provisioning.
     */
    public static final String BEGIN_MARKER = "<!-- JIPipe:begin (managed by JIPipe, edits inside are replaced) -->";

    /**
     * Closes the managed block.
     */
    public static final String END_MARKER = "<!-- JIPipe:end -->";

    private static final String AGENTS_BLOCK_RESOURCE = "/org/hkijena/jipipe/api/acp/context/agents-block.md";
    /** The classpath prefix of the shipped skills (also the guard tests' read path). */
    public static final String SKILL_RESOURCE_PREFIX = "/org/hkijena/jipipe/api/acp/context/skills/";
    private static final String SKILL_FILE_NAME = "SKILL.md";

    /**
     * The provisioned skill ids (the directory names under the skill root).
     * The ship set is pinned by the agent context tests.
     */
    public static final List<String> SKILL_IDS = List.of(
            "jipipe-pipelines",
            "jipipe-data-tables",
            "jipipe-image-analysis",
            "jipipe-machine-learning",
            "jipipe-scripting",
            "jipipe-visualization",
            "jipipe-app");

    private AcpAgentContextProvisioner() {
    }

    /**
     * Provisions the agent context of the generic fallback into a context
     * directory: the agents block into AGENTS.md, the seven skills into
     * {@code .agents/skills/<id>/SKILL.md}. Existing user content is kept;
     * only the content between the managed markers is replaced. Files are
     * written as UTF-8.
     *
     * @param contextDir the directory to provision (may be null, which is logged and skipped)
     */
    public static void provision(Path contextDir) {
        if (contextDir == null) {
            logger.warn("Cannot provision the agent context: no context directory");
            return;
        }
        try {
            provision(contextDir, AcpAgentConventions.GENERIC, readResource(AGENTS_BLOCK_RESOURCE));
        } catch (Exception e) {
            logger.warn("Provisioning the agent context in {} failed: {}", contextDir, e.toString(), e);
        }
    }

    /**
     * Provisions the agent context of the launched agent into a context
     * directory: the agents block into the convention's instruction file,
     * the seven skills into the convention's skill root. Exactly the
     * convention's files are written, none of the other agents' files.
     *
     * @param contextDir   the directory to provision (may be null, which is logged and skipped)
     * @param conventions  the conventions of the launched agent, from
     *                     {@link AcpAgentConventions#forLaunchConfig(AcpLaunchConfig)}
     */
    public static void provision(Path contextDir, AcpAgentConventions conventions) {
        if (contextDir == null) {
            logger.warn("Cannot provision the agent context: no context directory");
            return;
        }
        try {
            provision(contextDir, conventions, readResource(AGENTS_BLOCK_RESOURCE));
        } catch (Exception e) {
            logger.warn("Provisioning the agent context in {} failed: {}", contextDir, e.toString(), e);
        }
    }

    /**
     * Same as {@link #provision(Path, AcpAgentConventions)}, plus the
     * project's user paths rendered as a "User paths" section into the
     * managed block, so the agent learns which directories the user linked
     * into the project (project settings) and what the user calls them. The
     * section is part of the managed block: re-provisioning replaces it, so
     * changed user paths are picked up on the next session open. An empty
     * map (a project without user paths) renders no section and keeps the
     * output byte-identical to the two-argument overload.
     *
     * @param contextDir   the directory to provision (may be null, which is logged and skipped)
     * @param conventions  the conventions of the launched agent, from
     *                     {@link AcpAgentConventions#forLaunchConfig(AcpLaunchConfig)}
     * @param userPaths    the project's named user paths
     *                     ({@link AcpAgentContextDirectories#namedUserPaths}); null or empty renders no section
     */
    public static void provision(Path contextDir, AcpAgentConventions conventions, Map<String, Path> userPaths) {
        if (contextDir == null) {
            logger.warn("Cannot provision the agent context: no context directory");
            return;
        }
        try {
            provision(contextDir, conventions,
                    withUserPathsSection(readResource(AGENTS_BLOCK_RESOURCE), userPaths));
        } catch (Exception e) {
            logger.warn("Provisioning the agent context in {} failed: {}", contextDir, e.toString(), e);
        }
    }

    /**
     * Same as {@link #provision(Path, AcpAgentConventions)} with the agents
     * block content given instead of read from the classpath (the seam the
     * upsert tests use).
     *
     * @param contextDir  the directory to provision (may be null, which is skipped)
     * @param conventions the conventions of the launched agent
     * @param agentsBlock the managed block content for the convention's instruction file
     */
    static void provision(Path contextDir, AcpAgentConventions conventions, String agentsBlock) {
        if (contextDir == null || conventions == null) {
            return;
        }
        try {
            Files.createDirectories(contextDir);
            upsertBlock(contextDir.resolve(conventions.instructionFile()), agentsBlock);
            Path skillRoot = contextDir.resolve(conventions.skillRoot());
            for (String id : SKILL_IDS) {
                String skill = readResource(SKILL_RESOURCE_PREFIX + id + "/" + SKILL_FILE_NAME);
                Path directory = skillRoot.resolve(id);
                Files.createDirectories(directory);
                Files.writeString(directory.resolve(SKILL_FILE_NAME),
                        withDiscoveryNote(skill, conventions), StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            logger.warn("Provisioning the agent context in {} failed: {}", contextDir, e.toString(), e);
        }
    }

    /**
     * Upserts the managed block into one markdown file: created when the file
     * is absent, appended below the user content when the markers are missing,
     * spliced in place (replacing the old block content) when both markers are
     * present. The output always ends with a newline.
     * <p>
     * The file is rewritten with LF line endings: user content is kept as
     * text, but CRLF line endings of a pre-existing file become LF.
     * <p>
     * A stray begin marker without its end marker counts as unmarked: the
     * block is appended on that run, and on the following run the splice
     * treats everything from the stray marker to the current end marker as
     * managed, which deletes the lines that sat between them - keep marker
     * pairs balanced when editing these files by hand.
     */
    private static void upsertBlock(Path file, String block) throws IOException {
        List<String> lines = Files.exists(file)
                ? Files.readAllLines(file, StandardCharsets.UTF_8)
                : new ArrayList<>();
        int begin = indexOfLine(lines, BEGIN_MARKER, 0);
        int end = begin >= 0 ? indexOfLine(lines, END_MARKER, begin + 1) : -1;
        if (begin >= 0 && end > begin) {
            lines.subList(begin, end + 1).clear();
        } else {
            begin = lines.size();
            if (!lines.isEmpty() && !lines.get(lines.size() - 1).isBlank()) {
                lines.add("");
            }
        }
        List<String> blockLines = new ArrayList<>();
        blockLines.add(BEGIN_MARKER);
        blockLines.addAll(blockLinesOf(block));
        blockLines.add(END_MARKER);
        lines.addAll(begin, blockLines);
        Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    private static List<String> blockLinesOf(String block) {
        List<String> blockLines = new ArrayList<>();
        for (String line : block.split("\n", -1)) {
            blockLines.add(line.stripTrailing());
        }
        while (!blockLines.isEmpty() && blockLines.get(blockLines.size() - 1).isBlank()) {
            blockLines.remove(blockLines.size() - 1);
        }
        return blockLines;
    }

    /**
     * Appends the "User paths" section to the managed block content: one
     * {@code - <key>: `<absolute path>`} line per user path, sorted by key
     * (deterministic for a given set, so re-provisioning stays byte-stable
     * and the upsert cannot duplicate the section). Null or empty user paths
     * return the block unchanged (a project without user paths renders no
     * section). The paths are made absolute here so the section stays
     * readable for the agent no matter how the caller resolved them.
     */
    static String withUserPathsSection(String block, Map<String, Path> userPaths) {
        if (userPaths == null || userPaths.isEmpty()) {
            return block;
        }
        Map<String, Path> sorted = new TreeMap<>();
        for (Map.Entry<String, Path> entry : userPaths.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                sorted.put(entry.getKey(), entry.getValue());
            }
        }
        if (sorted.isEmpty()) {
            return block;
        }
        StringBuilder section = new StringBuilder(block.stripTrailing());
        section.append("\n\n## User paths\n\n");
        section.append("The user linked these directories to the project in the project settings")
                .append(" (user paths). They are reachable from this session;")
                .append(" use them to work with datasets stored outside the working directory.");
        for (Map.Entry<String, Path> entry : sorted.entrySet()) {
            section.append("\n\n- ").append(entry.getKey()).append(": `")
                    .append(entry.getValue().toAbsolutePath()).append("`");
        }
        section.append("\n");
        return section.toString();
    }

    private static int indexOfLine(List<String> lines, String marker, int from) {
        for (int i = Math.max(0, from); i < lines.size(); i++) {
            if (lines.get(i).strip().equals(marker)) {
                return i;
            }
        }
        return -1;
    }

    private static String readResource(String path) throws IOException {
        try (InputStream is = AcpAgentContextProvisioner.class.getResourceAsStream(path)) {
            if (is == null) {
                throw new IOException("Missing classpath resource " + path);
            }
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Appends the convention's discovery note to a skill body, as the final
     * line below the frontmatter: {@code Discovery: <discoveryNote>}. The
     * classpath resource stays convention-neutral; the note is composed here,
     * at write time, from the convention's
     * {@link AcpAgentConventions#discoveryNote()}. Deterministic for a given
     * convention, so re-provisioning stays byte-stable.
     */
    private static String withDiscoveryNote(String skill, AcpAgentConventions conventions) {
        String body = skill.stripTrailing();
        if (!body.endsWith("\n")) {
            body = body + "\n";
        }
        return body + "Discovery: " + conventions.discoveryNote() + "\n";
    }
}
