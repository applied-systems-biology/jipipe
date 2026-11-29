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

package org.hkijena.jipipe.desktop.app.chat.api;

import java.util.ArrayList;
import java.util.List;

/**
 * The sent-input history of the AI chat (the shell's Up/Down feature): steps
 * back and forth through the prompts the user sent, keeping the in-progress
 * draft when the navigation started. Pure state, no Swing: the chat input
 * feeds {@link #record} after every send and maps {@link #previous}/{@link
 * #next} to the Up/Down keys.
 * <p>
 * Navigation model: an index over the recorded entries, one past the last
 * entry meaning "the draft". {@link #previous} saves the current text into
 * the draft on the first step back; {@link #next} walks forward and restores
 * the draft when the index moves past the newest entry. A step that cannot
 * move (already at the oldest entry, or already at the draft) returns null
 * and leaves the state untouched, so the caller keeps its text.
 */
public final class ChatInputHistory {

    /** The newest entries last; bounded so a long session cannot grow it. */
    private final List<String> entries = new ArrayList<>();

    /** The history size bound: older entries are dropped from the front. */
    private final int limit;

    /**
     * The navigation position: an index into the entries, or {@code
     * entries.size()} (the position after the last entry) meaning the draft.
     */
    private int index;

    /** The in-progress text saved when the first step back was taken. */
    private String draft = "";

    /**
     * Creates the history.
     *
     * @param limit the maximum number of kept entries (older ones are
     *              dropped from the front; must be at least 1)
     */
    public ChatInputHistory(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("History limit must be at least 1");
        }
        this.limit = limit;
    }

    /**
     * Records a sent input as the newest entry (the shell behavior: a text
     * identical to the previous entry is not recorded twice). Resets the
     * navigation to the draft position and clears the draft.
     *
     * @param text the sent text (blank texts are not recorded)
     */
    public void record(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (!entries.isEmpty() && entries.get(entries.size() - 1).equals(text)) {
            index = entries.size();
            draft = "";
            return;
        }
        entries.add(text);
        while (entries.size() > limit) {
            entries.remove(0);
        }
        index = entries.size();
        draft = "";
    }

    /**
     * Resets the navigation to the draft position (after a send or a clear:
     * the next Up starts from the newest entry). The draft is discarded.
     */
    public void resetNavigation() {
        index = entries.size();
        draft = "";
    }

    /**
     * Steps back one entry.
     *
     * @param current the text currently in the input (saved as the draft on
     *                the first step back)
     * @return the text to show, or null when already at the oldest entry
     */
    public String previous(String current) {
        if (index == entries.size()) {
            draft = current == null ? "" : current;
        }
        if (index == 0) {
            return null; // already at the oldest entry
        }
        index--;
        return entries.get(index);
    }

    /**
     * Steps forward one entry; past the newest entry the draft is restored.
     *
     * @param current the text currently in the input (ignored, kept for
     *                symmetry with {@link #previous})
     * @return the text to show, or null when already at the draft
     */
    public String next(String current) {
        if (index >= entries.size()) {
            return null; // already at the draft
        }
        index++;
        return index == entries.size() ? draft : entries.get(index);
    }

    /**
     * @return the recorded entries, oldest first (a copy)
     */
    public List<String> getEntries() {
        return List.copyOf(entries);
    }
}
