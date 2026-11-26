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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads back the agent skills provisioned into a context directory (the ACP
 * context directory, see {@link AcpAgentContextDirectories}) across every
 * convention root of {@link AcpAgentConventions#ALL_SKILL_ROOTS}:
 * {@code <contextDir>/<root>/<id>/SKILL.md} for each root, in the order the
 * roots are declared. Plain Java (no Swing), path-based, so tests can point
 * it at a temporary directory.
 * <p>
 * The same skill id may exist in several roots. The provisioner writes each
 * skill to exactly one root (the launched agent's own), so a multi-root id
 * only occurs in a project provisioned by the previous release (the legacy
 * union files), which is what the rule below still serves. Duplicates
 * resolve to the FIRST root in {@link AcpAgentConventions#ALL_SKILL_ROOTS}
 * order whose {@code SKILL.md} parses well-formed (deterministic
 * first-well-formed-root-wins): that root's name and description are what
 * {@link #list} advertises, and that root's body is what {@link #body}
 * returns; the id never appears more than once. An id that is malformed in
 * every root is omitted from {@link #list}, and {@link #body} returns empty
 * for it (the {@code load_skill} route fails closed).
 * <p>
 * In a project provisioned by more than one agent convention, the MCP
 * read-back serves the first root's body, whose {@code Discovery:} line names
 * that root, not the asking agent's own (cosmetic; each agent's own root and
 * instruction file carry the correct notes).
 * <p>
 * Every failure fails closed: a null context directory, a missing skills
 * directory, an unreadable file, an unknown id, an id that is not a plain
 * directory name or resolves outside a skills root, and a malformed
 * frontmatter yield an empty list or an empty Optional, never a throw.
 * A failure reading one root (a missing directory, an unreadable entry, an
 * invalid path) only skips that root; the other roots are still read.
 */
public final class AcpAgentSkillCatalog {

    private AcpAgentSkillCatalog() {
    }

    /**
     * One provisioned agent skill.
     *
     * @param id          the skill id (the directory name under a skills root)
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
     * Lists the provisioned skills of every convention root, sorted by id. A
     * skill is a directory under one of the roots of
     * {@link AcpAgentConventions#ALL_SKILL_ROOTS} whose {@code SKILL.md}
     * carries a well-formed frontmatter with non-blank {@code name:} and
     * {@code description:} values; malformed skills are skipped. Duplicates
     * by id resolve to the FIRST root in
     * {@link AcpAgentConventions#ALL_SKILL_ROOTS} order whose {@code SKILL.md}
     * parses well-formed (first-well-formed-root-wins): that root's name and
     * description are advertised, and an id malformed in every root is
     * omitted.
     *
     * @param contextDir the context directory (may be null or without a skills directory)
     * @return the skills sorted by id; empty when nothing is provisioned
     */
    public static List<AcpAgentSkill> list(Path contextDir) {
        if (contextDir == null) {
            return List.of();
        }
        Map<String, AcpAgentSkill> byId = new LinkedHashMap<>();
        for (String root : AcpAgentConventions.ALL_SKILL_ROOTS) {
            for (AcpAgentSkill skill : readRoot(contextDir.resolve(root))) {
                byId.putIfAbsent(skill.id(), skill);
            }
        }
        List<AcpAgentSkill> skills = new ArrayList<>(byId.values());
        skills.sort(Comparator.comparing(AcpAgentSkill::id));
        return List.copyOf(skills);
    }

    /**
     * Returns the body of one skill: everything after the closing {@code ---}
     * line of its SKILL.md, trimmed. The id resolves through the same rule as
     * {@link #list(Path)}: the FIRST root in
     * {@link AcpAgentConventions#ALL_SKILL_ROOTS} order whose {@code SKILL.md}
     * parses well-formed wins; a skill that is malformed in every root yields
     * an empty Optional (the {@code load_skill} route fails closed).
     *
     * @param contextDir the context directory (may be null or without a skills directory)
     * @param id         the skill id (the directory name, as {@link #list(Path)} reports it)
     * @return the body, or empty when the id is unknown, refused (not a plain
     *         directory name inside a skills root), or the skill file is malformed
     */
    public static Optional<String> body(Path contextDir, String id) {
        if (contextDir == null) {
            return Optional.empty();
        }
        for (String root : AcpAgentConventions.ALL_SKILL_ROOTS) {
            Path skillsRoot = contextDir.resolve(root);
            if (!Files.isDirectory(skillsRoot)) {
                continue;
            }
            Path skillDirectory = containedChild(skillsRoot, id);
            if (skillDirectory == null) {
                continue;
            }
            Optional<String> body = parse(skillDirectory.resolve("SKILL.md")).map(ParsedSkill::body);
            if (body.isPresent()) {
                return body;
            }
        }
        return Optional.empty();
    }

    /**
     * Reads the well-formed skills of one skills root. The root may be
     * missing or unreadable: that is a closed empty result for this root
     * only, so the other roots are still read.
     *
     * @param skillsRoot a skills root under the context directory
     * @return the well-formed skills of that root; empty when the root is
     *         missing or unreadable
     */
    private static List<AcpAgentSkill> readRoot(Path skillsRoot) {
        if (!Files.isDirectory(skillsRoot)) {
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
        return skills;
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
