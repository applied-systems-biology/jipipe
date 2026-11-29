package org.hkijena.jipipe.api.automation;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.events.CompartmentChangedEvent;
import org.hkijena.jipipe.api.automation.events.NodeRemovedEvent;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.looping.LoopStartNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the compartment removal path of {@link JIPipeAutomationAPI}: the removal raises
 * BOTH events (the project's compartment-removed emitter, which the open workbench
 * subscribes to for the UI refresh, and one automation {@link CompartmentChangedEvent}
 * with the action "removed" on the event bus), removes the compartment and the node
 * inside it, and that a node removal the graph refuses (the node's behavior flags
 * forbid extraction) reports an error instead of a false success with a
 * {@link NodeRemovedEvent}.
 */
public class CompartmentRemovalTest {

    private static final String COMMENT_NODE_ID = "jipipe:comment";
    /** A GraphStructuralFunction member: its canExtract() is false, so graph.removeNode(node, true) refuses it. */
    private static final String LOOP_START_NODE_ID = "loop:start";
    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("compartment-removal-test", "1.0.0", "compartment-removal-test");

    private static boolean registeredCommentNodeHere;
    private static boolean registeredLoopStartNodeHere;

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        // The jipipe-core test JVM loads only the core plugins: the id jipipe:comment
        // is registered by the UtilitiesPlugin of the jipipe-plugin-utils module, which
        // is not on this module's test classpath. Register the node (the class itself
        // lives in jipipe-core) when absent so the compartment test below runs; where
        // the UtilitiesPlugin is loaded, its registration is kept. Since #1403 the
        // comment node is user-extractable (canExtract() == true), so it no longer
        // exercises the removal refusal - the refusal test uses loop:start, whose
        // GraphStructuralFunction keeps canExtract() == false.
        if (!JIPipe.getNodes().hasNodeInfoWithId(COMMENT_NODE_ID)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(COMMENT_NODE_ID, JIPipeCommentNode.class), TEST_DEPENDENCY);
            registeredCommentNodeHere = true;
        }
        if (!JIPipe.getNodes().hasNodeInfoWithId(LOOP_START_NODE_ID)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(LOOP_START_NODE_ID, LoopStartNode.class), TEST_DEPENDENCY);
            registeredLoopStartNodeHere = true;
        }
    }

    @AfterAll
    static void cleanup() {
        if (registeredCommentNodeHere) {
            JIPipe.getNodes().unregister(COMMENT_NODE_ID);
            registeredCommentNodeHere = false;
        }
        if (registeredLoopStartNodeHere) {
            JIPipe.getNodes().unregister(LOOP_START_NODE_ID);
            registeredLoopStartNodeHere = false;
        }
    }

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
    }

    /**
     * Returns the info of any registered node type that can be instantiated and has at
     * least one input and one output slot (a normal algorithm node), or null.
     */
    private static JIPipeNodeInfo findChainableNodeInfo() {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                JIPipeGraphNode instance = info.newInstance();
                if (!instance.getInputSlots().isEmpty() && !instance.getOutputSlots().isEmpty()) {
                    return info;
                }
            } catch (Exception ignored) {
                // Uninstantiable node types are skipped
            }
        }
        return null;
    }

    @Test
    void removalEmitsTheProjectEventAndTheBusEvent() {
        JIPipeNodeInfo info = findChainableNodeInfo();
        assumeTrue(info != null, "no chainable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Removable");
        JIPipeGraphNode node = info.newInstance();
        project.getGraph().insertNode(node, compartment.getProjectCompartmentUUID());
        AutomationContext ctx = createContext(project);
        UUID compartmentId = compartment.getProjectCompartmentUUID();
        String compartmentAlias = project.getCompartmentGraph().getAliasIdOf(compartment);
        String nodeAlias = project.getGraph().getAliasIdOf(node);

        List<JIPipeProject.CompartmentRemovedEvent> uiEvents = new ArrayList<>();
        project.getCompartmentRemovedEventEmitter().subscribeLambda((emitter, event) -> uiEvents.add(event));
        List<CompartmentChangedEvent> busEvents = new ArrayList<>();
        ctx.getEventBus().subscribe(CompartmentChangedEvent.class, busEvents::add);

        JIPipeAutomationAPI.removeCompartment(ctx, compartmentAlias);

        assertEquals(1, uiEvents.size(), "the open workbench is told (UI refresh)");
        assertEquals(1, busEvents.size(), "exactly one bus event for the removal");
        assertEquals("removed", busEvents.get(0).getAction());
        assertEquals(compartmentId.toString(), busEvents.get(0).getCompartmentId());
        assertEquals("Removable", busEvents.get(0).getName());
        assertTrue(project.getCompartments().isEmpty());
        assertNull(project.getGraph().findNode(nodeAlias), "the node inside the compartment is gone");
    }

    /**
     * Pins the removeNode contract: a removal the graph refuses
     * (graph.removeNode(node, true) bails out silently when the node's behavior
     * flags forbid extraction, here the loop-start node's GraphStructuralFunction)
     * must surface as IllegalStateException and must never publish NodeRemovedEvent.
     * (The comment node was the original fixture until #1403 made comment nodes
     * user-extractable.)
     */
    @Test
    void removingANonRemovableNodeReportsAnError() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Non Removable");
        JIPipeGraphNode node = JIPipe.createNode(LOOP_START_NODE_ID);
        project.getGraph().insertNode(node, compartment.getProjectCompartmentUUID());
        AutomationContext ctx = createContext(project);
        String nodeId = project.getGraph().getAliasIdOf(node);

        List<NodeRemovedEvent> busEvents = new ArrayList<>();
        ctx.getEventBus().subscribe(NodeRemovedEvent.class, busEvents::add);

        assertThrows(IllegalStateException.class,
                () -> JIPipeAutomationAPI.removeNode(ctx, nodeId),
                "a refused removal must not be reported as a success");
        assertTrue(busEvents.isEmpty(), "a refused removal must never publish NodeRemovedEvent");
        assertNotNull(project.getGraph().findNode(nodeId), "the refused node must stay in the graph");
    }
}
