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

import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The context attachment contract: the first prompt of a session carries the
 * context, unchanged turns do not, a change re-attaches, and a session reset
 * starts over.
 */
class ChatContextTrackerTest {

    private static AcpChatContext context(String project, String location, String selection) {
        return new AcpChatContext(project, location, selection, null);
    }

    @Test
    void firstPromptCarriesTheContextThenUnchangedTurnsDoNot() {
        ChatContextTracker tracker = new ChatContextTracker();
        AcpChatContext context = context("demo.jip", "Compartments editor", null);

        assertTrue(tracker.isChanged(context));
        tracker.markAttached(context);
        assertFalse(tracker.isChanged(context), "unchanged context does not re-attach");
        assertFalse(tracker.isChanged(context("demo.jip", "Compartments editor", null)),
                "an equal context does not re-attach");
    }

    @Test
    void changedContextReAttaches() {
        ChatContextTracker tracker = new ChatContextTracker();
        tracker.markAttached(context("demo.jip", "Compartments editor", null));
        assertTrue(tracker.isChanged(context("demo.jip", "Compartments editor", "2 Nodes")),
                "a new selection is a change");
        tracker.markAttached(context("demo.jip", "Compartments editor", "2 Nodes"));
        assertFalse(tracker.isChanged(context("demo.jip", "Compartments editor", "2 Nodes")));
    }

    @Test
    void emptyContextNeverAttachesAndDoesNotClobberTheTracker() {
        ChatContextTracker tracker = new ChatContextTracker();
        assertFalse(tracker.isChanged(null), "a null context never attaches");
        assertFalse(tracker.isChanged(context(null, null, null)), "an empty context never attaches");

        tracker.markAttached(context("demo.jip", null, null));
        assertFalse(tracker.isChanged(null));
        assertFalse(tracker.isChanged(context(null, null, null)));

        // The empty turns did not overwrite the attached context: the next
        // real change is still detected, and the unchanged context still
        // does not re-attach.
        assertFalse(tracker.isChanged(context("demo.jip", null, null)));
        assertTrue(tracker.isChanged(context("demo.jip", "Compartments editor", null)));
    }

    @Test
    void sessionResetStartsOver() {
        ChatContextTracker tracker = new ChatContextTracker();
        tracker.markAttached(context("demo.jip", null, null));
        assertFalse(tracker.isChanged(context("demo.jip", null, null)));
        tracker.reset();
        assertTrue(tracker.isChanged(context("demo.jip", null, null)),
                "a new session has not seen the context yet");
    }

    @Test
    void selectionAttachmentDoesNotBleedIntoTheIdentity() {
        // The context's identity is its file content (project, location,
        // selection text); the "Current selection" attachable item is not
        // part of it.
        ChatContextTracker tracker = new ChatContextTracker();
        AcpAttachment selectionAttachment = AcpAttachment.of(AcpAttachment.Kind.Selection,
                "2 Nodes", null, "Threshold\nSplit channels");
        AcpChatContext withAttachment = new AcpChatContext("demo.jip", null, "2 Nodes", selectionAttachment);
        AcpChatContext withoutAttachment = new AcpChatContext("demo.jip", null, "2 Nodes", null);
        assertTrue(tracker.isChanged(withAttachment));
        tracker.markAttached(withAttachment);
        assertFalse(tracker.isChanged(withoutAttachment),
                "same file content, different selectionAttachment: no re-attach");
    }
}
