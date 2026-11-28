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

package org.hkijena.jipipe.desktop.app.automation;

/**
 * Receives {@link MCPCallEvent}s: one call per MCP operation dispatch attempt,
 * every outcome. Fired from the endpoint's HTTP executor thread.
 */
public interface MCPCallEventListener {

    /**
     * Called for one dispatch attempt.
     *
     * @param event the call event
     */
    void onMCPCall(MCPCallEvent event);
}
