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

import org.hkijena.jipipe.api.automation.AutomationAskAnswer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the fail-closed contract of the MCP ask flow across the presenter seam: an
 * uninstalled integration denies every presented ask through the installed
 * {@link MCPAskPresenter}, so the waiting endpoint thread never blocks on a dead layer.
 * Also pins the ask origin default ("mcp" for asks that arrive through the two-argument
 * handler).
 */
class JIPipeDesktopMCPIntegrationAskPresenterTest {

    @BeforeAll
    static void ensureJIPipe() {
        // The allow-always sweep records its grant through the automation
        // permission service, which needs the JIPipe instance.
        org.hkijena.jipipe.JIPipe.ensureInstance();
    }

    @Test
    void uninstallDeniesAllPendingAsksThroughThePresenter() throws Exception {
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getOrCreate();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            // The ask blocks (up to the ask bound) until the uninstall denies it.
            Future<AutomationAskAnswer> answered = executor.submit(() -> integration.ask("test_operation", null));

            long deadline = System.currentTimeMillis() + 10_000;
            while (integration.getPendingAsks().isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1, integration.getPendingAsks().size(), "the ask must be presented");
            JIPipeDesktopMCPIntegration.PendingAsk pending = integration.getPendingAsks().get(0);
            assertEquals("test_operation", pending.getOperationId());
            assertNull(pending.getProjectKey());
            assertEquals("mcp", pending.getOrigin(), "the two-argument handler reports the default MCP origin");

            JIPipeDesktopMCPIntegration.uninstall();

            assertFalse(answered.get(10, TimeUnit.SECONDS).isApproved(),
                    "an uninstalled integration must deny its pending asks");
            assertTrue(integration.getPendingAsks().isEmpty(), "the denied ask must leave the presentation");
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * "Allow always (this project)" must resolve EVERY pending ask of the same
     * operation and project, not only the one whose balloon the user clicked:
     * parallel tool calls queue one ask each, and the field repro (2026-11-27)
     * had one click leave nine sibling asks blocking the agent at "Running".
     * The grant must be recorded, so future dispatches skip the ask. Asks of a
     * DIFFERENT operation are untouched.
     */
    @Test
    void allowAlwaysResolvesEverySiblingAskOfTheSameOperationAndRecordsTheGrant() throws Exception {
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getOrCreate();
        ExecutorService executor = Executors.newFixedThreadPool(3);
        try {
            Future<AutomationAskAnswer> first = executor.submit(() -> integration.ask("sweep_test_op", "sweep-test-project"));
            Future<AutomationAskAnswer> second = executor.submit(() -> integration.ask("sweep_test_op", "sweep-test-project"));
            Future<AutomationAskAnswer> otherOp = executor.submit(() -> integration.ask("sweep_other_op", "sweep-test-project"));

            long deadline = System.currentTimeMillis() + 10_000;
            while (integration.getPendingAsks().size() < 3 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(3, integration.getPendingAsks().size(), "all three asks must be presented");
            JIPipeDesktopMCPIntegration.PendingAsk head = integration.getPendingAsks().stream()
                    .filter(ask -> "sweep_test_op".equals(ask.getOperationId()))
                    .findFirst().orElseThrow();

            integration.answerAsk(head, true, true);

            assertTrue(first.get(10, TimeUnit.SECONDS).isApproved(), "the clicked ask resolves allowed");
            assertTrue(second.get(10, TimeUnit.SECONDS).isApproved(),
                    "the sibling ask of the same operation and project resolves allowed (the field repro's stuck agent)");
            // The grant is recorded: a fresh dispatch of the same operation and project
            // no longer asks.
            var service = org.hkijena.jipipe.JIPipe.getAutomation().getPermissionService();
            assertTrue(service.getGrants().stream().anyMatch(grant ->
                            "sweep_test_op".equals(grant.operationId()) && "sweep-test-project".equals(grant.projectKey())),
                    "the allow-always grant must be recorded");
            // The other operation's ask is untouched: resolve its fate without blocking
            // the test on it (it keeps waiting until the uninstall denies it).
            assertTrue(integration.getPendingAsks().stream()
                            .anyMatch(ask -> "sweep_other_op".equals(ask.getOperationId())),
                    "an ask of a different operation must stay pending");
        } finally {
            JIPipeDesktopMCPIntegration.uninstall();
            org.hkijena.jipipe.JIPipe.getAutomation().getPermissionService().revokeGrant(
                    new org.hkijena.jipipe.api.automation.permissions.AutomationPermissionService.AutomationGrant(
                            "sweep_test_op", "sweep-test-project"));
            executor.shutdownNow();
        }
    }
}
