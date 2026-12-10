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

package org.hkijena.jipipe.api.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The curated KDB queries: the committed source file that the retrieval
 * artifact's behavior snapshot is generated from (design spec 5.8).
 * <p>
 * Each record pins one query plus the structural expectations the snapshot
 * must satisfy: a binary {@code find} (the one entry the query must resolve
 * to), a list of entry keys the result set must contain, a list of entry keys
 * it must not contain, and the flag for queries that must return nothing.
 * The {@code rationale} documents why the pin guards what it guards; it is
 * copied verbatim from the former golden test and survives into the artifact.
 * <p>
 * The records are parsed from a JSON array with Jackson tree nodes; unknown
 * fields are ignored by construction, lists default to empty, and
 * {@code find} is null when absent.
 */
public final class KdbCuratedQueries {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private KdbCuratedQueries() {
    }

    /**
     * One curated query. The ids are stable string literals: they are
     * persisted in the shipped artifact snapshot and must not change.
     *
     * @param id            the stable record id
     * @param query         the query text
     * @param rationale     documentation of what the pin guards
     * @param find          the entry key the query must resolve to, or null
     * @param mustContain   entry keys the result set must include (never null)
     * @param mustNotContain entry keys the result set must exclude (never null)
     * @param expectEmpty   whether the query must return nothing
     */
    public record KdbCuratedQuery(String id,
                                  String query,
                                  String rationale,
                                  String find,
                                  List<String> mustContain,
                                  List<String> mustNotContain,
                                  boolean expectEmpty) {
        /**
         * Defensive copy: the lists are normalized to unmodifiable views so
         * callers cannot mutate a loaded record.
         */
        public KdbCuratedQuery {
            mustContain = mustContain == null
                    ? Collections.emptyList() : List.copyOf(mustContain);
            mustNotContain = mustNotContain == null
                    ? Collections.emptyList() : List.copyOf(mustNotContain);
        }
    }

    /**
     * Loads the curated queries from a file: a JSON array of record objects.
     * Unknown fields are ignored; missing lists default to empty, a missing
     * {@code find} to null, a missing {@code expectEmpty} to false.
     *
     * @param file the curated queries file
     * @return the loaded queries, in file order
     * @throws IllegalArgumentException if the root is not a JSON array or a
     *                                  record is not a JSON object
     * @throws IllegalStateException    if reading the file fails
     */
    public static List<KdbCuratedQuery> load(Path file) {
        JsonNode root;
        try {
            root = MAPPER.readTree(Files.readAllBytes(file));
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the curated queries file " + file + ": "
                    + e.getMessage(), e);
        }
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("The curated queries file " + file
                    + " must contain a JSON array of query records");
        }
        List<KdbCuratedQuery> queries = new ArrayList<>();
        for (JsonNode record : root) {
            if (!record.isObject()) {
                throw new IllegalArgumentException("Every entry of the curated queries file "
                        + file + " must be a JSON object");
            }
            queries.add(parseRecord(record));
        }
        return Collections.unmodifiableList(queries);
    }

    /**
     * Loads the curated queries from a classpath resource, for example
     * {@code /org/hkijena/jipipe/ai/kdb/curated-queries.json}.
     *
     * @param classpathLocation the classpath location of the resource
     * @return the loaded queries, in file order
     * @throws IllegalStateException if the resource is missing from the
     *                                classpath or cannot be read
     */
    public static List<KdbCuratedQuery> loadResource(String classpathLocation) {
        try (InputStream stream = KdbCuratedQueries.class.getResourceAsStream(classpathLocation)) {
            if (stream == null) {
                throw new IllegalStateException("The curated queries resource is missing from the "
                        + "classpath: " + classpathLocation);
            }
            JsonNode root = MAPPER.readTree(stream);
            if (root == null || !root.isArray()) {
                throw new IllegalArgumentException("The curated queries resource " + classpathLocation
                        + " must contain a JSON array of query records");
            }
            List<KdbCuratedQuery> queries = new ArrayList<>();
            for (JsonNode record : root) {
                if (!record.isObject()) {
                    throw new IllegalArgumentException("Every entry of the curated queries resource "
                            + classpathLocation + " must be a JSON object");
                }
                queries.add(parseRecord(record));
            }
            return Collections.unmodifiableList(queries);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the curated queries resource "
                    + classpathLocation + ": " + e.getMessage(), e);
        }
    }

    private static KdbCuratedQuery parseRecord(JsonNode record) {
        return new KdbCuratedQuery(
                textOrNull(record, "id"),
                textOrNull(record, "query"),
                textOrNull(record, "rationale"),
                textOrNull(record, "find"),
                stringList(record, "mustContain"),
                stringList(record, "mustNotContain"),
                record.path("expectEmpty").asBoolean(false));
    }

    private static String textOrNull(JsonNode record, String field) {
        JsonNode value = record.get(field);
        return value == null || !value.isTextual() ? null : value.asText();
    }

    private static List<String> stringList(JsonNode record, String field) {
        JsonNode value = record.get(field);
        if (value == null || !value.isArray()) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : value) {
            if (item.isTextual()) {
                result.add(item.asText());
            }
        }
        return result;
    }

    /**
     * The structural problems of a set of curated queries against the keys
     * of a corpus: an empty list means the queries are structurally valid.
     * <p>
     * Checked per record: the id must be non-empty and unique, the query and
     * the rationale must be non-empty, and every {@code find},
     * {@code mustContain} and {@code mustNotContain} key must exist in the
     * corpus.
     *
     * @param queries   the curated queries
     * @param entryKeys the entry keys of the corpus to validate against
     * @return the list of problems, empty if there are none
     */
    public static List<String> structuralProblems(List<KdbCuratedQuery> queries, Set<String> entryKeys) {
        List<String> problems = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (KdbCuratedQuery query : queries) {
            String id = query.id() == null || query.id().isEmpty() ? "<empty id>" : query.id();
            if (query.id() == null || query.id().isEmpty()) {
                problems.add("Record " + id + ": id must be non-empty");
            } else if (!seenIds.add(query.id())) {
                problems.add("Duplicate id: " + id);
            }
            if (query.query() == null || query.query().isEmpty()) {
                problems.add("Record " + id + ": query must be non-empty");
            }
            if (query.rationale() == null || query.rationale().isEmpty()) {
                problems.add("Record " + id + ": rationale must be non-empty");
            }
            if (query.find() != null && !entryKeys.contains(query.find())) {
                problems.add("Record " + id + ": find key not in corpus: " + query.find());
            }
            for (String key : query.mustContain()) {
                if (!entryKeys.contains(key)) {
                    problems.add("Record " + id + ": mustContain key not in corpus: " + key);
                }
            }
            for (String key : query.mustNotContain()) {
                if (!entryKeys.contains(key)) {
                    problems.add("Record " + id + ": mustNotContain key not in corpus: " + key);
                }
            }
        }
        return problems;
    }
}
