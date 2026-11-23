package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.api.automation.AsyncAutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.AutomationRunQueue;
import org.hkijena.jipipe.api.automation.InstrumentationJob;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRun;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRunSettings;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Built-in cache update operations.
 * <p>
 * The cache run itself is not reimplemented here: the production trigger delegates to
 * {@link JIPipeDesktopQuickRun}, the same service that the desktop cache actions
 * ("Update cache", "Cache intermediate results", "Update cache only predecessors")
 * enqueue on the shared run queue. The delegation sits behind the {@link CacheTrigger}
 * interface so the operation can be tested without executing a pipeline.
 */
public class CacheOperations {

    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * Delegation seam between the update_cache operation and the cache services that the
     * desktop cache actions invoke. Implementations must not cache data themselves: the
     * production trigger hands the resolved targets to {@link JIPipeDesktopQuickRun} and
     * registers the job with the run lifecycle. The trigger owns the job completion: the
     * job must be completed or failed when the delegated work finishes (immediately for
     * synchronous implementations), never by the operation itself.
     */
    interface CacheTrigger {
        void run(JIPipeProject project, List<JIPipeGraphNode> targets, String mode, InstrumentationJob job);
    }

    /**
     * Maps an update_cache mode to the QuickRun settings, mirroring the settings blocks of the
     * desktop cache context actions: full = UpdateCacheNodeUIContextAction, intermediate =
     * UpdateCacheShowIntermediateNodeUIContextAction, predecessors =
     * UpdateCacheOnlyPredecessorsNodeUIContextAction (package
     * org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running). All three set
     * saveToDisk=false and storeToCache=true; the mode decides storeIntermediateResults and
     * excludeSelected.
     */
    static JIPipeDesktopQuickRunSettings quickRunSettings(JIPipeProject project, String mode) {
        JIPipeDesktopQuickRunSettings settings = new JIPipeDesktopQuickRunSettings(project);
        settings.setSaveToDisk(false);
        settings.setStoreToCache(true);
        settings.setStoreIntermediateResults("intermediate".equals(mode));
        settings.setExcludeSelected("predecessors".equals(mode));
        return settings;
    }

