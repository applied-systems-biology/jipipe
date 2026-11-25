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

/**
 * Provisions the agent context of an ACP session into a project directory:
 * the managed JIPipe block (upserted between markers) in AGENTS.md and
 * CLAUDE.md, plus the seven agent skills into {@code .opencode/skills/<id>/
 * SKILL.md} and {@code .claude/skills/<id>/SKILL.md}. The block and the skills
 * are classpath resources under {@code org/hkijena/jipipe/api/acp/context/};
 * the skill layout is what {@link AcpAgentSkillCatalog} reads back and what
 * the {@code list_skills} and {@code load_skill} operations serve.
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
    private static final String SKILL_RESOURCE_PREFIX = "/org/hkijena/jipipe/api/acp/context/skills/";
    private static final String AGENTS_FILE_NAME = "AGENTS.md";
    private static final String CLAUDE_FILE_NAME = "CLAUDE.md";
    private static final String SKILL_FILE_NAME = "SKILL.md";
    private static final List<String> SKILL_ROOTS = List.of(".opencode/skills", ".claude/skills");

    /**
     * The provisioned skill ids (the directory names under the skill roots).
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
     * Provisions the agent context into a context directory: the agents block
     * into AGENTS.md and CLAUDE.md, the seven skills into both skill roots.
     * Existing user content is kept; only the content between the managed
     * markers is replaced. Files are written as UTF-8.
     *
     * @param contextDir the directory to provision (may be null, which is logged and skipped)
     */
    public static void provision(Path contextDir) {
        if (contextDir == null) {
            logger.warn("Cannot provision the agent context: no context directory");
            return;
        }
        try {
            provision(contextDir, readResource(AGENTS_BLOCK_RESOURCE));
        } catch (Exception e) {
            logger.warn("Provisioning the agent context in {} failed: {}", contextDir, e.toString(), e);
        }
    }

    /**
     * Same as {@link #provision(Path)} with the agents block content given
     * instead of read from the classpath (the seam the upsert tests use).
     *
     * @param contextDir  the directory to provision (may be null, which is skipped)
     * @param agentsBlock the managed block content for AGENTS.md and CLAUDE.md
     */
    static void provision(Path contextDir, String agentsBlock) {
        if (contextDir == null) {
            return;
        }
        try {
            Files.createDirectories(contextDir);
            upsertBlock(contextDir.resolve(AGENTS_FILE_NAME), agentsBlock);
            upsertBlock(contextDir.resolve(CLAUDE_FILE_NAME), agentsBlock);
            for (String id : SKILL_IDS) {
                String skill = readResource(SKILL_RESOURCE_PREFIX + id + "/" + SKILL_FILE_NAME);
                for (String skillRoot : SKILL_ROOTS) {
                    Path directory = contextDir.resolve(skillRoot).resolve(id);
                    Files.createDirectories(directory);
                    Files.writeString(directory.resolve(SKILL_FILE_NAME), skill, StandardCharsets.UTF_8);
                }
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
}
