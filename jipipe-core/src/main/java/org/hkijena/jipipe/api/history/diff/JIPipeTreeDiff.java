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

package org.hkijena.jipipe.api.history.diff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * A general-purpose, recursive diff of two JSON trees: it walks object fields
 * and array elements and reports every leaf whose value differs, together with
 * the path that leads to it.
 * <p>
 * Paths are the concatenation of the object fields on the way down, joined
 * with dots, with array elements appended as {@code [i]} (no separator), for
 * example {@code jipipe:metadata-v1.location/_.x} for the object field
 * {@code jipipe:metadata-v1}, the nested field {@code location/_}, and the
 * nested field {@code x}. The root itself is the empty path. Object fields may
 * contain dots, colons, and slashes of their own (JSON keys are quoted
 * strings, not a nested separator), so a path is unambiguous for a given
 * tree: it is the field-by-field spelling of the location.
 * <p>
 * A {@code null} or {@link com.fasterxml.jackson.databind.node.MissingNode}
 * node is treated as absent: present in one tree only, the location is
 * reported as Added (absent in before) or Removed (absent in after). Two
 * equal trees produce an empty list.
 * <p>
 * This is the one diff implementation shared by the later consumers of the
 * history engine: the history dock, the time-machine dialog, and the agent
 * diff operation. It is pure and UI-free: no JIPipe instance is required,
 * and the input nodes are never modified.
 */
public final class JIPipeTreeDiff {

    private JIPipeTreeDiff() {
    }

    /**
     * Compares two JSON trees and reports every difference as an {@link Entry}.
     * <p>
     * Object trees are compared field by field, array trees element by element
     * (common indices recursed, the tail beyond the shorter length reported as
     * Added or Removed elements), and any location whose values differ but are
     * not both objects or both arrays is reported as a single Changed entry
     * holding both values. {@code null} and missing nodes are treated as absent.
     *
     * @param before the previous tree, or null if the location did not exist yet
     * @param after  the current tree, or null if the location no longer exists
     * @return an unmodifiable list of the entries, empty if the trees are equal
     */
    public static List<Entry> diffTrees(JsonNode before, JsonNode after) {
        List<Entry> entries = new ArrayList<>();
        diff(before, after, "", entries);
        return Collections.unmodifiableList(entries);
    }

    /**
     * The kind of a difference at one location.
     */
    public enum Type {
        /**
         * The location is absent in the before tree and present in the after tree.
         */
        Added,
        /**
         * The location is present in the before tree and absent in the after tree.
         */
        Removed,
        /**
         * The location is present in both trees, but the values differ.
         */
        Changed
    }

    /**
     * One difference between two trees: the path of the location, the kind of
     * the difference, and the value on each side (null on the absent side).
     * Entries are immutable; the held nodes are the exact nodes of the input
     * trees, not copies.
     */
    public static class Entry {
        private final String path;
        private final Type type;
        private final JsonNode before;
        private final JsonNode after;

        Entry(String path, Type type, JsonNode before, JsonNode after) {
            this.path = path;
            this.type = type;
            this.before = before;
            this.after = after;
        }

        /**
         * @return the path of the location, dot-separated object fields and
         * {@code [i]} array elements, or the empty string for the root
         */
        public String getPath() {
            return path;
        }

        /**
         * @return the kind of the difference
         */
        public Type getType() {
            return type;
        }

        /**
         * @return the value in the before tree, or null if the location was
         * absent there
         */
        public JsonNode getBefore() {
            return before;
        }

        /**
         * @return the value in the after tree, or null if the location is
         * absent there
         */
        public JsonNode getAfter() {
            return after;
        }

        @Override
        public String toString() {
            return type + " " + path + ": " + render(before) + " -> " + render(after);
        }

        private static String render(JsonNode node) {
            return node == null ? "<absent>" : node.toString();
        }
    }

    /**
     * Recurses into the two nodes of one location and collects the entries of
     * every difference below it.
     */
    private static void diff(JsonNode before, JsonNode after, String path, List<Entry> entries) {
        boolean beforeAbsent = before == null || before.isMissingNode();
        boolean afterAbsent = after == null || after.isMissingNode();
        if (beforeAbsent && afterAbsent) {
            return;
        }
        if (before.equals(after)) {
            return;
        }
        if (beforeAbsent) {
            entries.add(new Entry(path, Type.Added, null, after));
            return;
        }
        if (afterAbsent) {
            entries.add(new Entry(path, Type.Removed, before, null));
            return;
        }
        if (before.isObject() && after.isObject()) {
            diffObjects((ObjectNode) before, (ObjectNode) after, path, entries);
        } else if (before.isArray() && after.isArray()) {
            diffArrays((ArrayNode) before, (ArrayNode) after, path, entries);
        } else {
            entries.add(new Entry(path, Type.Changed, before, after));
        }
    }

    /**
     * Compares two object nodes field by field: fields only in the before node
     * are Removed, fields only in the after node are Added, fields in both are
     * recursed.
     */
    private static void diffObjects(ObjectNode before, ObjectNode after, String path, List<Entry> entries) {
        Iterator<Map.Entry<String, JsonNode>> fields = before.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String fieldPath = join(path, field.getKey());
            JsonNode afterValue = after.get(field.getKey());
            if (afterValue == null || afterValue.isMissingNode()) {
                entries.add(new Entry(fieldPath, Type.Removed, field.getValue(), null));
            } else {
                diff(field.getValue(), afterValue, fieldPath, entries);
            }
        }
        fields = after.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode beforeValue = before.get(field.getKey());
            if (beforeValue == null || beforeValue.isMissingNode()) {
                entries.add(new Entry(join(path, field.getKey()), Type.Added, null, field.getValue()));
            }
        }
    }

    /**
     * Compares two array nodes element by element: the common prefix is
     * recursed, the excess tail of the before node is Removed, the excess tail
     * of the after node is Added.
     */
    private static void diffArrays(ArrayNode before, ArrayNode after, String path, List<Entry> entries) {
        int common = Math.min(before.size(), after.size());
        for (int i = 0; i < common; i++) {
            diff(before.get(i), after.get(i), path + "[" + i + "]", entries);
        }
        for (int i = common; i < before.size(); i++) {
            entries.add(new Entry(path + "[" + i + "]", Type.Removed, before.get(i), null));
        }
        for (int i = common; i < after.size(); i++) {
            entries.add(new Entry(path + "[" + i + "]", Type.Added, null, after.get(i)));
        }
    }

    /**
     * Joins a field name to its parent path with a dot.
     */
    private static String join(String parentPath, String field) {
        return parentPath.isEmpty() ? field : parentPath + "." + field;
    }
}
