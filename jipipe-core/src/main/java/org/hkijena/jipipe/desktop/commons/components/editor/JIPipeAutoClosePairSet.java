/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichweite-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.desktop.commons.components.editor;

import java.util.List;
import java.util.Map;
import java.util.HashMap;

/**
 * Per-language auto-close pair data (#1124, VS Code {@code languageDefined}
 * strictness): the pairs are data per language, not global behavior.
 * Unknown mime types fall back to a plain bracket set without quotes.
 */
public final class JIPipeAutoClosePairSet {

    /**
     * One auto-close pair: the typed opener and its closer.
     */
    public record Pair(char opener, char closer) {
    }

    private final List<Pair> pairs;

    private JIPipeAutoClosePairSet(List<Pair> pairs) {
        this.pairs = List.copyOf(pairs);
    }

    /**
     * @return the pairs of this language, in typing order
     */
    public List<Pair> getPairs() {
        return pairs;
    }

    /**
     * @param typed the typed character
     * @return the pair whose opener is the typed character, or null
     */
    public Pair pairForOpener(char typed) {
        for (Pair pair : pairs) {
            if (pair.opener() == typed) {
                return pair;
            }
        }
        return null;
    }

    /**
     * @param typed the typed character
     * @return the pair whose closer is the typed character, or null
     */
    public Pair pairForCloser(char typed) {
        for (Pair pair : pairs) {
            if (pair.closer() == typed) {
                return pair;
            }
        }
        return null;
    }

    /**
     * The fallback set: brackets only, no quotes (safe for any language).
     */
    public static JIPipeAutoClosePairSet bracketsOnly() {
        return new JIPipeAutoClosePairSet(List.of(new Pair('(', ')'), new Pair('[', ']'), new Pair('{', '}')));
    }

    /**
     * The expression language: brackets and double quotes (string literals),
     * no single quotes (single quotes are not string delimiters there).
     */
    public static JIPipeAutoClosePairSet expression() {
        return new JIPipeAutoClosePairSet(List.of(new Pair('(', ')'), new Pair('[', ']'), new Pair('"', '"')));
    }

    /**
     * The Python set: brackets plus both quote kinds.
     */
    public static JIPipeAutoClosePairSet python() {
        return new JIPipeAutoClosePairSet(List.of(new Pair('(', ')'), new Pair('[', ']'), new Pair('{', '}'),
                new Pair('"', '"'), new Pair('\'', '\'')));
    }

    /**
     * The ImageJ macro set: brackets plus double quotes.
     */
    public static JIPipeAutoClosePairSet imageJMacro() {
        return new JIPipeAutoClosePairSet(List.of(new Pair('(', ')'), new Pair('[', ']'), new Pair('{', '}'),
                new Pair('"', '"')));
    }

    /**
     * The OpenCL set: brackets only in this round (string literals are rare
     * in kernels; quotes would get in the way of the C-like includes).
     */
    public static JIPipeAutoClosePairSet openCL() {
        return bracketsOnly();
    }

    private static final Map<String, JIPipeAutoClosePairSet> BY_MIME_TYPE = new HashMap<>();

    static {
        BY_MIME_TYPE.put("text/expression", expression());
        BY_MIME_TYPE.put("text/x-jipipe-expression", expression());
        BY_MIME_TYPE.put("text/x-python", python());
        BY_MIME_TYPE.put("text/x-r", python());
        BY_MIME_TYPE.put("text/ijm", imageJMacro());
        BY_MIME_TYPE.put("text/x-opencl-src", openCL());
        BY_MIME_TYPE.put("text/x-groovy", python());
    }

    /**
     * @param mimeType the syntax style
     * @return the pair set for the language; unknown languages get the
     * brackets-only fallback
     */
    public static JIPipeAutoClosePairSet forMimeType(String mimeType) {
        if (mimeType == null) {
            return bracketsOnly();
        }
        return BY_MIME_TYPE.getOrDefault(mimeType, bracketsOnly());
    }
}
