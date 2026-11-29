package org.hkijena.jipipe.api.automation;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.ConfigureJIPipeNode;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.events.ConnectionChangedEvent;
import org.hkijena.jipipe.api.compartments.algorithms.IOInterfaceAlgorithm;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartmentOutput;
import org.hkijena.jipipe.api.compartments.datatypes.JIPipeCompartmentOutputData;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeDefaultMutableSlotConfiguration;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.taxonomy.functions.graph.GraphDebugFunction;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the compartment disconnect path of {@link JIPipeAutomationAPI}: the dedicated
 * operation severs the compartment graph edge, the project's own
 * {@code updateCompartmentVisibility()} runs the boundary cascade (the invalidated
 * main-graph edges are force-disconnected, an IO interface is inserted where the
 * boundary fed the target compartment), one {@link ConnectionChangedEvent} with the
 * action {@code "removed"} is published, and both graph-changed events fire. The
 * generic connection-removal operation refuses live boundary edges (the agent is
 * routed to {@code graph.disconnect_compartment}) while plain IO interface edges stay
 * editable.
 */
public class CompartmentDisconnectTest {

    private static final String IO_INTERFACE_NODE_ID = "io-interface";
    private static final String TARGET_NODE_ID = "compartment-disconnect-test:target";
    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("compartment-disconnect-test", "1.0.0", "compartment-disconnect-test");

