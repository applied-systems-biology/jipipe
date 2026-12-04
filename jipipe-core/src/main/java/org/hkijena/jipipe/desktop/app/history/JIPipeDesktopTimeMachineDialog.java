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

package org.hkijena.jipipe.desktop.app.history;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeDeltaSummaries;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphState;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeTreeDiff;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentHistory;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentHistoryEntry;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentSnapshots;
import org.hkijena.jipipe.api.history.persistent.JIPipeSnapshotContent;
import org.hkijena.jipipe.api.history.persistent.JIPipeSnapshotRestorer;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreeCellRenderer;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The time-machine restore dialog (wave D, #1419, spec section 8): opened for one
 * entry of the document history, it shows what differs between the live state and
 * the chosen snapshot and restores it.
 * <p>
 * Layout (a split pane, sized like every other app dialog): the header names the
 * entry ("Restore "label" from timestamp"); the LEFT pane is a selectable tree of
 * the differences - project-graph nodes grouped per compartment (with per-aspect
 * detail from {@link org.hkijena.jipipe.api.history.diff.JIPipeTreeDiff}), the
 * connections, the compartments (the compartment graph), and the changed project
 * documents; every difference is selected by default. The RIGHT pane is the
 * read-only preview of what the restore would apply: the per-context summary
 * groups of the selection's delta ({@link JIPipeDeltaSummaries#summarizeByContext},
 * Design decision 8: a structured change list, no canvas embedding).
 * <p>
 * Actions:
 * <ul>
 * <li><b>Restore selection</b> / <b>Restore all</b> apply the snapshot into the
 * live project: when the selection leaves snapshot edges that touch selected
 * nodes unselected, a warning names them ("connections that are not included in
 * the selection will not be restored", true regardless of the touching-edge
 * reconnection the apply may perform); when the project has unsaved changes, a
 * confirmation is shown. The current state is queued into the persistent history
 * first (never destroy the pre-restore state), the project is marked modified,
 * and the jump runs through {@link JIPipeProjectHistoryJournal#applyDocumentJump}
 * (undo stacks reset). All checks are fail-closed: a refusal leaves the project
 * untouched.</li>
 * <li><b>Restore into new project</b> assembles the snapshot's full state into a
 * fresh project ({@link JIPipeSnapshotRestorer#restoreIntoNewProject}) and opens
 * it in a new project window; the current project is untouched.</li>
 * </ul>
 * <p>
 * The changed project documents (metadata, settings, ...) are listed for
 * information: the delta envelope has no document section, so they are restored
 * only by "Restore into new project" (which always takes the full snapshot),
 * never by a restore into the live project.
 */
public class JIPipeDesktopTimeMachineDialog extends JDialog {

    /**
     * The fixed dialog size: a sensible app-dialog size with scroll panes for
     * overflow (the dialog never derives its size from the content).
     */
    private static final Dimension DIALOG_SIZE = new Dimension(1000, 640);

    /**
     * The structural top-level fields of a serialized node tree, mirroring the
     * classification of {@code JIPipeDeltaSummaries} (its set is private): a changed
     * top-level field outside this set is a parameter. The dialog renders the
     * aspects of a changed node from the same classification.
     */
    private static final Set<String> STRUCTURAL_ASPECT_FIELDS = Set.of(
            "jipipe:graph-compartment",
            "jipipe:alias-id",
            "jipipe:slot-configuration",
            "jipipe:metadata-v1",
            "jipipe:node-info-id",
            JIPipeGraphDiffer.VISIBLE_COMPARTMENTS_FIELD);

    /**
     * The maximum number of aspect phrases rendered in one changed row; a longer
     * list ends with "and N more" and travels in full with the row tooltip.
     */
    private static final int MAX_ASPECTS_IN_LABEL = 4;

    private final JIPipeDesktopProjectWorkbench workbench;
    private final JIPipeProject project;
    private final JIPipeSnapshotRestorer restorer;
    private final JIPipePersistentHistoryEntry entry;
    private final JIPipeProjectDelta fullDelta;
    private final JIPipeDeltaSummaries.NameResolver nameResolver;
    private final Runnable refreshCallback;

    /**
     * The live project's snapshot tree (path to object hash), materialized once at
     * open: its hashes decide which project documents differ.
     */
    private final Map<String, String> liveTree;
    private final Set<String> changedDocumentPaths = new TreeSet<>();

    private final DefaultTreeModel treeModel;
    private final JTree diffTree;
    private final DiffTreeCellRenderer cellRenderer = new DiffTreeCellRenderer();
    private final Set<ChangeRow> checkedRows = new HashSet<>();
    private final JPanel previewContent = new JPanel();
    private final JButton restoreSelectionButton;
    private final JButton restoreAllButton;

    private JIPipeDesktopTimeMachineDialog(JIPipeDesktopProjectWorkbench workbench, JIPipePersistentHistoryEntry entry,
                                           JIPipeSnapshotRestorer restorer, JIPipeProjectDelta fullDelta,
                                           Map<String, String> liveTree, Runnable refreshCallback) {
        this.workbench = workbench;
        this.project = workbench.getProject();
        this.restorer = restorer;
        this.entry = entry;
        this.fullDelta = fullDelta;
        this.liveTree = liveTree;
        this.refreshCallback = refreshCallback;
        this.nameResolver = JIPipeDesktopHistoryNames.buildNameResolver(project);
        collectChangedDocuments();

        setTitle("Time machine");
        setLayout(new BorderLayout());

        JLabel headerLabel = new JLabel("Restore \"" + safeLabel() + "\" from " + StringUtils.formatDateTime(entry.getTimestamp()));
        headerLabel.setFont(headerLabel.getFont().deriveFont(Font.BOLD));
        JPanel headerPanel = new JPanel(new BorderLayout());
        headerPanel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        headerPanel.add(headerLabel, BorderLayout.WEST);
        add(headerPanel, BorderLayout.NORTH);

        // Right: the preview of what the restore would apply
        previewContent.setLayout(new BoxLayout(previewContent, BoxLayout.Y_AXIS));
        previewContent.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        JScrollPane previewScrollPane = new JScrollPane(previewContent);
        previewScrollPane.setBorder(null);

        // Left: the selectable tree of the differences
        treeModel = new DefaultTreeModel(buildTreeModel());
        checkAllRows();
        diffTree = new JTree(treeModel);
        diffTree.setRootVisible(false);
        diffTree.setShowsRootHandles(true);
        diffTree.setCellRenderer(cellRenderer);
        diffTree.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                handleTreeClick(e);
            }
        });
        JScrollPane treeScrollPane = new JScrollPane(diffTree);

        JSplitPane splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, treeScrollPane, previewScrollPane);
        splitPane.setResizeWeight(0.5);
        splitPane.setContinuousLayout(true);
        add(splitPane, BorderLayout.CENTER);

        // Bottom: the restore actions (left) and the new-project / dismiss actions (right)
        restoreSelectionButton = new JButton("Restore selection", JIPipe.RESOURCES.getIcon16("actions/go-jump.png"));
        restoreSelectionButton.setToolTipText("Applies the selected differences to the current project");
        restoreSelectionButton.addActionListener(e -> restoreSelection());
        restoreAllButton = new JButton("Restore all", JIPipe.RESOURCES.getIcon16("actions/go-jump.png"));
        restoreAllButton.setToolTipText("Applies the whole snapshot to the current project");
        restoreAllButton.addActionListener(e -> restoreAll());
        JButton restoreIntoNewProjectButton = new JButton("Restore into new project", JIPipe.RESOURCES.getIcon16("actions/document-new.png"));
        restoreIntoNewProjectButton.setToolTipText("Opens the snapshot's state as a new project. The current project is untouched.");
        restoreIntoNewProjectButton.addActionListener(e -> restoreIntoNewProject());
        JButton cancelButton = new JButton("Cancel");
        cancelButton.addActionListener(e -> dispose());

        JPanel leftButtons = new JPanel(new FlowLayout(FlowLayout.LEFT));
        leftButtons.add(restoreSelectionButton);
        leftButtons.add(restoreAllButton);
        JPanel rightButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        rightButtons.add(restoreIntoNewProjectButton);
        rightButtons.add(cancelButton);
        JPanel buttonPanel = new JPanel(new BorderLayout());
        buttonPanel.add(leftButtons, BorderLayout.WEST);
        buttonPanel.add(rightButtons, BorderLayout.EAST);
        add(buttonPanel, BorderLayout.SOUTH);

        updatePreview();
        expandAllGroups();

        pack();
        setSize(DIALOG_SIZE);
        setLocationRelativeTo(workbench.getWindow());
        setModal(true);
        UIUtils.addEscapeListener(this);
        UIUtils.installDeferredDisposeOnClose(this);
    }

    /**
     * Opens the time machine for a document history entry. The differences are
     * computed before the dialog is shown; a snapshot that cannot be loaded (or
     * that references node types unknown to this JIPipe) refuses with an error
     * dialog and opens nothing.
     *
     * @param workbench       the project workbench
     * @param entry           the document history entry to restore from
     * @param refreshCallback invoked after a successful restore into the live
     *                        project (the caller refreshes its surfaces); may be null
     */
    public static void open(JIPipeDesktopProjectWorkbench workbench, JIPipePersistentHistoryEntry entry, Runnable refreshCallback) {
        JIPipeProject project = workbench.getProject();
        try {
            JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(project.getPersistentHistory());
            JIPipeProjectDelta delta = restorer.diffAgainstLive(project, entry);
            Map<String, String> liveTree = JIPipePersistentSnapshots.materialize(project).getTree();
            new JIPipeDesktopTimeMachineDialog(workbench, entry, restorer, delta, liveTree, refreshCallback).setVisible(true);
        } catch (IOException | IllegalStateException e) {
            JIPipeDesktopDialogs.error(workbench, "Time machine", "The snapshot cannot be opened: " + e.getMessage(), e);
        }
    }

    private String safeLabel() {
        return entry.getLabel() != null ? entry.getLabel() : "Unnamed snapshot";
    }

    // ---------------------------------------------------------------------
    // Tree model
    // ---------------------------------------------------------------------

    /**
     * Builds the difference tree: project-graph nodes grouped per compartment, the
     * connections, the compartments (the compartment graph), and the changed
     * project documents. The root itself is not rendered.
     */
    private DefaultMutableTreeNode buildTreeModel() {
        DefaultMutableTreeNode root = new DefaultMutableTreeNode("Changes");

        // Project-graph nodes, grouped per compartment (a removed node under its
        // before-compartment, the other changes under the after-compartment)
        Map<UUID, DefaultMutableTreeNode> compartmentGroups = new LinkedHashMap<>();
        for (JIPipeGraphElementChange change : fullDelta.getGraph().getNodeChanges()) {
            UUID compartment = compartmentOfChange(change);
            DefaultMutableTreeNode group = compartmentGroups.computeIfAbsent(compartment, c -> {
                DefaultMutableTreeNode node = new DefaultMutableTreeNode(compartmentGroupLabel(c));
                root.add(node);
                return node;
            });
            group.add(new DefaultMutableTreeNode(projectNodeRow(change)));
        }

        // Project-graph connections
        if (!fullDelta.getGraph().getEdgeChanges().isEmpty()) {
            Map<String, JsonNode> nodeTrees = nodeTreesOf(fullDelta.getGraph().getNodeChanges());
            DefaultMutableTreeNode edgesGroup = new DefaultMutableTreeNode("Connections");
            root.add(edgesGroup);
            for (JIPipeGraphElementChange change : fullDelta.getGraph().getEdgeChanges()) {
                edgesGroup.add(new DefaultMutableTreeNode(new ChangeRow(ChangeRow.Kind.ProjectEdge, change.getKey(), edgeRowLabel(change, nodeTrees), null)));
            }
        }

        // Compartments: the compartment graph's nodes and connections (renames,
        // additions, removals, and the connections between compartments)
        DefaultMutableTreeNode compartmentsGroup = null;
        for (JIPipeGraphElementChange change : fullDelta.getCompartmentGraph().getNodeChanges()) {
            if (compartmentsGroup == null) {
                compartmentsGroup = new DefaultMutableTreeNode("Compartments");
                root.add(compartmentsGroup);
            }
            compartmentsGroup.add(new DefaultMutableTreeNode(compartmentNodeRow(change)));
        }
        for (JIPipeGraphElementChange change : fullDelta.getCompartmentGraph().getEdgeChanges()) {
            if (compartmentsGroup == null) {
                compartmentsGroup = new DefaultMutableTreeNode("Compartments");
                root.add(compartmentsGroup);
            }
            compartmentsGroup.add(new DefaultMutableTreeNode(new ChangeRow(ChangeRow.Kind.CompartmentEdge, change.getKey(), compartmentEdgeRowLabel(change), null)));
        }

        // The changed project documents: informational (restored only into a new project)
        if (!changedDocumentPaths.isEmpty()) {
            DefaultMutableTreeNode documentsGroup = new DefaultMutableTreeNode("Project documents");
            root.add(documentsGroup);
            for (String path : changedDocumentPaths) {
                documentsGroup.add(new DefaultMutableTreeNode(new InfoRow(documentDisplayName(path) + " (changed; restored into a new project only)")));
            }
        }

        if (root.getChildCount() == 0) {
            root.add(new DefaultMutableTreeNode(new InfoRow("No differences: the live state already matches this snapshot.")));
        }
        return root;
    }

    /**
     * The compartment UUID a node change is grouped under: the before-compartment
     * for a removal, the after-compartment otherwise (a move is listed under its
     * destination).
     */
    private static UUID compartmentOfChange(JIPipeGraphElementChange change) {
        if (change.getType() == JIPipeGraphElementChange.Type.Removed) {
            return JIPipeGraphState.compartmentOf(change.getBefore());
        }
        JsonNode tree = change.getAfter() != null ? change.getAfter() : change.getBefore();
        return JIPipeGraphState.compartmentOf(tree);
    }

    private String compartmentGroupLabel(UUID compartment) {
        if (compartment == null) {
            return "Without compartment";
        }
        return "Compartment '" + compartmentNameOf(compartment) + "'";
    }

    /**
     * The display name of a compartment: the stored tree of a compartment-graph
     * change (a removed compartment's name), else the live registry, else the
     * resolver, else the UUID string.
     */
    private String compartmentNameOf(UUID compartment) {
        for (JIPipeGraphElementChange change : fullDelta.getCompartmentGraph().getNodeChanges()) {
            if (change.getKey().equals(compartment.toString())) {
                JsonNode tree = storedSide(change);
                JsonNode name = tree != null ? tree.get("jipipe:node:name") : null;
                if (name != null && name.isTextual() && !name.asText().isEmpty()) {
                    return name.asText();
                }
            }
        }
        JIPipeProjectCompartment liveCompartment = project.getCompartments().get(compartment);
        if (liveCompartment != null) {
            return liveCompartment.getName();
        }
        String resolved = nameResolver.compartmentName(compartment);
        return resolved != null ? resolved : compartment.toString();
    }

    /**
     * The change row of one project-graph node: the label plus, for a changed node,
     * the full aspect list as the row tooltip.
     */
    private ChangeRow projectNodeRow(JIPipeGraphElementChange change) {
        String name = nameOfNode(storedSide(change), change.getKey());
        return switch (change.getType()) {
            case Added -> new ChangeRow(ChangeRow.Kind.ProjectNode, change.getKey(), "Node '" + name + "' (added since then)", null);
            case Removed -> new ChangeRow(ChangeRow.Kind.ProjectNode, change.getKey(), "Node '" + name + "' (removed since then)", null);
            default -> {
                Aspects aspects = changedAspects(change);
                yield new ChangeRow(ChangeRow.Kind.ProjectNode, change.getKey(),
                        "Node '" + name + "' (" + aspects.label() + ")", aspects.tooltip());
            }
        };
    }

    private String edgeRowLabel(JIPipeGraphElementChange change, Map<String, JsonNode> nodeTrees) {
        String[] endpoints = parseEdgeKey(change.getKey());
        if (endpoints == null) {
            return "Connection " + change.getKey();
        }
        String sourceName = nameOfNode(nodeTrees.get(endpoints[0]), endpoints[0]);
        String targetName = nameOfNode(nodeTrees.get(endpoints[1]), endpoints[1]);
        return switch (change.getType()) {
            case Added -> "Connected '" + sourceName + "' to '" + targetName + "' (added since then)";
            case Removed -> "Disconnected '" + sourceName + "' from '" + targetName + "' (removed since then)";
            default -> "Changed connection between '" + sourceName + "' and '" + targetName + "' (changed since then)";
        };
    }

    /**
     * The change row of one compartment: the label plus, for a changed compartment,
     * the full aspect list as the row tooltip.
     */
    private ChangeRow compartmentNodeRow(JIPipeGraphElementChange change) {
        String name;
        try {
            name = compartmentNameOf(UUID.fromString(change.getKey()));
        } catch (IllegalArgumentException e) {
            name = change.getKey();
        }
        return switch (change.getType()) {
            case Added -> new ChangeRow(ChangeRow.Kind.CompartmentNode, change.getKey(), "Compartment '" + name + "' (added since then)", null);
            case Removed -> new ChangeRow(ChangeRow.Kind.CompartmentNode, change.getKey(), "Compartment '" + name + "' (removed since then)", null);
            default -> {
                Aspects aspects = changedAspects(change);
                yield new ChangeRow(ChangeRow.Kind.CompartmentNode, change.getKey(),
                        "Compartment '" + name + "' (" + aspects.label() + ")", aspects.tooltip());
            }
        };
    }

    private String compartmentEdgeRowLabel(JIPipeGraphElementChange change) {
        String[] endpoints = parseEdgeKey(change.getKey());
        if (endpoints == null) {
            return "Connection " + change.getKey();
        }
        String sourceName = nameOfCompartment(endpoints[0]);
        String targetName = nameOfCompartment(endpoints[1]);
        return switch (change.getType()) {
            case Added -> "Connected '" + sourceName + "' to '" + targetName + "' (added since then)";
            case Removed -> "Disconnected '" + sourceName + "' from '" + targetName + "' (removed since then)";
            default -> "Changed connection between '" + sourceName + "' and '" + targetName + "' (changed since then)";
        };
    }

    private String nameOfCompartment(String uuidString) {
        try {
            return compartmentNameOf(UUID.fromString(uuidString));
        } catch (IllegalArgumentException e) {
            return uuidString;
        }
    }

    /**
     * The display name of a node: the stored JSON's name, else the node info id,
     * else the resolver, else the UUID string (the same chain the delta summaries
     * use for the dock).
     */
    private String nameOfNode(JsonNode tree, String uuid) {
        if (tree != null) {
            JsonNode name = tree.get("jipipe:node:name");
            if (name != null && name.isTextual() && !name.asText().isEmpty()) {
                return name.asText();
            }
            JsonNode infoId = tree.get("jipipe:node-info-id");
            if (infoId != null && infoId.isTextual() && !infoId.asText().isEmpty()) {
                return infoId.asText();
            }
        }
        String resolved = nameResolver.nodeName(uuid);
        return resolved != null ? resolved : uuid;
    }

    /**
     * The aspects of a changed element, from the tree diff of its stored trees:
     * friendly names for the structural fields, "N parameters" / "parameter 'key'"
     * for the rest (mirroring the delta summaries' classification). The label
     * phrase is capped ({@link #MAX_ASPECTS_IN_LABEL}); the tooltip phrase carries
     * the full list.
     */
    private Aspects changedAspects(JIPipeGraphElementChange change) {
        Map<String, Integer> parameterKeys = new LinkedHashMap<>();
        List<String> structural = new ArrayList<>();
        for (JIPipeTreeDiff.Entry diffEntry : JIPipeTreeDiff.diffTrees(change.getBefore(), change.getAfter())) {
            String path = diffEntry.getPath();
            if (path.isEmpty()) {
                continue;
            }
            int dot = path.indexOf('.');
            String topLevel = dot < 0 ? path : path.substring(0, dot);
            if (STRUCTURAL_ASPECT_FIELDS.contains(topLevel)) {
                String phrase = structuralAspectPhrase(topLevel);
                if (!structural.contains(phrase)) {
                    structural.add(phrase);
                }
            } else {
                parameterKeys.merge(topLevel, 1, Integer::sum);
            }
        }
        List<String> phrases = new ArrayList<>(structural);
        if (parameterKeys.size() == 1) {
            phrases.add("parameter '" + parameterKeys.keySet().iterator().next() + "'");
        } else if (parameterKeys.size() >= 2) {
            phrases.add(parameterKeys.size() + " parameters");
        }
        if (phrases.isEmpty()) {
            return new Aspects("changed since then", "changed since then");
        }
        String full = "changed: " + String.join(", ", phrases);
        if (phrases.size() > MAX_ASPECTS_IN_LABEL) {
            int remaining = phrases.size() - MAX_ASPECTS_IN_LABEL;
            List<String> capped = new ArrayList<>(phrases.subList(0, MAX_ASPECTS_IN_LABEL));
            capped.add("and " + remaining + " more");
            return new Aspects("changed: " + String.join(", ", capped), full);
        }
        return new Aspects(full, full);
    }

    /**
     * The capped label phrase and the full tooltip phrase of a changed element.
     */
    private record Aspects(String label, String tooltip) {
    }

    private static String structuralAspectPhrase(String field) {
        return switch (field) {
            case "jipipe:node:name" -> "name";
            case "jipipe:graph-compartment" -> "compartment membership";
            case "jipipe:alias-id" -> "alias";
            case "jipipe:slot-configuration" -> "slots";
            case "jipipe:metadata-v1" -> "position or size";
            case "jipipe:node-info-id" -> "node type";
            default -> "compartment visibility";
        };
    }

    /**
     * The stored node trees of a delta's node changes (the after-tree for an Added
     * change, the before-tree for a Removed one, either for a Changed one).
     */
    private static Map<String, JsonNode> nodeTreesOf(List<JIPipeGraphElementChange> changes) {
        Map<String, JsonNode> trees = new LinkedHashMap<>();
        for (JIPipeGraphElementChange change : changes) {
            JsonNode tree = storedSide(change);
            if (tree != null) {
                trees.put(change.getKey(), tree);
            }
        }
        return trees;
    }

    private static JsonNode storedSide(JIPipeGraphElementChange change) {
        return switch (change.getType()) {
            case Added -> change.getAfter();
            case Removed -> change.getBefore();
            default -> change.getAfter() != null ? change.getAfter() : change.getBefore();
        };
    }

    /**
     * The two endpoint node UUID strings of an edge key, or null for a malformed
     * key (the same first-occurrence parse the delta summaries use).
     */
    private static String[] parseEdgeKey(String edgeKey) {
        int arrow = edgeKey.indexOf("->");
        int sourcePipe = edgeKey.indexOf('|');
        int targetPipe = arrow >= 0 ? edgeKey.indexOf('|', arrow + 2) : -1;
        if (arrow < 0 || sourcePipe < 0 || sourcePipe > arrow || targetPipe < arrow + 1) {
            return null;
        }
        return new String[]{
                edgeKey.substring(0, sourcePipe),
                edgeKey.substring(arrow + 2, targetPipe)
        };
    }

    private static String documentDisplayName(String path) {
        return switch (path) {
            case "metadata" -> "Metadata";
            case "dependencies" -> "Dependencies";
            case "runtime-partitions" -> "Runtime partitions";
            case "run-sets" -> "Run sets";
            case "settings" -> "Settings";
            case "additional-metadata" -> "Additional metadata";
            case "jipipe:doc:parameters" -> "Parameter documentation";
            default -> path;
        };
    }

    /**
     * The project documents whose snapshot hash differs from the live state (the
     * content-addressed hashes make the comparison a map lookup). Only the
     * snapshot's document paths are listed: they are what "Restore into new
     * project" carries.
     */
    private void collectChangedDocuments() {
        JIPipePersistentHistory store = project.getPersistentHistory();
        Map<String, String> entryTree;
        try {
            JIPipeSnapshotContent content = store.getEntryContent(entry);
            entryTree = content != null ? content.getTree() : store.loadTree(entry.getTreeHash());
        } catch (IOException e) {
            // The document rows stay empty; the graph differences (and any real
            // loading problem) are reported by the delta build before this runs
            return;
        }
        for (Map.Entry<String, String> treeEntry : entryTree.entrySet()) {
            String path = treeEntry.getKey();
            if (path.contains("/")) {
                continue;
            }
            if (!treeEntry.getValue().equals(liveTree.get(path))) {
                changedDocumentPaths.add(path);
            }
        }
    }

    // ---------------------------------------------------------------------
    // Selection
    // ---------------------------------------------------------------------

    private void handleTreeClick(MouseEvent e) {
        if (e.getClickCount() > 1) {
            // A double click would toggle the checkbox twice (no visible change)
            return;
        }
        int row = diffTree.getRowForLocation(e.getX(), e.getY());
        if (row < 0) {
            return;
        }
        Rectangle rowBounds = diffTree.getRowBounds(row);
        if (!rowBounds.contains(e.getPoint())) {
            return;
        }
        // The checkbox is the leading part of the renderer row: its width is the
        // checkbox's own measured preferred size (never assumed)
        Dimension checkBoxSize = cellRenderer.checkBox.getPreferredSize();
        if (e.getX() - rowBounds.x > checkBoxSize.width + 2) {
            return;
        }
        DefaultMutableTreeNode node = (DefaultMutableTreeNode) diffTree.getPathForRow(row).getLastPathComponent();
        Object userObject = node.getUserObject();
        if (userObject instanceof ChangeRow changeRow) {
            if (checkedRows.contains(changeRow)) {
                checkedRows.remove(changeRow);
            } else {
                checkedRows.add(changeRow);
            }
            treeModel.nodeChanged(node);
            TreeNode parent = node.getParent();
            if (parent != null) {
                treeModel.nodeChanged(parent);
            }
            updatePreview();
        } else if (node.getChildCount() > 0 && hasCheckableDescendants(node)) {
            setDescendantsChecked(node, !groupFullyChecked(node));
            treeModel.nodeChanged(node);
            updatePreview();
        }
    }

    private void setDescendantsChecked(DefaultMutableTreeNode groupNode, boolean isChecked) {
        for (int i = 0; i < groupNode.getChildCount(); i++) {
            DefaultMutableTreeNode child = (DefaultMutableTreeNode) groupNode.getChildAt(i);
            if (child.getUserObject() instanceof ChangeRow changeRow) {
                if (isChecked) {
                    checkedRows.add(changeRow);
                } else {
                    checkedRows.remove(changeRow);
                }
                treeModel.nodeChanged(child);
            }
        }
    }

    private boolean groupFullyChecked(DefaultMutableTreeNode groupNode) {
        for (int i = 0; i < groupNode.getChildCount(); i++) {
            DefaultMutableTreeNode child = (DefaultMutableTreeNode) groupNode.getChildAt(i);
            if (child.getUserObject() instanceof ChangeRow changeRow && !checkedRows.contains(changeRow)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasCheckableDescendants(DefaultMutableTreeNode groupNode) {
        for (int i = 0; i < groupNode.getChildCount(); i++) {
            if (((DefaultMutableTreeNode) groupNode.getChildAt(i)).getUserObject() instanceof ChangeRow) {
                return true;
            }
        }
        return false;
    }

    /**
     * Seeds the selection with every difference row: the dialog opens with
     * EVERYTHING selected (the binding default of plan Task 6 and spec section 8),
     * so the preview shows the full delta and "Restore selection" restores all of
     * it until the user unchecks rows.
     */
    private void checkAllRows() {
        checkAllRows(diffTreeModelRoot());
    }

    private void checkAllRows(DefaultMutableTreeNode node) {
        if (node.getUserObject() instanceof ChangeRow changeRow) {
            checkedRows.add(changeRow);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            checkAllRows((DefaultMutableTreeNode) node.getChildAt(i));
        }
    }

    /**
     * The selection from the checked rows: node UUIDs and edge keys per graph.
     * The document rows are informational and contribute nothing (the delta
     * envelope has no document section).
     */
    private JIPipeSnapshotRestorer.Selection buildSelection() {
        Set<String> graphNodes = new LinkedHashSet<>();
        Set<String> graphEdges = new LinkedHashSet<>();
        Set<String> compartmentNodes = new LinkedHashSet<>();
        Set<String> compartmentEdges = new LinkedHashSet<>();
        collectSelection(diffTreeModelRoot(), graphNodes, graphEdges, compartmentNodes, compartmentEdges);
        return new JIPipeSnapshotRestorer.Selection(graphNodes, graphEdges, compartmentNodes, compartmentEdges, Set.of());
    }

    private DefaultMutableTreeNode diffTreeModelRoot() {
        return (DefaultMutableTreeNode) treeModel.getRoot();
    }

    private void collectSelection(DefaultMutableTreeNode node, Set<String> graphNodes, Set<String> graphEdges,
                                  Set<String> compartmentNodes, Set<String> compartmentEdges) {
        if (node.getUserObject() instanceof ChangeRow changeRow && checkedRows.contains(changeRow)) {
            switch (changeRow.kind) {
                case ProjectNode -> graphNodes.add(changeRow.key);
                case ProjectEdge -> graphEdges.add(changeRow.key);
                case CompartmentNode -> compartmentNodes.add(changeRow.key);
                case CompartmentEdge -> compartmentEdges.add(changeRow.key);
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectSelection((DefaultMutableTreeNode) node.getChildAt(i), graphNodes, graphEdges, compartmentNodes, compartmentEdges);
        }
    }

    // ---------------------------------------------------------------------
    // Preview
    // ---------------------------------------------------------------------

    private void updatePreview() {
        previewContent.removeAll();
        if (fullDelta.isEmpty()) {
            previewContent.add(groupHeader("Changes to restore"));
            previewContent.add(mutedLabel("The pipelines already match this snapshot."));
            if (!changedDocumentPaths.isEmpty()) {
                previewContent.add(mutedLabel("The project documents listed on the left are restored only into a new project."));
            }
        } else if (checkedRows.isEmpty()) {
            previewContent.add(groupHeader("Changes to restore"));
            previewContent.add(mutedLabel("Nothing is selected. Select the differences to restore on the left."));
        } else {
            try {
                JIPipeProjectDelta delta = restorer.buildSelectionDelta(project, entry, buildSelection());
                renderSummaryGroups(delta);
            } catch (IllegalStateException e) {
                previewContent.add(groupHeader("This selection cannot be restored"));
                previewContent.add(mutedLabel(e.getMessage()));
            }
        }
        // With an empty delta there is nothing to apply: both restore buttons stay
        // disabled (a jump would only reset the session, mark the project modified,
        // and queue a redundant pre-restore snapshot)
        boolean restorable = !fullDelta.isEmpty();
        restoreSelectionButton.setEnabled(restorable && !checkedRows.isEmpty());
        restoreAllButton.setEnabled(restorable);
        previewContent.revalidate();
        previewContent.repaint();
    }

    /**
     * The preview rendering: one group per compartment context the selection's
     * changes touch, then the lines that touch no resolvable compartment context.
     */
    private void renderSummaryGroups(JIPipeProjectDelta delta) {
        List<String> allLines = JIPipeDeltaSummaries.summarize(delta, nameResolver);
        Map<UUID, List<String>> groups = JIPipeDeltaSummaries.summarizeByContext(delta, nameResolver);
        int total = allLines.size();
        previewContent.add(groupHeader("Changes to restore (" + total + (total == 1 ? " change)" : " changes)")));
        for (Map.Entry<UUID, List<String>> group : groups.entrySet()) {
            previewContent.add(groupHeader(JIPipeDesktopHistoryNames.contextDisplayName(project, group.getKey())));
            for (String line : group.getValue()) {
                previewContent.add(mutedLabel(line));
            }
        }
        // The "Other changes" pass: lines that touch no resolvable compartment
        // context appear in no summarizeByContext group. Compared by per-string
        // OCCURRENCE COUNTS (all lines versus the grouped union), the same way the
        // cross-context dialog separates them: a line is ungrouped only when it
        // occurs more often in allLines than in the union, so an ungrouped
        // occurrence next to an identical grouped line is not swallowed.
        Map<String, Integer> ungroupedCounts = new HashMap<>();
        for (String line : allLines) {
            ungroupedCounts.merge(line, 1, Integer::sum);
        }
        for (List<String> lines : groups.values()) {
            for (String line : lines) {
                ungroupedCounts.computeIfPresent(line, (key, value) -> value - 1);
            }
        }
        Map<String, Integer> emittedUngrouped = new HashMap<>();
        boolean ungroupedHeader = false;
        for (String line : allLines) {
            int ungroupedTotal = ungroupedCounts.getOrDefault(line, 0);
            int alreadyEmitted = emittedUngrouped.getOrDefault(line, 0);
            if (alreadyEmitted >= ungroupedTotal) {
                continue;
            }
            emittedUngrouped.put(line, alreadyEmitted + 1);
            if (!ungroupedHeader) {
                previewContent.add(groupHeader("Other changes"));
                ungroupedHeader = true;
            }
            previewContent.add(mutedLabel(line));
        }
    }

    private static JLabel groupHeader(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(8, 0, 2, 0));
        return label;
    }

    private static JLabel mutedLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(Color.GRAY);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    // ---------------------------------------------------------------------
    // Actions
    // ---------------------------------------------------------------------

    private void restoreSelection() {
        executeRestore(() -> restorer.buildSelectionDelta(project, entry, buildSelection()), buildSelection());
    }

    private void restoreAll() {
        // The full delta contains every changed edge, so no edge of a restored node
        // can be left dangling: the dangling-edge warning applies to selections only
        executeRestore(() -> fullDelta, null);
    }

    /**
     * The restore into the live project, fail-closed in this order:
     * <ol>
     * <li>the parameter journal flushes (the commit point "immediately before any
     * restore": an open burst can survive the whole dialog lifetime when an agent
     * edits while the modal is shown, and both the deltas and the pre-restore
     * capture must see the state as it is now; a declined confirm after a flush is
     * the established, harmless precedent of the dock's restore)</li>
     * <li>the delta is built (a selection that cannot be made sound refuses
     * here, before anything is touched)</li>
     * <li>the dangling-edge warning when the selection leaves snapshot edges
     * that touch selected nodes unselected ("connections that are not included
     * in the selection will not be restored" - true regardless of the
     * touching-edge reconnection the apply may perform)</li>
     * <li>the unsaved-changes confirmation</li>
     * <li>the current state is queued into the persistent history (never
     * destroy the pre-restore state) and the project is marked modified</li>
     * <li>the document jump applies the delta and resets the session</li>
     * </ol>
     * Any refusal leaves the project untouched and is shown as an error.
     * <p>
     * Accepted risk (documented): a jump that fails at its own fresh-capture
     * re-validation, or during the apply, runs AFTER the queue and the dirty mark
     * in step 5, so the queued pre-restore snapshot and the modified flag stay
     * behind. The refusal is nearly unreachable (the modal dialog blocks user
     * edits, and every delta here was pre-validated at build time), the queued
     * snapshot is harmless (the next successful save persists it, the Task 3
     * self-healing), and no un-queue API exists to roll the step back.
     */
    private void executeRestore(Supplier<JIPipeProjectDelta> deltaSupplier, JIPipeSnapshotRestorer.Selection selection) {
        project.flushParameterHistory();
        JIPipeProjectDelta delta;
        try {
            delta = deltaSupplier.get();
        } catch (IllegalStateException e) {
            JIPipeDesktopDialogs.error(this, "Restore", "The snapshot cannot be restored: " + e.getMessage(), e);
            return;
        }
        if (selection != null) {
            try {
                Set<String> dangling = JIPipeSnapshotRestorer.danglingEdgeKeys(project, entry, selection);
                if (!dangling.isEmpty() && !JIPipeDesktopDialogs.confirm(this, "Restore selection",
                        "<html><strong>" + dangling.size() + (dangling.size() == 1 ? " connection" : " connections")
                                + " touch the selected nodes but are not included in the selection.</strong><br/>"
                                + "Connections that are not included in the selection will not be restored:"
                                + " a restored node comes back without them unless the connections are selected as well.<br/>"
                                + "Restore anyway?</html>")) {
                    return;
                }
            } catch (IllegalStateException e) {
                JIPipeDesktopDialogs.error(this, "Restore", "The snapshot cannot be restored: " + e.getMessage(), e);
                return;
            }
        }
        if (workbench.isProjectModified() && !JIPipeDesktopDialogs.confirm(this, "Unsaved changes",
                "The project has unsaved changes. The current state is written into the document history "
                        + "before the snapshot is restored, so it stays reachable in the timeline. Continue?")) {
            return;
        }
        try {
            JIPipeSnapshotContent preRestore = JIPipePersistentSnapshots.materialize(project);
            project.getPersistentHistory().queuePreRestoreSnapshot("Before restore",
                    "The state before restoring '" + safeLabel() + "'", preRestore);
            workbench.setProjectModified(true);
            project.getHistoryJournal().applyDocumentJump(delta);
        } catch (IOException e) {
            JIPipeDesktopDialogs.error(this, "Restore", "The current state could not be written into the document history. Nothing was restored.", e);
            return;
        } catch (IllegalStateException e) {
            JIPipeDesktopDialogs.error(this, "Restore", "The restore was refused: " + e.getMessage(), e);
            return;
        }
        dispose();
        if (refreshCallback != null) {
            refreshCallback.run();
        }
    }

    /**
     * Restores the snapshot's full state into a new project and opens it in a new
     * project window (the current project is untouched).
     */
    private void restoreIntoNewProject() {
        try {
            JIPipeProject newProject = restorer.restoreIntoNewProject(entry);
            String baseName = project.getMetadata().getName();
            newProject.getMetadata().setName(baseName == null || baseName.isBlank()
                    ? "Restored project"
                    : baseName + " (restored)");
            JIPipeDesktopProjectWindow.openCreatedProjectWindow(JIPipe.getInstance().getContext(), newProject, null, null);
            dispose();
        } catch (IllegalStateException e) {
            JIPipeDesktopDialogs.error(this, "Restore into new project", "The snapshot cannot be restored: " + e.getMessage(), e);
        }
    }

    // ---------------------------------------------------------------------
    // Tree node types and renderer
    // ---------------------------------------------------------------------

    /**
     * Expands every visible row: the dialog opens with all groups visible (the
     * default selection is "everything", so nothing of interest starts hidden).
     */
    private void expandAllGroups() {
        for (int i = 0; i < diffTree.getRowCount(); i++) {
            diffTree.expandRow(i);
        }
    }

    /**
     * One selectable difference row of the tree.
     */
    private static final class ChangeRow {

        enum Kind {
            ProjectNode,
            ProjectEdge,
            CompartmentNode,
            CompartmentEdge
        }

        final Kind kind;
        final String key;
        final String label;
        /**
         * The full, uncapped detail of a changed row (rendered as the row tooltip),
         * or null for rows without detail.
         */
        final String tooltip;

        private ChangeRow(Kind kind, String key, String label, String tooltip) {
            this.kind = kind;
            this.key = key;
            this.label = label;
            this.tooltip = tooltip;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * A non-checkable row (the changed project documents, the no-differences note).
     */
    private static final class InfoRow {

        final String label;

        private InfoRow(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * The row renderer: a checkbox (measured, never assumed) plus the row label.
     * Group rows render the state of their children and toggle them; info rows
     * render a disabled checkbox to keep the rows aligned.
     */
    private class DiffTreeCellRenderer extends JPanel implements TreeCellRenderer {

        private final JCheckBox checkBox = new JCheckBox();
        private final JLabel label = new JLabel();

        private DiffTreeCellRenderer() {
            setLayout(new FlowLayout(FlowLayout.LEFT, 0, 0));
            add(checkBox);
            add(label);
            setOpaque(true);
        }

        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean isSelected, boolean expanded, boolean leaf, int row, boolean hasFocus) {
            label.setFont(tree.getFont());
            checkBox.setFont(tree.getFont());
            Color selectionBackground = UIManager.getColor("Tree.selectionBackground");
            Color selectionForeground = UIManager.getColor("Tree.selectionForeground");
            Color background = isSelected && selectionBackground != null ? selectionBackground : tree.getBackground();
            Color foreground = isSelected && selectionForeground != null ? selectionForeground : tree.getForeground();
            setBackground(background != null ? background : UIManager.getColor("Panel.background"));
            checkBox.setBackground(getBackground());
            label.setForeground(foreground != null ? foreground : UIManager.getColor("Label.foreground"));

            DefaultMutableTreeNode node = (DefaultMutableTreeNode) value;
            Object userObject = node.getUserObject();
            if (userObject instanceof ChangeRow changeRow) {
                checkBox.setVisible(true);
                checkBox.setEnabled(true);
                checkBox.setSelected(checkedRows.contains(changeRow));
                label.setText(changeRow.label);
                setToolTipText(changeRow.tooltip);
            } else if (userObject instanceof InfoRow infoRow) {
                checkBox.setVisible(true);
                checkBox.setEnabled(false);
                checkBox.setSelected(false);
                label.setText(infoRow.label);
                setToolTipText(null);
            } else {
                boolean checkable = hasCheckableDescendants(node);
                checkBox.setVisible(true);
                checkBox.setEnabled(checkable);
                checkBox.setSelected(checkable && groupFullyChecked(node));
                label.setText(userObject != null ? userObject.toString() : "");
                label.setFont(tree.getFont().deriveFont(Font.BOLD));
                setToolTipText(null);
            }
            return this;
        }
    }
}
