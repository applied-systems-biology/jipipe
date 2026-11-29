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

package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJob;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.InstrumentationJobStatus;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The desktop run-parity contract of the run operations, pinned from the
 * blob-analysis agent session: the desktop refuses to run an invalid
 * pipeline (the run manager validates first and populates the errors panel),
 * while an MCP run executed it and failed at runtime with an opaque wrapped
 * exception. run_node must refuse invalid targets the same way (the job
 * fails with the report content, no run is enqueued), and a valid target
 * must still run.
 */
class ExecutionOperationsTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    private static final String INVALID_NODE_ID = "test-execution-invalid-node";
    private static final String VALID_NODE_ID = "test-execution-valid-node";

    /**
     * A node that always reports a validation error (the static problem the
     * desktop gate catches before any run).
     */
    @AddJIPipeInputSlot(value = JIPipeData.class, name = "Input", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Output", create = true)
    public static class InvalidNode extends JIPipeSimpleIteratingAlgorithm {

        public InvalidNode(JIPipeNodeInfo info) {
            super(info);
        }

        public InvalidNode(InvalidNode other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            iterationStep.addOutputData(getFirstOutputSlot(), iterationStep.getInputData(getFirstInputSlot(), JIPipeData.class, progressInfo), progressInfo);
        }

        @Override
        public void reportValidity(JIPipeValidationReportContext reportContext, JIPipeValidationReportSettings reportSettings,
                                   JIPipeValidationReport report, JIPipeProgressInfo progressInfo) {
            super.reportValidity(reportContext, reportSettings, report, progressInfo);
            reportContext.error()
                    .title("Test validation failure")
                    .explanation("This node is invalid by test design.")
                    .report(report);
        }
    }

    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Output", create = true)
    public static class SourceNode extends JIPipeSimpleIteratingAlgorithm {

        public SourceNode(JIPipeNodeInfo info) {
            super(info);
        }

        public SourceNode(SourceNode other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            // A source without input data has no iteration steps: it produces nothing,
            // which is fine for the run-lifecycle contract under test
        }
    }

    @AddJIPipeInputSlot(value = JIPipeData.class, name = "Input", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Output", create = true)
    public static class ValidNode extends JIPipeSimpleIteratingAlgorithm {

        public ValidNode(JIPipeNodeInfo info) {
            super(info);
        }

        public ValidNode(ValidNode other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            iterationStep.addOutputData(getFirstOutputSlot(), iterationStep.getInputData(getFirstInputSlot(), JIPipeData.class, progressInfo), progressInfo);
        }
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        registerIfAbsent(INVALID_NODE_ID, InvalidNode.class);
        registerIfAbsent(VALID_NODE_ID, ValidNode.class);
        registerIfAbsent("test-execution-source-node", SourceNode.class);
    }

    private static void registerIfAbsent(String id, Class<? extends JIPipeSimpleIteratingAlgorithm> nodeClass) {
        if (!JIPipe.getNodes().hasNodeInfoWithId(id)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(id, nodeClass),
                    new org.hkijena.jipipe.JIPipeMutableDependency("execution-operations-test", "1.0.0",
                            "execution-operations-test"));
        }
    }

    /**
     * A project whose target node has a connected input (JIPipe's standard
     * validation errors on an input slot with no incoming connection - the
     * same refusal the desktop shows, so the test targets mirror a
     * build-ready pipeline).
     */
    private static JIPipeGraphNode addWiredTarget(JIPipeProject project, String nodeTypeId) {
        JIPipeGraphNode source = JIPipe.createNode("test-execution-source-node");
        JIPipeGraphNode target = JIPipe.createNode(nodeTypeId);
        project.getGraph().insertNode(source, null);
        project.getGraph().insertNode(target, null);
        project.getGraph().connect(source.getFirstOutputSlot(), target.getFirstInputSlot());
        return target;
    }

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus,
                new InstrumentationJobManager(eventBus, "test"));
    }

    @Test
    void runNodeRefusesAnInvalidTargetWithTheValidationReport() throws Exception {
        JIPipeProject project = new JIPipeProject();
        JIPipeGraphNode node = addWiredTarget(project, INVALID_NODE_ID);
        AutomationContext ctx = createContext(project);

        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", project.getGraph().getAliasIdOf(node));
        JsonNode result = new ExecutionOperations.RunNode().execute(ctx, params);

        assertTrue(result.has("job-id"), "the response carries the job id: " + result);
        InstrumentationJob job = ctx.getJobManager().getJob(result.get("job-id").asText());
        assertEquals(InstrumentationJobStatus.FAILED, job.getStatus(),
                "the desktop-parity gate refuses the run: the job fails instead of enqueueing");
        assertTrue(job.getError().contains("Test validation failure"),
                "the refusal carries the report entry title: " + job.getError());
    }

    @Test
    void runNodeStillRunsAValidTarget() throws Exception {
        JIPipeProject project = new JIPipeProject();
        JIPipeGraphNode node = addWiredTarget(project, VALID_NODE_ID);
        AutomationContext ctx = createContext(project);

        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", project.getGraph().getAliasIdOf(node));
        JsonNode result = new ExecutionOperations.RunNode().execute(ctx, params);

        InstrumentationJob job = ctx.getJobManager().getJob(result.get("job-id").asText());
        // The gate must not refuse valid runs: wait for the (trivial) run to
        // reach a terminal state and require completion
        long deadline = System.currentTimeMillis() + 30_000;
        while (job.getStatus() == InstrumentationJobStatus.PENDING
                || job.getStatus() == InstrumentationJobStatus.RUNNING) {
            if (System.currentTimeMillis() > deadline) {
                break;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertNotEquals(InstrumentationJobStatus.FAILED, job.getStatus(),
                "the gate must not refuse a valid run: " + job.getError());
        assertEquals(InstrumentationJobStatus.COMPLETED, job.getStatus(),
                "a valid target runs to completion: " + job.getError());
    }
}