    private static boolean registeredIOInterfaceHere;
    private static boolean registeredTargetNodeHere;

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        // The jipipe-core test JVM loads only the core plugins: the id io-interface is
        // registered by the UtilitiesPlugin of the jipipe-plugin-utils module, which is
        // not on this module's test classpath. The boundary cascade inserts an
        // IOInterfaceAlgorithm through JIPipe.createNode, so the type must be registered
        // here when absent; where the UtilitiesPlugin is loaded, its registration is kept.
        if (!JIPipe.getNodes().hasNodeInfoWithId(IO_INTERFACE_NODE_ID)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(IO_INTERFACE_NODE_ID, IOInterfaceAlgorithm.class), TEST_DEPENDENCY);
            registeredIOInterfaceHere = true;
        }
        // The boundary target inside compartment B is a test-only type (same wall as the
        // parameter introspection tests): it extends the comment node so the fixture
        // inherits valid node plumbing (no workload, no validation issues) and declares
        // one input and one output slot itself (slot annotations are not inherited), so
        // the boundary can feed it and the tests can wire and sever that edge.
        if (!JIPipe.getNodes().hasNodeInfoWithId(TARGET_NODE_ID)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(TARGET_NODE_ID, BoundaryTargetNode.class), TEST_DEPENDENCY);
            registeredTargetNodeHere = true;
        }
    }

    @AfterAll
    static void cleanup() {
        if (registeredIOInterfaceHere) {
            JIPipe.getNodes().unregister(IO_INTERFACE_NODE_ID);
            registeredIOInterfaceHere = false;
        }
        if (registeredTargetNodeHere) {
            JIPipe.getNodes().unregister(TARGET_NODE_ID);
            registeredTargetNodeHere = false;
        }
    }

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
    }

    private record Fixture(JIPipeProject project,
                           JIPipeProjectCompartment compartmentA,
                           JIPipeProjectCompartment compartmentB,
                           JIPipeProjectCompartmentOutput boundary,
                           JIPipeGraphNode target) {
    }

    /**
     * Builds a project where compartment A (one output slot "Out") feeds compartment B
     * through the boundary node: the main-graph edge from the boundary output into the
     * target node in B, plus the compartment graph edge, mirroring the wiring the graph
     * editors produce.
     */
    private static Fixture buildWiredFixture() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");

        // The compartment output slot: adding it also inserts the boundary node into the
        // main graph (JIPipeProject.updateCompartmentOutputs runs on the slot change)
        var slotConfiguration = (JIPipeDefaultMutableSlotConfiguration) compartmentA.getSlotConfiguration();
        slotConfiguration.addOutputSlot("Out", "Test output", JIPipeCompartmentOutputData.class, true);
        JIPipeProjectCompartmentOutput boundary = compartmentA.getOutputNode("Out");
        assertNotNull(boundary, "the compartment output slot creates the boundary node");

        // The boundary node ships without slots (they arrive with the saved project or a
        // group export): give it the 1:1 IO interface slot pair the cascade transfers
        var boundarySlots = (JIPipeDefaultMutableSlotConfiguration) boundary.getSlotConfiguration();
        boundarySlots.addOutputSlot("Data", "Test boundary", JIPipeData.class, true);

        JIPipeGraphNode target = JIPipe.createNode(TARGET_NODE_ID);
        project.getGraph().insertNode(target, compartmentB.getProjectCompartmentUUID());
        project.getGraph().connect(boundary.getOutputSlot("Data"), target.getInputSlot("In"));
        project.connectCompartments(compartmentA, compartmentB);
        return new Fixture(project, compartmentA, compartmentB, boundary, target);
    }

    @Test
    void disconnectRunsTheCompartmentCascadeAndEmitsEvents() {
        Fixture fixture = buildWiredFixture();
        JIPipeProject project = fixture.project();
        JIPipeGraph graph = project.getGraph();
        AutomationContext ctx = createContext(project);
        UUID compartmentBUuid = fixture.compartmentB().getProjectCompartmentUUID();

        List<ConnectionChangedEvent> busEvents = new ArrayList<>();
        ctx.getEventBus().subscribe(ConnectionChangedEvent.class, busEvents::add);

        JIPipeAutomationAPI.disconnectCompartment(ctx,
                project.getCompartmentGraph().getAliasIdOf(fixture.compartmentA()),
                project.getCompartmentGraph().getAliasIdOf(fixture.compartmentB()),
                "Out");

        // cascade: the boundary node's main-graph edges into B are gone
        assertTrue(graph.getOutputOutgoingTargetSlots(fixture.boundary().getOutputSlot("Data")).isEmpty(),
                "the invalidated main-graph edges are force-disconnected");
        // transfer: an IOInterfaceAlgorithm now sits at the boundary in B and feeds the target
        JIPipeGraphNode ioInterface = graph.getGraphNodes().stream()
                .filter(node -> node instanceof IOInterfaceAlgorithm
                        && !(node instanceof JIPipeProjectCompartmentOutput)
                        && Objects.equals(node.getCompartmentUUIDInParentGraph(), compartmentBUuid))
                .findFirst().orElse(null);
        assertNotNull(ioInterface, "an IOInterfaceAlgorithm sits at the boundary in B");
        assertTrue(graph.getInputIncomingSourceSlots(fixture.target().getInputSlot("In"))
                        .contains(ioInterface.getOutputSlot("Data")),
                "the transferred IO interface feeds the former boundary target");
        // the compartment graph edge itself is severed
        assertTrue(project.getCompartmentGraph()
                        .getOutputOutgoingTargetSlots(fixture.compartmentA().getFirstOutputSlot()).isEmpty(),
                "the compartment graph edge is gone");
        // bus: one ConnectionChangedEvent with action "removed" for the severed compartment connection
        assertEquals(1, busEvents.size(), "exactly one bus event for the severed compartment connection");
        assertEquals("removed", busEvents.get(0).getAction());
        assertEquals(fixture.compartmentA().getProjectCompartmentUUID().toString(), busEvents.get(0).getSource(),
                "the bus event names the source compartment UUID");
        assertEquals("Out", busEvents.get(0).getSourceSlot(),
                "the bus event names the severed output slot");
        assertEquals(compartmentBUuid.toString(), busEvents.get(0).getTarget(),
                "the bus event names the target compartment UUID");
    }

    @Test
    void genericConnectionRemovalRefusesLiveBoundaryEdges() {
        Fixture fixture = buildWiredFixture();
        JIPipeProject project = fixture.project();
        JIPipeGraph graph = project.getGraph();
        AutomationContext ctx = createContext(project);

        assertThrows(IllegalArgumentException.class,
                () -> JIPipeAutomationAPI.removeConnection(ctx,
                        graph.getAliasIdOf(fixture.boundary()), "Data",
                        graph.getAliasIdOf(fixture.target()), "In"),
                "the agent must be routed to graph.disconnect_compartment");
        assertFalse(graph.getOutputOutgoingTargetSlots(fixture.boundary().getOutputSlot("Data")).isEmpty(),
                "the refused removal must not touch the graph");
    }

    @Test
    void ioInterfaceEdgesStayEditable() {
        Fixture fixture = buildWiredFixture();
        JIPipeProject project = fixture.project();
        JIPipeGraph graph = project.getGraph();
        AutomationContext ctx = createContext(project);

        // The source compartment has exactly one output slot: the slot name may be omitted
        JIPipeAutomationAPI.disconnectCompartment(ctx,
                project.getCompartmentGraph().getAliasIdOf(fixture.compartmentA()),
                project.getCompartmentGraph().getAliasIdOf(fixture.compartmentB()),
                null);

        // After the disconnect, the boundary in B is a plain IOInterfaceAlgorithm
        JIPipeGraphNode ioInterface = graph.getGraphNodes().stream()
                .filter(node -> node instanceof IOInterfaceAlgorithm
                        && !(node instanceof JIPipeProjectCompartmentOutput)
                        && Objects.equals(node.getCompartmentUUIDInParentGraph(),
                        fixture.compartmentB().getProjectCompartmentUUID()))
                .findFirst().orElseThrow();
        // removing its edge through the generic operation succeeds
        assertDoesNotThrow(() -> JIPipeAutomationAPI.removeConnection(ctx,
                graph.getAliasIdOf(ioInterface), ioInterface.getFirstOutputSlot().getName(),
                graph.getAliasIdOf(fixture.target()), "In"));
        assertTrue(graph.getInputIncomingSourceSlots(fixture.target().getInputSlot("In")).isEmpty(),
                "the IO interface edge is removed");
    }

    @Test
    void disconnectFiresBothGraphChangedEvents() {
        Fixture fixture = buildWiredFixture();
        JIPipeProject project = fixture.project();
        AutomationContext ctx = createContext(project);

        List<JIPipeGraph.GraphChangedEvent> compartmentGraphEvents = new ArrayList<>();
        project.getCompartmentGraph().getGraphChangedEventEmitter().subscribe(compartmentGraphEvents::add);
        List<JIPipeGraph.GraphChangedEvent> mainGraphEvents = new ArrayList<>();
        project.getGraph().getGraphChangedEventEmitter().subscribe(mainGraphEvents::add);

        JIPipeAutomationAPI.disconnectCompartment(ctx,
                project.getCompartmentGraph().getAliasIdOf(fixture.compartmentA()),
                project.getCompartmentGraph().getAliasIdOf(fixture.compartmentB()),
                "Out");

        assertFalse(compartmentGraphEvents.isEmpty(),
                "the compartment graph disconnect fires its own graph changed event (the project listener cascades)");
        assertFalse(mainGraphEvents.isEmpty(),
                "the cascade's final main-graph event refreshes the pipeline canvas");
    }

    /**
     * Test-only node type used as the boundary target inside compartment B. It extends
     * the comment node so the fixture inherits valid node plumbing (no workload, no
     * validation issues) and declares one input and one output slot itself (slot
     * annotations are not inherited).
     */
    @ConfigureJIPipeNode(function = GraphDebugFunction.class)
    @AddJIPipeInputSlot(value = JIPipeData.class, name = "In", create = true, optional = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Out", create = true)
    public static class BoundaryTargetNode extends JIPipeCommentNode {

        public BoundaryTargetNode(JIPipeNodeInfo info) {
            super(info);
        }

        public BoundaryTargetNode(BoundaryTargetNode other) {
            super(other);
        }
    }
}
