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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The sent-input history (the shell's Up/Down): recording, stepping with a
 * preserved draft, and the bounds.
 */
class ChatInputHistoryTest {

    @Test
    void recordsSentInputsAndStepsBackThroughThem() {
        ChatInputHistory history = new ChatInputHistory(100);
        history.record("first");
        history.record("second");
        history.record("third");

        assertEquals("third", history.previous(""), "the first Up shows the newest entry");
        assertEquals("second", history.previous("third"), "the second Up shows the middle entry");
        assertEquals("first", history.previous("second"), "the third Up shows the oldest entry");
        assertNull(history.previous("first"), "the oldest entry is the bound");
    }

    @Test
    void stepsForwardAndRestoresTheDraft() {
        ChatInputHistory history = new ChatInputHistory(100);
        history.record("first");
        history.record("second");

        assertEquals("second", history.previous("draft text"));
        assertEquals("first", history.previous("second"));
        assertEquals("second", history.next("first"));
        assertEquals("draft text", history.next("second"),
                "past the newest entry the saved draft is restored");
        assertNull(history.next("draft text"), "the draft is the forward bound");
    }

    @Test
    void doesNotRecordConsecutiveDuplicates() {
        ChatInputHistory history = new ChatInputHistory(100);
        history.record("same");
        history.record("same");
        history.record("same");

        assertEquals("same", history.previous(""));
        assertNull(history.previous("same"), "only one entry was recorded");
        assertEquals(1, history.getEntries().size());
    }

    @Test
    void blankInputsAreNotRecorded() {
        ChatInputHistory history = new ChatInputHistory(100);
        history.record("   ");
        history.record(null);

        assertTrue(history.getEntries().isEmpty());
        assertNull(history.previous(""));
    }

    @Test
    void dropsOldestEntriesBeyondTheLimit() {
        ChatInputHistory history = new ChatInputHistory(2);
        history.record("one");
        history.record("two");
        history.record("three");

        assertEquals(2, history.getEntries().size());
        assertEquals("three", history.previous(""));
        assertEquals("two", history.previous("three"));
        assertNull(history.previous("two"), "'one' was dropped when the limit was exceeded");
    }

    @Test
    void navigationResetReturnsToTheDraft() {
        ChatInputHistory history = new ChatInputHistory(100);
        history.record("first");
        history.record("second");
        history.previous("");

        history.resetNavigation();
        assertNull(history.next(""), "after the reset the position is the draft");
        assertEquals("second", history.previous(""), "the next Up starts at the newest entry");
    }

    @Test
    void rejectsALimitBelowOne() {
        assertThrows(IllegalArgumentException.class, () -> new ChatInputHistory(0));
    }
}
