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

package org.hkijena.jipipe.api.history.persistent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A fully materialized persistent history snapshot (wave D, #1419): the document's
 * content-addressed state. The tree maps a tree path (e.g.
 * {@code graph/nodes/<node-uuid>}, {@code metadata}) to the SHA-256 hex of the
 * object stored under it; the objects map holds those objects' canonical compact
 * JSON bytes (UTF-8, no pretty print). The tree document is the canonical compact
 * JSON serialization of the tree itself, and the tree hash is the SHA-256 hex of
 * those bytes: the dedup key of a snapshot.
 * <p>
 * Immutable: the maps are deep-copied (and object copies made) in the constructor
 * and the getters.
 */
public final class JIPipeSnapshotContent {

    private static final HexFormat HEX = HexFormat.of();

    private final Map<String, String> tree;
    private final Map<String, byte[]> objects;
    private final byte[] treeDocument;
    private final String treeHash;

    public JIPipeSnapshotContent(Map<String, String> tree, Map<String, byte[]> objects) {
        Objects.requireNonNull(tree, "tree");
        Objects.requireNonNull(objects, "objects");

        this.tree = new LinkedHashMap<>(tree);
        Map<String, byte[]> objectCopy = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : objects.entrySet()) {
            byte[] value = Objects.requireNonNull(entry.getValue(), "object bytes for " + entry.getKey());
            objectCopy.put(entry.getKey(), value.clone());
        }
        this.objects = objectCopy;

        for (Map.Entry<String, String> entry : this.tree.entrySet()) {
            if (!objectCopy.containsKey(entry.getValue())) {
                throw new IllegalArgumentException("The tree references object " + entry.getValue() + " (path " + entry.getKey() + "), which is not part of the snapshot");
            }
        }

        this.treeDocument = canonicalJsonOf(this.tree).getBytes(StandardCharsets.UTF_8);
        this.treeHash = sha256Hex(this.treeDocument);
    }

    /**
     * The tree: path to object hash (insertion order).
     */
    public Map<String, String> getTree() {
        return Collections.unmodifiableMap(tree);
    }

    /**
     * The objects: hash to canonical compact JSON bytes.
     */
    public Map<String, byte[]> getObjects() {
        Map<String, byte[]> copy = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : objects.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        return Collections.unmodifiableMap(copy);
    }

    /**
     * The serialized {@code {path -> object hash}} tree document (canonical compact JSON, UTF-8).
     */
    public byte[] getTreeDocument() {
        return treeDocument.clone();
    }

    /**
     * The SHA-256 hex of the tree document bytes; the snapshot's dedup key.
     */
    public String getTreeHash() {
        return treeHash;
    }

    @Override
    public String toString() {
        return "JIPipeSnapshotContent{tree=" + treeHash + ", objects=" + objects.keySet() + "}";
    }

    /**
     * The canonical compact JSON serialization of the tree ({@code {"<path>":"<hash>"}}),
     * in the tree's insertion order.
     */
    private static String canonicalJsonOf(Map<String, String> tree) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> entry : tree.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            appendJsonString(sb, entry.getKey());
            sb.append(':');
            appendJsonString(sb, entry.getValue());
        }
        return sb.append('}').toString();
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
