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

package org.hkijena.jipipe;

import org.hkijena.jipipe.api.JIPipeStandardMetadata;
import org.hkijena.jipipe.api.metadata.JIPipeAuthorMetadata;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the deterministic same-id winner of
 * {@link JIPipeDependency#simplifyAndMinimize(Set, boolean)}.
 * <p>
 * Two dependencies with the same id (e.g. the registered core plugin object and
 * the shared {@code CorePlugin.AS_DEPENDENCY} singleton) used to resolve
 * first-wins over a HashSet/Stack iteration order, so the emitted dependencies
 * document depended on registry iteration order (#1461). The winner must be the
 * dependency with the richest metadata (count of filled name, description,
 * authors, website and license fields), independent of the input order.
 */
public class JIPipeDependencySimplifyTest {

    /**
     * Builds a mutable dependency with explicit metadata field values.
     *
     * @param id          the dependency id
     * @param name        the metadata name ("" = blank)
     * @param description the metadata description ("" = blank)
     * @param authors     the number of authors to add
     * @param website     the metadata website ("" = blank)
     * @param license     the metadata license ("" = blank)
     */
    private static JIPipeMutableDependency dependency(String id, String name, String description,
                                                      int authors, String website, String license) {
        JIPipeMutableDependency dependency = new JIPipeMutableDependency(id, "1.0.0", name);
        JIPipeStandardMetadata metadata = dependency.getMetadata();
        metadata.setDescription(new HTMLText(description));
        for (int i = 0; i < authors; i++) {
            metadata.getAuthors().add(new JIPipeAuthorMetadata.Builder()
                    .firstName("First" + i)
                    .lastName("Author")
                    .build());
        }
        metadata.setWebsite(website);
        metadata.setLicense(license);
        return dependency;
    }

    /**
     * The single element of a one-entry result set
     */
    private static JIPipeDependency onlyEntry(Set<JIPipeDependency> result) {
        assertEquals(1, result.size(), "the same ID deduplicates to a single entry");
        return result.iterator().next();
    }

    /**
     * A dependency with a non-blank description and at least one author beats a
     * blank one with the same ID, no matter which is iterated first.
     */
    @Test
    void sameIdPrefersRicherMetadataRegardlessOfInsertionOrder() {
        JIPipeMutableDependency rich = dependency("test:same", "Same Dependency", "A rich description",
                1, "https://example.org", "MIT");
        JIPipeMutableDependency bare = dependency("test:same", "", "", 0, "", "");

        // A List, not a Set: Set equality is order-insensitive, so a set of the
        // two orderings deduplicates to one. The iterator-order pins below make
        // the two-pass coverage part of the test itself.
        List<LinkedHashSet<JIPipeDependency>> inputs = List.of(
                new LinkedHashSet<JIPipeDependency>(List.of(rich, bare)),
                new LinkedHashSet<JIPipeDependency>(List.of(bare, rich)));
        assertEquals(rich, inputs.get(0).iterator().next(), "the first input is the rich-first ordering");
        assertEquals(bare, inputs.get(1).iterator().next(), "the second input is the bare-first ordering");
        int order = 0;
        for (LinkedHashSet<JIPipeDependency> input : inputs) {
            order++;
            Set<JIPipeDependency> result = JIPipeDependency.simplifyAndMinimize(input, true);
            JIPipeStandardMetadata metadata = onlyEntry(result).getMetadata();
            assertEquals("Same Dependency", metadata.getName(),
                    "the richer metadata wins (insertion order " + order + ")");
            assertEquals("A rich description", metadata.getDescription().getBody(),
                    "the richer metadata wins (insertion order " + order + ")");
            assertEquals(1, metadata.getAuthors().size(),
                    "the richer metadata wins (insertion order " + order + ")");
            assertEquals("https://example.org", metadata.getWebsite(),
                    "the richer metadata wins (insertion order " + order + ")");
            assertEquals("MIT", metadata.getLicense(),
                    "the richer metadata wins (insertion order " + order + ")");
        }
        assertEquals(2, order, "both insertion orders were checked");
    }

    /**
     * Two same-id dependencies with equal richness (identical field values)
     * produce one entry whose metadata values are the same for both insertion
     * orders: the tie rule is stable, not arbitrary.
     */
    @Test
    void sameIdTieKeepsFirstConsistent() {
        JIPipeMutableDependency first = dependency("test:same", "Tied", "Equal description",
                1, "https://example.org", "MIT");
        JIPipeMutableDependency second = dependency("test:same", "Tied", "Equal description",
                1, "https://example.org", "MIT");

        // A List, not a Set: Set equality is order-insensitive, so a set of the
        // two orderings deduplicates to one. The iterator-order pins below make
        // the two-pass coverage part of the test itself.
        List<LinkedHashSet<JIPipeDependency>> inputs = List.of(
                new LinkedHashSet<JIPipeDependency>(List.of(first, second)),
                new LinkedHashSet<JIPipeDependency>(List.of(second, first)));
        assertEquals(first, inputs.get(0).iterator().next(), "the first input is the first-inserted ordering");
        assertEquals(second, inputs.get(1).iterator().next(), "the second input is the second-inserted ordering");
        int order = 0;
        for (LinkedHashSet<JIPipeDependency> input : inputs) {
            order++;
            Set<JIPipeDependency> result = JIPipeDependency.simplifyAndMinimize(input, true);
            JIPipeStandardMetadata metadata = onlyEntry(result).getMetadata();
            assertEquals("Tied", metadata.getName(),
                    "the tie keeps identical values (insertion order " + order + ")");
            assertEquals("Equal description", metadata.getDescription().getBody(),
                    "the tie keeps identical values (insertion order " + order + ")");
            assertEquals(1, metadata.getAuthors().size(),
                    "the tie keeps identical values (insertion order " + order + ")");
            assertEquals("https://example.org", metadata.getWebsite(),
                    "the tie keeps identical values (insertion order " + order + ")");
            assertEquals("MIT", metadata.getLicense(),
                    "the tie keeps identical values (insertion order " + order + ")");
        }
        assertEquals(2, order, "both insertion orders were checked");
    }

    /**
     * Dependencies with distinct ids never merge (guards against over-merging)
     */
    @Test
    void differentIdsAllKept() {
        Set<JIPipeDependency> input = new LinkedHashSet<>(List.of(
                dependency("test:one", "One", "First", 0, "", ""),
                dependency("test:two", "Two", "Second", 1, "", ""),
                dependency("test:three", "Three", "Third", 0, "https://example.org", "")));

        Set<JIPipeDependency> result = JIPipeDependency.simplifyAndMinimize(input, true);
        Set<String> ids = new HashSet<>();
        for (JIPipeDependency dependency : result) {
            ids.add(dependency.getDependencyId());
        }
        assertEquals(Set.of("test:one", "test:two", "test:three"), ids,
                "dependencies with distinct ids all survive");
    }

    /**
     * A dependency carrying sub-dependencies still flattens into the result,
     * and every returned entry carries the minimized (empty) nested set
     */
    @Test
    void nestedDependenciesStillFlattened() {
        JIPipeMutableDependency child = dependency("test:child", "Child", "Child description", 0, "", "");
        JIPipeMutableDependency parent = dependency("test:parent", "Parent", "Parent description", 1, "", "");
        parent.getDependencies().add(child);

        Set<JIPipeDependency> result = JIPipeDependency.simplifyAndMinimize(
                new LinkedHashSet<>(List.of(parent)), true);

        Set<String> ids = new HashSet<>();
        for (JIPipeDependency dependency : result) {
            ids.add(dependency.getDependencyId());
            assertEquals(0, dependency.getDependencies().size(),
                    "the returned entries are minimized copies without nested dependencies");
        }
        assertEquals(Set.of("test:parent", "test:child"), ids,
                "the sub-dependency is flattened into the result");
    }
}
