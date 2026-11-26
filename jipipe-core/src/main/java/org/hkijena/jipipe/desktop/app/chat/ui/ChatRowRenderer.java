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

package org.hkijena.jipipe.desktop.app.chat.ui;

import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;

import javax.swing.JComponent;

/**
 * Renders one chat transcript entry into a row component.
 * <p>
 * The chat log UI is a dumb host: it looks up the renderer of an entry's
 * type through {@link ChatRowRenderers} and delegates all per-type row
 * content to it. Each {@link JIPipeDesktopAcpEntryType} has exactly one
 * rendering path.
 * <p>
 * Renderers are stateless services; all per-row state (expand flags,
 * start-time stamps, ...) lives in the row component. One renderer
 * instance serves many rows, so a renderer must not cache row-specific
 * fields.
 * <p>
 * A row carries a <b>live</b> flag for its lifetime: {@code live} is true
 * when the entry entered the log through the live streaming path of the
 * current session, and false when it was restored from persisted history.
 * Live rows may display state that only the live path knows (a running
 * clock, a measured duration between a tool call and its terminal update);
 * restored rows render the same content without such measured state.
 * The flag is forwarded to {@link #update(JComponent, JIPipeDesktopAcpChatLogEntry, boolean)}
 * so a row is re-rendered against the right state. WHICH flag an update
 * carries depends on the path: a streaming MERGE update carries the flag the
 * ROW was rendered with (the row's origin, not the update's, so a history
 * row merged into later stays a history row), while a routed tool-call
 * update carries the flag the UPDATE was delivered with. Either way, a
 * duration is gated by the row's OWN live-start stamp, so a row that never
 * saw the pending state live shows no duration regardless of the flag.
 */
public interface ChatRowRenderer {

    /**
     * Renders a new row for the entry.
     *
     * @param entry the chat log entry to render, never null
     * @param live  whether the entry entered the log through the live
     *              streaming path (true) or was restored from history
     *              (false); see the class Javadoc for what rows may show
     *              live-only state
     * @return the row component, never null. The component's preferred
     *         size must come from measured content, never assumed text
     *         sizes
     */
    JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live);

    /**
     * Updates an already rendered row in place with new content of the same
     * entry: the streaming-merge path calls this on the last row of a
     * streamed message instead of rendering a new row.
     * <p>
     * The default does nothing, so renderers whose entries never update in
     * place (a tool call update, a completed message) need not implement
     * it. A renderer that implements this method must re-derive the row's
     * content from the entry's CURRENT state, never append to a stale one,
     * because the host may skip intermediate updates (coalesced batches).
     *
     * @param row   the component this renderer created with
     *              {@link #render(JIPipeDesktopAcpChatLogEntry, boolean)}
     * @param entry the entry's current state, never null
     * @param live  whether the entry entered the log through the live
     *              streaming path (true) or was restored from history
     *              (false); see the class Javadoc
     */
    default void update(JComponent row, JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        // No-op by default: renderers whose entries never update in place rely on this.
    }
}
