/* Copyright by Zoltán Cseresnyés, Ruman Gerst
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

package org.hkijena.jipipe.desktop.app.chat.ui;

/**
 * Formats the context usage of an ACP session (the agent's
 * {@code usage_update}) for the chat toolbar's indicator: "12.3k / 200k".
 */
public final class JIPipeDesktopChatUsage {

    private JIPipeDesktopChatUsage() {
    }

    /**
     * Formats one usage update.
     *
     * @param used the used tokens, may be null
     * @param size the context window size, may be null or zero (then the used
     *             value renders alone)
     * @return "12.3k / 200k" style text, or an empty string when nothing
     * renders (null or negative used)
     */
    public static String format(Long used, Long size) {
        if (used == null || used <= 0) {
            // No usage reported (or a zero report): the indicator stays empty
            // rather than showing "0".
            return "";
        }
        StringBuilder sb = new StringBuilder(formatTokens(used));
        if (size != null && size > 0) {
            sb.append(" / ").append(formatTokens(size));
        }
        return sb.toString();
    }

    /**
     * Formats one token count: plain below 10,000 (no decimals), "12.3k" up
     * to one million, "1.2M" above.
     */
    private static String formatTokens(long tokens) {
        if (tokens >= 1_000_000) {
            return trimNumber(tokens / 1_000_000.0) + "M";
        }
        if (tokens >= 10_000) {
            return trimNumber(tokens / 1_000.0) + "k";
        }
        return String.valueOf(tokens);
    }

    /**
     * One decimal, trailing ".0" stripped.
     */
    private static String trimNumber(double value) {
        String text = String.format(java.util.Locale.ROOT, "%.1f", value);
        if (text.endsWith(".0")) {
            return text.substring(0, text.length() - 2);
        }
        return text;
    }
}
