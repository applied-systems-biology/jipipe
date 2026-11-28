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

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the MCP call event contract: every dispatch attempt (any outcome) fires
 * {@link JIPipeDesktopMCPIntegration#CALL_EVENTS} with the full payload, so the
 * AI panel can record the call in the session transcript. The event is the
 * transcript's ground truth for what the MCP layer actually executed.
 */
class JIPipeDesktopMCPCallEventTest {

    private static final BlockingQueue<MCPCallEvent> EVENTS = new LinkedBlockingQueue<>();

    /**
     * The stable listener reference: the subscribe (@BeforeAll) and the
     * unsubscribe (@AfterAll) must use the SAME object (a fresh method
     * reference each call would not match - the same stable-reference rule
     * the production sinks follow).
     */
    private static final MCPCallEventListener LISTENER = EVENTS::add;

    @BeforeAll
    static void init() {
        org.hkijena.jipipe.JIPipe.ensureInstance();
        JIPipeDesktopMCPIntegration.CALL_EVENTS.subscribe(LISTENER);
    }

    @AfterAll
    static void cleanup() {
        // Unsubscribe the strong test listener (symmetry with the BeforeAll
        // subscribe): a listener left on the static emitter would keep
        // appending to EVENTS for the rest of the suite run.
        JIPipeDesktopMCPIntegration.CALL_EVENTS.unsubscribe(LISTENER);
        // Drain leftover events so a later test's listener cannot see them
        EVENTS.clear();
    }

    @Test
    void onCallFiresTheEventWithTheFullPayload() throws InterruptedException {
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getOrCreate();
        long before = System.currentTimeMillis();
        integration.onCall("add_node", "project-key", "ok", 120, "{\"node-type-id\":\"plot-table:plot-histogram\"}");

        MCPCallEvent event = EVENTS.poll(10, TimeUnit.SECONDS);
        assertNotNull(event, "onCall must fire a call event");
        assertEquals("add_node", event.getOperationId());
        assertEquals("project-key", event.getProjectKey());
        assertEquals("ok", event.getOutcome());
        assertEquals(120, event.getDurationMs());
        assertTrue(event.getTimestamp() >= before, "the timestamp must be set");
        assertEquals("{\"node-type-id\":\"plot-table:plot-histogram\"}", event.getRequestSummary(),
                "the event must carry the request summary (the transcript row's payload)");
    }

    @Test
    void refusedOutcomesFireToo() throws InterruptedException {
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getOrCreate();
        integration.onCall("set_parameter", "project-key", "refused", 3, null);

        MCPCallEvent event = EVENTS.poll(10, TimeUnit.SECONDS);
        assertNotNull(event, "a refused dispatch must fire the event as well");
        assertEquals("set_parameter", event.getOperationId());
        assertEquals("refused", event.getOutcome());
        assertNull(event.getRequestSummary(), "a call without a summary carries null");
    }
}
