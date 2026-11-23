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

/**
 * Tracks whether the session context changed since it last rode along with a
 * prompt: the context travels as a user-invisible resource link to a context
 * file, and re-attaching the same unchanged file every turn would only spam
 * the prompt with a duplicate link. The first prompt of a session always
 * carries the context; afterwards only a change re-attaches it.
 * <p>
 * Not thread-safe: it lives in the chat UI and is used on the EDT (the send
 * path) and reset on session switches (also EDT).
 */
public final class ChatContextTracker {

    /**
     * The file content (the identity of the context) that rode along with the
     * last prompt, or null when none did yet.
     */
    private String lastAttached;

    /**
     * @param context the current context, may be null
     * @return whether the context must ride along with the next prompt: there
     *         is something to report and it differs from what was last
     *         attached (a null or empty context never attaches)
     */
    public boolean isChanged(AcpChatContext context) {
        String content = contentOf(context);
        return content != null && !content.equals(lastAttached);
    }

    /**
     * Records that the context rode along with the last prompt.
     *
     * @param context the attached context (a null or empty context is ignored)
     */
    public void markAttached(AcpChatContext context) {
        String content = contentOf(context);
        if (content != null) {
            lastAttached = content;
        }
    }

    /**
     * Forgets the last attached context (a session switch): the next prompt
     * of the new session carries the context again.
     */
    public void reset() {
        lastAttached = null;
    }

    private static String contentOf(AcpChatContext context) {
        return context != null ? context.toFileContent() : null;
    }
}
