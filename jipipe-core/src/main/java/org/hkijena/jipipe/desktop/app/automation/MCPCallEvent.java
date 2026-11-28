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

import org.hkijena.jipipe.api.events.AbstractJIPipeEvent;

/**
 * One MCP operation dispatch attempt, with its full payload: fired by
 * {@link JIPipeDesktopMCPIntegration#CALL_EVENTS} from
 * {@link JIPipeDesktopMCPIntegration#onCall} for EVERY outcome (ok, failed,
 * refused, unauthorized), so consumers (the AI panel's transcript recording)
 * see what the MCP layer actually executed.
 * <p>
 * Emitted from the endpoint's HTTP executor thread; listeners marshal to the
 * event dispatch thread themselves (the same contract as {@link MCPStatusEvent}).
 */
public final class MCPCallEvent extends AbstractJIPipeEvent {

    private final String operationId;
    private final String projectKey;
    private final String outcome;
    private final long durationMs;
    private final long timestamp;
    private final String requestSummary;

    /**
     * @param source         the integration that dispatched the call (never null; the event dies with it)
     * @param operationId    the operation's stable id
     * @param projectKey     the targeted project's window session id, or null
     * @param outcome        the dispatch outcome (the operation log's outcome vocabulary)
     * @param durationMs     the dispatch duration in milliseconds
     * @param timestamp      the wall-clock dispatch end time (epoch millis)
     * @param requestSummary the compact one-line params JSON, or null when the
     *                       request carried no params (the unauthorized path never
     *                       parses the body)
     */
    public MCPCallEvent(JIPipeDesktopMCPIntegration source, String operationId, String projectKey,
                        String outcome, long durationMs, long timestamp, String requestSummary) {
        super(source);
        this.operationId = operationId;
        this.projectKey = projectKey;
        this.outcome = outcome;
        this.durationMs = durationMs;
        this.timestamp = timestamp;
        this.requestSummary = requestSummary;
    }

    public String getOperationId() {
        return operationId;
    }

    public String getProjectKey() {
        return projectKey;
    }

    public String getOutcome() {
        return outcome;
    }

    public long getDurationMs() {
        return durationMs;
    }

    /**
     * The compact one-line summary of the request's params JSON, or null when
     * the request carried no params. The transcript's MCP_CALL row appends it
     * to the outcome line, so an exported transcript records what the agent
     * called with (the ground truth for debugging agent mistakes).
     */
    public String getRequestSummary() {
        return requestSummary;
    }

    public long getTimestamp() {
        return timestamp;
    }
}
