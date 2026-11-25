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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads back the agent skills provisioned into a context directory (the ACP
 * context directory, see {@link AcpAgentContextDirectories}):
 * {@code <contextDir>/.opencode/skills/<id>/SKILL.md} as the provisioner
 * writes it. Plain Java (no Swing), path-based, so tests can point it at a
 * temporary directory.
 * <p>
 * Every failure fails closed: a null context directory, a missing skills
 * directory, an unreadable file, an unknown id, an id that is not a plain
 * directory name or resolves outside the skills root, and a malformed
 * frontmatter yield an empty list or an empty Optional, never a throw.
 */
public final class AcpAgentSkillCatalog {

    private static final String SKILLS_ROOT = ".opencode/skills";

    private AcpAgentSkillCatalog() {
    }

    /**
     * One provisioned agent skill.
     *
     * @param id          the skill id (the directory name under the skills root)
     * @param name        the display name (frontmatter {@code name:})
     * @param description the description (frontmatter {@code description:})
     */
    public record AcpAgentSkill(String id, String name, String description) {
    }

    /**
     * One parsed SKILL.md: the frontmatter values plus the body.
     */
    private record ParsedSkill(String name, String description, String body) {
    }

    /**
     * Lists the provisioned skills, sorted by id. A skill is a directory under
     * {@code <contextDir>/.opencode/skills} whose {@code SKILL.md} carries a
     * well-formed frontmatter with non-blank {@code name:} and
     * {@code description:} values; malformed skills are skipped.
     *
     * @param contextDir the context directory (may be null or without a skills directory)
     * @return the skills sorted by id; empty when nothing is provisioned
     */
    public static List<AcpAgentSkill> list(Path contextDir) {
        Path skillsRoot = skillsRoot(contextDir);
        if (skillsRoot == null) {
            return List.of();
        }
        List<AcpAgentSkill> skills = new ArrayList<>();
        try (Stream<Path> entries = Files.list(skillsRoot)) {
            for (Path directory : entries.filter(Files::isDirectory).toList()) {
                parse(directory.resolve("SKILL.md")).ifPresent(parsed -> skills.add(
                        new AcpAgentSkill(directory.getFileName().toString(), parsed.name(), parsed.description())));
            }
        } catch (IOException e) {
            return List.of();
        }
        skills.sort(Comparator.comparing(AcpAgentSkill::id));
        return List.copyOf(skills);
    }

    /**
     * Returns the body of one skill: everything after the closing {@code ---}
     * line of its SKILL.md, trimmed.
     *
     * @param contextDir the context directory (may be null or without a skills directory)
     * @param id         the skill id (the directory name, as {@link #list(Path)} reports it)
     * @return the body, or empty when the id is unknown, refused (not a plain
     *         directory name inside the skills root), or the skill file is malformed
     */
    public static Optional<String> body(Path contextDir, String id) {
        Path skillsRoot = skillsRoot(contextDir);
        if (skillsRoot == null) {
            return Optional.empty();
        }
        Path skillDirectory = containedChild(skillsRoot, id);
        if (skillDirectory == null) {
            return Optional.empty();
        }
        return parse(skillDirectory.resolve("SKILL.md")).map(ParsedSkill::body);
    }

    private static Path skillsRoot(Path contextDir) {
        if (contextDir == null) {
            return null;
        }
        Path skillsRoot = contextDir.resolve(SKILLS_ROOT);
        return Files.isDirectory(skillsRoot) ? skillsRoot : null;
    }

    /**
     * Resolves a skill id to its directory under the skills root, refusing
     * everything that could leave the root. The containment check is on the
     * NORMALIZED path (not on the id's spelling), which also covers Windows
     * drive and device prefixes such as {@code "C:Users"}, where resolving
     * would jump out of the root on a rooted drive-relative path.
     *
     * @param skillsRoot the skills root (absolute or relative, not null)
     * @param id         a candidate skill id
     * @return the directory, or null when the id is blank, not a plain
     *         directory name, invalid on this platform, or resolves
     *         outside the skills root
     */
    private static Path containedChild(Path skillsRoot, String id) {
        if (id == null || id.isBlank() || id.contains("/") || id.contains("\\")) {
            return null;
        }
        Path directory;
        try {
            Path root = skillsRoot.toAbsolutePath().normalize();
            Path resolved = root.resolve(id).normalize();
            if (!resolved.startsWith(root) || root.equals(resolved)) {
                return null;
            }
            directory = resolved;
        } catch (InvalidPathException e) {
            return null;
        }
        return directory;
    }

    /**
     * Parses a SKILL.md with a minimal frontmatter reader: the lines between
     * the first two {@code ---} lines carry single-line {@code name:} and
     * {@code description:} keys (the provisioner writes single-line values, so
     * no multi-line folding, quoting, or nesting is handled); the body is
     * everything after the closing {@code ---} line, trimmed.
     *
     * @param file the SKILL.md path
     * @return the parsed skill, or empty when the file is unreadable or its
     *         frontmatter is missing, unclosed, or lacks a non-blank
     *         {@code name:} or {@code description:} value
     */
    private static Optional<ParsedSkill> parse(Path file) {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return Optional.empty();
        }
        List<String> lines = content.lines().toList();
        if (lines.isEmpty() || !lines.get(0).strip().equals("---")) {
            return Optional.empty();
        }
        int close = -1;
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).strip().equals("---")) {
                close = i;
                break;
            }
        }
        if (close < 0) {
            return Optional.empty();
        }
        String name = null;
        String description = null;
        for (int i = 1; i < close; i++) {
            String line = lines.get(i).strip();
            if (line.startsWith("name:") && name == null) {
                name = line.substring("name:".length()).strip();
            } else if (line.startsWith("description:") && description == null) {
                description = line.substring("description:".length()).strip();
            }
        }
        if (name == null || name.isBlank() || description == null || description.isBlank()) {
            return Optional.empty();
        }
        String body = String.join("\n", lines.subList(close + 1, lines.size())).strip();
        return Optional.of(new ParsedSkill(name, description, body));
    }
}
