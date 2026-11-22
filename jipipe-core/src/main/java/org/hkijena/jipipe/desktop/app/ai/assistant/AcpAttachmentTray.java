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

package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.hkijena.jipipe.api.acp.AcpAttachment;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The pending attachments of one project's AI chats. Lives on the project
 * workbench (there is one tray per project window), so ANY UI can attach:
 * the chat's own attach menu, drag & drop, and the "Attach to AI chat"
 * entry points in other panels (results, logs, errors). Every open AI panel
 * observes the tray and renders its contents as chips; sending a prompt
 * consumes the tray.
 * <p>
 * All methods must be called on the EDT.
 */
public class AcpAttachmentTray {

    private final List<AcpAttachment> attachments = new ArrayList<>();
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    /**
     * Adds an attachment (a no-op when the same attachment is already in the
     * tray) and notifies the observers.
     *
     * @param attachment the attachment (never null)
     */
    public void add(AcpAttachment attachment) {
        if (attachment == null || attachments.contains(attachment)) {
            return;
        }
        attachments.add(attachment);
        fireChanged();
    }

    /**
     * Removes an attachment and notifies the observers.
     *
     * @param attachment the attachment
     */
    public void remove(AcpAttachment attachment) {
        if (attachments.remove(attachment)) {
            fireChanged();
        }
    }

    /**
     * Consumes all attachments (the prompt was sent) and notifies the
     * observers.
     *
     * @return the consumed attachments, in tray order
     */
    public List<AcpAttachment> consumeAll() {
        if (attachments.isEmpty()) {
            return List.of();
        }
        List<AcpAttachment> consumed = new ArrayList<>(attachments);
        attachments.clear();
        fireChanged();
        return consumed;
    }

    /**
     * @return a copy of the current attachments, in tray order
     */
    public List<AcpAttachment> getAttachments() {
        return new ArrayList<>(attachments);
    }

    /**
     * @return whether the tray is empty
     */
    public boolean isEmpty() {
        return attachments.isEmpty();
    }

    /**
     * Subscribes an observer (called after every change).
     *
     * @param listener the observer
     */
    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    /**
     * Unsubscribes an observer.
     *
     * @param listener the observer
     */
    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void fireChanged() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
