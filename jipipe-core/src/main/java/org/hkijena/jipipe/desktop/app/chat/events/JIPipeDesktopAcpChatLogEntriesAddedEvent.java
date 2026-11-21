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

package org.hkijena.jipipe.desktop.app.chat.events;

import org.hkijena.jipipe.api.events.AbstractJIPipeEvent;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;

import java.util.Collection;

/**
 * Fired by {@link JIPipeDesktopAcpChatLog} when entries are added, or when an
 * existing entry is updated in place by a streaming append (same message id
 * merged). When {@link #isCleared()} is true the log was reset (a history
 * load), so the UI must clear its rendered rows before applying the
 * (empty) entries list.
 */
public class JIPipeDesktopAcpChatLogEntriesAddedEvent extends AbstractJIPipeEvent {
    private final Collection<JIPipeDesktopAcpChatLogEntry> entries;
    private final boolean cleared;

    public JIPipeDesktopAcpChatLogEntriesAddedEvent(JIPipeDesktopAcpChatLog log,
                                                    Collection<JIPipeDesktopAcpChatLogEntry> entries,
                                                    boolean cleared) {
        super(log);
        this.entries = entries;
        this.cleared = cleared;
    }

    public JIPipeDesktopAcpChatLog getLog() {
        return (JIPipeDesktopAcpChatLog) getSource();
    }

    /**
     * @return the entries that were added or updated (empty when the log was
     *         cleared)
     */
    public Collection<JIPipeDesktopAcpChatLogEntry> getEntries() {
        return entries;
    }

    /**
     * @return whether the log was reset and its rendered rows should be
     *         cleared before the entries are applied
     */
    public boolean isCleared() {
        return cleared;
    }
}