    /**
     * Production trigger: configures {@link JIPipeDesktopQuickRunSettings} exactly like
     * the desktop cache context actions and enqueues the run on the shared run queue.
     * The modes map as: full = cache the targets, intermediate = also store intermediate
     * results, predecessors = run only the dependencies of the targets.
     * <p>
     * The job reflects the QuickRun lifecycle: PENDING while the run is queued, RUNNING
     * once the executor starts it, and COMPLETED or FAILED (with the run error) when the
     * run finishes. {@code cancel_job} cancels the QuickRun on the shared queue (the
     * executor cancels queued and running runs).
     */
    static void runCacheServices(JIPipeProject project, List<JIPipeGraphNode> targets, String mode, InstrumentationJob job) {
        JIPipeDesktopQuickRunSettings settings = quickRunSettings(project, mode);
        JIPipeDesktopQuickRun run = new JIPipeDesktopQuickRun(project, targets, settings);
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);
        executor.enqueue(run);
    }

    public static class UpdateCache implements AsyncAutomationOperation {
        private final CacheTrigger trigger;

        /**
         * Production constructor: delegates to the desktop cache services.
         */
        public UpdateCache() {
            this(CacheOperations::runCacheServices);
        }

        /**
         * Test seam: delegates to the given trigger instead of the cache services.
         */
        UpdateCache(CacheTrigger trigger) {
            this.trigger = trigger;
        }

        @Override
        public String getId() {
            return "update_cache";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Update the cache by running the pipeline for a node, a compartment, or the whole project";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .enumeration("scope", "What to run: a single node, all runnable nodes of a compartment, or the whole pipeline", "node", "compartment", "pipeline").required()
                .enumeration("mode", "Cache mode: full caches the targets, intermediate also stores intermediate results, predecessors runs only the dependencies of the targets", "full", "intermediate", "predecessors").required()
                .string("compartment", "Compartment that contains the target(s) (UUID, alias, or name); required when scope is node or compartment")
                .string("node", "The node id as used by query_graph (alias id or UUID); required when scope is node, and the node must be runnable")
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Execute;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            try {
                InstrumentationJob job = executeAsync(ctx, params);
                // Plan-pinned envelope: {"job-id": ...} is the key get_job_status and cancel_job consume
                return mapper.createObjectNode().put("job-id", job.getId());
            } catch (IllegalArgumentException e) {
                return mapper.createObjectNode().put("error", e.getMessage());
            }
        }

        @Override
        public InstrumentationJob executeAsync(AutomationContext ctx, JsonNode params) {
            String scope = params.get("scope").asText();
            String mode = params.get("mode").asText();
            List<JIPipeGraphNode> targets = resolveTargets(ctx, params, scope);
            InstrumentationJob job = ctx.getJobManager().createJob("update_cache",
                    "Update cache (" + mode + ")", ctx.getProgressInfo());
            Thread thread = new Thread(() -> {
                try {
                    // The trigger registers the job with the delegated cache run: the job
                    // completes or fails when the run finishes, not when the trigger returns.
                    trigger.run(ctx.getProject(), targets, mode, job);
                } catch (Exception e) {
                    job.fail(e.getMessage());
                }
            }, "automation-update-cache-" + job.getId());
            thread.setDaemon(true);
            thread.start();
            return job;
        }

        /**
         * Resolves the cache targets from the scope. Conditional requirements that the
         * schema cannot express (compartment/node depending on the scope) are enforced here.
         */
        private List<JIPipeGraphNode> resolveTargets(AutomationContext ctx, JsonNode params, String scope) {
            JIPipeProject project = ctx.getProject();
            if (project == null) {
                throw new IllegalArgumentException("No project loaded");
            }
            switch (scope) {
                case "node": {
                    String compartment = textOrNull(params, "compartment");
                    if (compartment == null) {
                        throw new IllegalArgumentException("compartment is required when scope is 'node'");
                    }
                    String node = textOrNull(params, "node");
                    if (node == null) {
                        throw new IllegalArgumentException("node is required when scope is 'node'");
                    }
                    var resolved = AutomationOperationUtils.findCompartment(project, compartment);
                    if (resolved == null) {
                        throw new IllegalArgumentException("Compartment not found: " + compartment);
                    }
                    JIPipeGraphNode target = ctx.getGraph().findNode(node);
                    if (target == null) {
                        throw new IllegalArgumentException("Node not found: " + node);
                    }
                    if (target.getInfo() == null || !target.getInfo().isRunnable()) {
                        throw new IllegalArgumentException("Node is not runnable: " + node);
                    }
                    UUID nodeCompartment = ctx.getGraph().getCompartmentUUIDOf(target);
                    if (!Objects.equals(nodeCompartment, resolved.getProjectCompartmentUUID())) {
                        throw new IllegalArgumentException(
                                "Node '" + node + "' is not in compartment '" + compartment + "'");
                    }
                    return List.of(target);
                }
                case "compartment": {
                    String compartment = textOrNull(params, "compartment");
                    if (compartment == null) {
                        throw new IllegalArgumentException("compartment is required when scope is 'compartment'");
                    }
                    var resolved = AutomationOperationUtils.findCompartment(project, compartment);
                    if (resolved == null) {
                        throw new IllegalArgumentException("Compartment not found: " + compartment);
                    }
                    List<JIPipeGraphNode> targets = ctx.getGraph()
                            .getNodesWithinCompartment(resolved.getProjectCompartmentUUID()).stream()
                            .filter(n -> n.getInfo() != null && n.getInfo().isRunnable())
                            .collect(Collectors.toList());
                    if (targets.isEmpty()) {
                        throw new IllegalArgumentException("No runnable nodes in compartment: " + compartment);
                    }
                    return targets;
                }
                default: {
                    // 'pipeline': the schema enum restricts the scope to the handled values
                    List<JIPipeGraphNode> targets = ctx.getGraph().getGraphNodes().stream()
                            .filter(n -> n.getInfo() != null && n.getInfo().isRunnable())
                            .collect(Collectors.toList());
                    if (targets.isEmpty()) {
                        throw new IllegalArgumentException("No runnable nodes in project");
                    }
                    return targets;
                }
            }
        }

        private static String textOrNull(JsonNode params, String field) {
            return params.has(field) && !params.get(field).isNull() ? params.get(field).asText() : null;
        }
    }
}
