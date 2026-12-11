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

package org.hkijena.jipipe.api.service.components;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.HashMultimap;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeDependency;
import org.hkijena.jipipe.api.JIPipeNodeTemplate;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeEmptyData;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeExample;
import org.hkijena.jipipe.api.nodes.JIPipeNodeIdMigration;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.taxonomy.*;
import org.hkijena.jipipe.api.service.JIPipeService;
import org.hkijena.jipipe.api.service.JIPipeServiceComponent;
import org.hkijena.jipipe.api.service.components.nodes.JIPipeNodeRegistrationTask;
import org.hkijena.jipipe.api.service.components.nodes.TaxonomyResolver;
import org.hkijena.jipipe.api.service.events.JIPipeDatatypeRegisteredEvent;
import org.hkijena.jipipe.api.service.events.JIPipeDatatypeRegisteredEventListener;
import org.hkijena.jipipe.api.service.events.JIPipeNodeInfoRegisteredEvent;
import org.hkijena.jipipe.api.validation.*;

import javax.swing.*;
import java.net.URL;
import java.util.*;

/**
 * Manages known algorithms and their annotations
 */
public final class JIPipeNodesServiceComponent extends JIPipeServiceComponent implements JIPipeValidatable, JIPipeDatatypeRegisteredEventListener {
    private final Map<String, JIPipeNodeInfo> registeredNodeInfos = new HashMap<>();
    private final Multimap<Class<? extends JIPipeGraphNode>, JIPipeNodeInfo> registeredNodeClasses = HashMultimap.create();
    private final Multimap<String, JIPipeNodeExample> registeredExamples = HashMultimap.create();
    private final Set<JIPipeNodeRegistrationTask> registrationTasks = new HashSet<>();
    private final Map<String, JIPipeDependency> registeredNodeInfoSources = new HashMap<>();
    private final Map<JIPipeNodeInfo, URL> iconURLs = new HashMap<>();
    private final Map<JIPipeNodeInfo, ImageIcon> iconInstances = new HashMap<>();
    private final List<JIPipeNodeTemplate> scheduledRegisterExamples = new ArrayList<>();
    private final List<JIPipeNodeTemplate> scheduledRegisterTemplates = new ArrayList<>();
    private final Map<String, JIPipeNodeIdMigration> registeredNodeIdMigrations = new LinkedHashMap<>();
    private final URL defaultIconURL;
    private final TaxonomyResolver taxonomyResolver;
    private boolean stateChanged;
    private boolean isRunning;

    public JIPipeNodesServiceComponent(JIPipeService service, JIPipeNodeTaxonomyServiceComponent taxonomyService) {
        super(service);
        // The taxonomy component is passed in explicitly (JIPipeService
        // creates it before this one): this constructor runs inside
        // JIPipeService's own constructor, where the service state is still
        // Uninitialized - service.getNodeTaxonomyService() would call
        // ensureInitialized() and re-entrantly start a full initialization
        // here, before the remaining components exist.
        this.taxonomyResolver = new TaxonomyResolver(taxonomyService);
        this.defaultIconURL = JIPipe.RESOURCES.getIcon16URL("actions/configure.png");
    }

    /**
     * Schedules registration after all dependencies of the registration task are satisfied
     *
     * @param task A registration task
     */
    public void scheduleRegister(JIPipeNodeRegistrationTask task) {
        registrationTasks.add(task);
        runRegistrationTasks();
    }

    /**
     * Attempts to run registration tasks that have registered dependencies
     */
    public void runRegistrationTasks() {
        if (registrationTasks.isEmpty())
            return;
        stateChanged = true;
        run();
    }

    private void run() {
        if (isRunning)
            return;
        isRunning = true;
        while (stateChanged) {
            stateChanged = false;
            for (JIPipeNodeRegistrationTask task : ImmutableList.copyOf(registrationTasks)) {
                if (task.canRegister()) {
                    registrationTasks.remove(task);
                    task.register();
                    stateChanged = true;
                }
            }
        }
        isRunning = false;
        // The settle loop is invoked on every registration cycle; the
        // taxonomy enrichment is idempotent and needed per cycle. The
        // authoritative validation+logging happens once, in
        // postprocess() (the final initialization pass).
        taxonomyResolver.refreshClassToNodeIdMapping(registeredNodeClasses);
        enrichNodeTaxonomy();
    }

    /**
     * Idempotently enriches all registered node infos with the derived
     * taxonomy fields (input profile, merged tags).
     */
    private void enrichNodeTaxonomy() {
        taxonomyResolver.enrichNodeInfos(registeredNodeInfos.values());
    }

    /**
     * @return The list of current registration tasks
     */
    public Set<JIPipeNodeRegistrationTask> getScheduledRegistrationTasks() {
        return Collections.unmodifiableSet(registrationTasks);
    }

    /**
     * Registers an algorithm info
     *
     * @param info   The algorithm info
     * @param source The dependency that registers the info
     */
    public void register(JIPipeNodeInfo info, JIPipeDependency source) {
        registeredNodeInfos.put(info.getId(), info);
        registeredNodeClasses.put(info.getInstanceClass(), info);
        registeredNodeInfoSources.put(info.getId(), source);
        taxonomyResolver.recordNodeMembership(info);
        getService().getNodeInfoRegisteredEventEmitter().emit(new JIPipeNodeInfoRegisteredEvent(getService(), info));
        getProgressInfo().log("Registered node type '" + info.getName() + "' [" + info.getId() + "]");
        runRegistrationTasks();
        // Direct registrations (no pending tasks) do not run the settle
        // loop; enrich now. While the settle loop is running (isRunning),
        // the loop's final pass covers the enrichment instead.
        if (!isRunning) {
            taxonomyResolver.refreshClassToNodeIdMapping(registeredNodeClasses);
            enrichNodeTaxonomy();
        }
    }

    /**
     * Gets the set of all known algorithms
     *
     * @return Map from algorithm ID to algorithm info
     */
    public Map<String, JIPipeNodeInfo> getRegisteredNodeInfos() {
        return Collections.unmodifiableMap(registeredNodeInfos);
    }

    /**
     * Returns data source algorithms that can generate the specified data type
     * Adheres to the data source menu location
     *
     * @param <T>       The data class
     * @param dataClass The data class
     * @return Available datasource algorithms that generate the data
     */
    public <T extends JIPipeData> Set<JIPipeNodeInfo> getMenuDataSourcesFor(Class<? extends T> dataClass) {
        Set<JIPipeNodeInfo> result = new HashSet<>();
        for (JIPipeNodeInfo info : registeredNodeInfos.values()) {
            if (TaxonomyView.isDataSource(info)) {
                if (info.getDataSourceMenuLocation() == dataClass) {
                    result.add(info);
                } else if (info.getDataSourceMenuLocation() == JIPipeEmptyData.class) {
                    if (info.getOutputSlots().stream().anyMatch(slot -> slot.value() == dataClass)) {
                        result.add(info);
                    }
                }
            }
        }
        return result;
    }

    /**
     * Gets a matching info by Id
     *
     * @param id The info ID. Must exist.
     * @return The info
     */
    public JIPipeNodeInfo getInfoById(String id) {
        JIPipeNodeInfo info = registeredNodeInfos.getOrDefault(id, null);
        if (info == null) {
            throw new JIPipeValidationRuntimeException(new NullPointerException("Could not find algorithm info with id '" + id + "' in " +
                    String.join(", ", registeredNodeInfos.keySet())),
                    "Unable to find an algorithm type!",
                    "A project or extension requires an algorithm of type '" + id + "'. It could not be found.",
                    "Check if JIPipe is up-to-date and the newest version of all plugins are installed. If you know that an algorithm was assigned a new ID, " +
                            "search for '" + id + "' in the JSON file and replace it with the new identifier.");
        }
        return info;
    }

    /**
     * Returns true if the algorithm ID already exists
     *
     * @param id The info ID
     * @return If true, the ID exists
     */
    public boolean hasNodeInfoWithId(String id) {
        return registeredNodeInfos.containsKey(id);
    }

    /**
     * Install registration events.
     * This method is only used internally.
     */
    public void installEvents() {
        getService().getDatatypeRegisteredEventEmitter().subscribe(this);
    }

    /**
     * Triggered when a datatype was registered.
     * Attempts to register more algorithms.
     *
     * @param event Generated event
     */
    @Override
    public void onJIPipeDatatypeRegistered(JIPipeDatatypeRegisteredEvent event) {
        runRegistrationTasks();
    }

    /**
     * Returns the source of a registered algorithm
     *
     * @param algorithmId The algorithm info ID
     * @return The dependency that registered the algorithm
     */
    public JIPipeDependency getSourceOf(String algorithmId) {
        return registeredNodeInfoSources.getOrDefault(algorithmId, null);
    }

    /**
     * Gets all algorithms declared by the dependency
     *
     * @param dependency The dependency
     * @return All algorithms that were registered by this dependency
     */
    public Set<JIPipeNodeInfo> getDeclaredBy(JIPipeDependency dependency) {
        Set<JIPipeNodeInfo> result = new HashSet<>();
        for (Map.Entry<String, JIPipeNodeInfo> entry : registeredNodeInfos.entrySet()) {
            JIPipeDependency source = getSourceOf(entry.getKey());
            if (source == dependency)
                result.add(entry.getValue());
        }
        return result;
    }

    @Override
    public void reportValidity(JIPipeValidationReportContext reportContext, JIPipeValidationReportSettings reportSettings, JIPipeValidationReport report, JIPipeProgressInfo progressInfo) {
        for (JIPipeNodeRegistrationTask task : registrationTasks) {
            report.report(reportContext, task, progressInfo);
        }
    }

    /**
     * Registers a custom icon for a node
     *
     * @param info         the node type
     * @param resourcePath icon url
     */
    public void registerIcon(JIPipeNodeInfo info, URL resourcePath) {
        if (resourcePath == null) {
            getProgressInfo().log("Unable to register icon for " + info.getId() + ": URL is null.");
            return;
        }
        iconURLs.put(info, resourcePath);
        iconInstances.put(info, new ImageIcon(resourcePath));
    }

    /**
     * Registers a node template as example
     * Will reject if the template does not contain exactly one node
     *
     * @param nodeTemplate the node template that contains the node example
     */
    public void registerExample(JIPipeNodeTemplate nodeTemplate) {
        JIPipeNodeExample example = new JIPipeNodeExample(nodeTemplate);
        if (example.getNodeId() == null) {
            getProgressInfo().log("ERROR: Unable to register node template '" + nodeTemplate.getName() + " as example'. No [unique] node ID.");
        } else {
            getProgressInfo().log("Registered example for " + example.getNodeId() + ": '" + nodeTemplate.getName() + "'");
            registeredExamples.put(example.getNodeId(), example);
        }
    }

    /**
     * Registers a node template as example
     * Will reject
     *
     * @param nodeTemplate the node template that contains the node example
     */
    public void registerTemplate(JIPipeNodeTemplate nodeTemplate) {
        if (nodeTemplate.getGraph() != null) {
            getService().getNodeTemplates().addFromPlugin(nodeTemplate);
            getProgressInfo().log("Registered plugin-provided template '" + nodeTemplate.getName() + "'");
        }
    }

    /**
     * Returns the icon resource path URL for a node
     *
     * @param info node type
     * @return icon url
     */
    public URL getIconURLFor(JIPipeNodeInfo info) {
        return iconURLs.getOrDefault(info, defaultIconURL);
    }

    /**
     * Returns the icon for a node
     *
     * @param info node type
     * @return icon instance
     */
    public ImageIcon getIconFor(JIPipeNodeInfo info) {
        ImageIcon icon = iconInstances.getOrDefault(info, null);
        if (icon == null) {
            ImageIcon defaultIcon;
            if (TaxonomyView.isDataSource(info)) {
                if (!info.getOutputSlots().isEmpty()) {
                    defaultIcon = JIPipe.getDataTypes().getIconFor(info.getOutputSlots().get(0).value());
                } else {
                    defaultIcon = JIPipe.RESOURCES.getIcon16("actions/configure.png");
                }
            } else {
                defaultIcon = JIPipe.RESOURCES.getIcon16("actions/configure.png");
            }
            iconInstances.put(info, defaultIcon);
            icon = defaultIcon;
        }
        return icon;
    }

    public Collection<JIPipeNodeExample> getNodeExamples(String nodeTypeId) {
        return registeredExamples.get(nodeTypeId);
    }

    /**
     * Returns all node infos that create a node of the specified class
     *
     * @param klass the class
     * @return node infos
     */
    public Set<JIPipeNodeInfo> getNodeInfosFromClass(Class<? extends JIPipeGraphNode> klass) {
        return new HashSet<>(registeredNodeClasses.get(klass));
    }

    public Multimap<Class<? extends JIPipeGraphNode>, JIPipeNodeInfo> getRegisteredNodeClasses() {
        return ImmutableMultimap.copyOf(registeredNodeClasses);
    }

    /**
     * Removes a node from the registry
     *
     * @param id the node id
     */
    public void unregister(String id) {
        JIPipeNodeInfo info = registeredNodeInfos.get(id);
        registeredNodeInfos.remove(id);
        if (info != null) {
            registeredNodeClasses.remove(info.getInstanceClass(), info);
        }
        registeredNodeInfoSources.remove(id);
        if (info != null) {
            iconURLs.remove(info);
        }
        taxonomyResolver.removeNodeMembership(id);
    }

    // --- Node id migration ---

    /**
     * Registers a load-time migration that rewrites a legacy (retired) node id
     * onto its replacement. Applied when graphs and node templates are loaded
     * from JSON. The legacy id must be a stable string literal: it is the id
     * that saved projects contain. Registering a second migration for an
     * already-registered legacy id overwrites it (the last registration wins)
     * and logs a warning.
     *
     * @param migration the migration
     */
    public void registerNodeIdMigration(JIPipeNodeIdMigration migration) {
        JIPipeNodeIdMigration existing = registeredNodeIdMigrations.get(migration.getFromId());
        if (existing != null && existing != migration) {
            getProgressInfo().log("WARNING: A different node id migration for '" + migration.getFromId() + "' is already registered and is overwritten");
        }
        registeredNodeIdMigrations.put(migration.getFromId(), migration);
        getProgressInfo().log("Registered node id migration for '" + migration.getFromId() + "'");
    }

    /**
     * Removes a node id migration.
     *
     * @param fromId the legacy node id the migration was registered for
     * @return the removed migration, or {@code null} if none was registered
     */
    public JIPipeNodeIdMigration unregisterNodeIdMigration(String fromId) {
        return registeredNodeIdMigrations.remove(fromId);
    }

    /**
     * @return an unmodifiable copy of all registered node id migrations, keyed by their legacy node id
     */
    public Map<String, JIPipeNodeIdMigration> getRegisteredNodeIdMigrations() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(registeredNodeIdMigrations));
    }

    /**
     * Returns the node id migration registered for the given legacy node id.
     *
     * @param fromId the legacy node id
     * @return the migration, or {@code null} if none is registered
     */
    public JIPipeNodeIdMigration getNodeIdMigration(String fromId) {
        return registeredNodeIdMigrations.get(fromId);
    }

    /**
     * Resolves the id to load for the given (possibly legacy) node id. Returns
     * the id unchanged unless a migration is registered for it, the legacy id
     * itself is not registered (an installation that still provides the real
     * node is unaffected), and the resolved replacement is registered
     * (fail-safe for partially loaded plugins).
     *
     * @param id the node id as it is saved
     * @return the id to load
     */
    public String migrateNodeId(String id) {
        return migrateNodeId(id, null);
    }

    /**
     * Resolves the id to load for the given (possibly legacy) node id. See
     * {@link #migrateNodeId(String)} for the resolution rules; the serialized
     * node JSON is handed to resolver-based migrations so the target can be
     * chosen from the saved parameters.
     *
     * @param id                 the node id as it is saved
     * @param serializedNodeJson the serialized node JSON. Can be null if the caller has no node JSON available.
     * @return the id to load
     */
    public String migrateNodeId(String id, JsonNode serializedNodeJson) {
        JIPipeNodeIdMigration migration = registeredNodeIdMigrations.get(id);
        if (migration == null)
            return id;
        // A registered node with this id is the real thing: only ids that are
        // no longer registered (retired node types) are migrated
        if (hasNodeInfoWithId(id))
            return id;
        String target = migration.resolveTargetId(serializedNodeJson);
        if (target == null || target.equals(id) || !hasNodeInfoWithId(target))
            return id;
        return target;
    }

    public void scheduleRegisterExample(JIPipeNodeTemplate template) {
        getProgressInfo().log("Scheduled node template '" + template.getName() + "' to be registered as example.");
        scheduledRegisterExamples.add(template);
    }

    public void scheduleRegisterTemplate(JIPipeNodeTemplate template) {
        getProgressInfo().log("Scheduled node template '" + template.getName() + "' to be registered as template.");
        scheduledRegisterTemplates.add(template);
    }

    public void executeScheduledRegisterExamples() {
        for (JIPipeNodeTemplate example : scheduledRegisterExamples) {
            registerExample(example);
        }
        scheduledRegisterExamples.clear();
    }

    public void executeScheduledRegisterTemplates() {
        for (JIPipeNodeTemplate template : scheduledRegisterTemplates) {
            registerTemplate(template);
        }
        scheduledRegisterTemplates.clear();
    }

    // --- Node taxonomy ---

    /**
     * @return the taxonomy resolver of this component, which holds the
     * function tree, the frameworks, the family step graph, and the
     * input profile providers
     */
    public TaxonomyResolver getTaxonomyResolver() {
        return taxonomyResolver;
    }

    /**
     * @return the taxonomy function registry. The curated function tree
     * is registered once by the taxonomy plugin; node registrations only
     * record their membership and never add functions here
     */
    public FunctionRegistry getFunctions() {
        return taxonomyResolver.getFunctionRegistry();
    }

    /**
     * @return the taxonomy framework registry
     */
    public FrameworkRegistry getFrameworks() {
        return taxonomyResolver.getFrameworkRegistry();
    }

    /**
     * @return the workflow families first seen through a node's
     * {@code @JIPipeNodeTaxonomyFamilyStepAnnotation}, keyed by family id
     */
    public Map<String, JIPipeNodeTaxonomyFamily> getFamilies() {
        return taxonomyResolver.getFamilies();
    }

    /**
     * Removes a previously seen family from the family registry. Inverse of
     * the implicit registration performed by
     * {@link #recordNodeMembership}; needed to keep the shared registry clean
     * between tests that register synthetic nodes carrying a
     * {@code @JIPipeNodeTaxonomyFamilyStepAnnotation}.
     *
     * @param familyId the family id to remove
     * @return the removed family, or {@code null} if none was registered under that id
     */
    public JIPipeNodeTaxonomyFamily unregisterFamily(String familyId) {
        return taxonomyResolver.unregisterFamily(familyId);
    }

    /**
     * @return the family assembler collecting the nodes' workflow steps
     */
    public FamilyAssembler getFamilyAssembler() {
        return taxonomyResolver.getFamilyAssembler();
    }

    /**
     * Registers an input profile provider. Providers are consulted in
     * registration order by {@link #inputProfileFor(Class)}.
     *
     * @param provider the provider
     */
    public void registerInputProfileProvider(InputProfileProvider provider) {
        taxonomyResolver.registerInputProfileProvider(provider);
    }

    /**
     * Removes previously registered input profile providers.
     *
     * @param providers the providers to remove
     */
    public void unregisterInputProfileProviders(Iterable<InputProfileProvider> providers) {
        taxonomyResolver.unregisterInputProfileProviders(providers);
    }

    /**
     * Derives the input profile of a data class. The derivation is total:
     * the first provider that yields a non-{@code NA} profile wins,
     * failing providers are skipped, and if no provider yields a profile,
     * {@code NA} is returned. This method never throws.
     *
     * @param dataClass the data class
     * @return the input profile
     */
    public JIPipeNodeTaxonomyInputProfile inputProfileFor(Class<?> dataClass) {
        return taxonomyResolver.inputProfileFor(dataClass);
    }

    /**
     * Validates the taxonomy state: the function tree, the frameworks,
     * the family steps (against the registered node ids), and the
     * node→function/framework membership of every registered node.
     * <p>
     * Nodes with a {@code null} primary function are unconverted (expected
     * during phase 1b) and are not reported as errors; they are reported
     * separately by the taxonomy validation guard (Task 8).
     *
     * @return human-readable error strings; empty if the taxonomy is valid
     */
    public Set<String> validateTaxonomy() {
        return taxonomyResolver.validateTaxonomy(registeredNodeInfos);
    }

    /**
     * Called by the service initializer after all plugins were registered
     * and postprocessed. Re-runs the idempotent taxonomy enrichment so
     * that late registrations (e.g. leftover scheduled tasks registered
     * directly by the initializer) are covered, and runs the taxonomy
     * validation guard (Task 8):
     * <ul>
     * <li>hard taxonomy errors (cyclic/dangling function tree, broken
     * framework set, dangling family step, node pointing at an
     * unregistered function/framework) are appended to the service's
     * initialization report, which the initializer then fails on - a
     * broken-but-partly-converted taxonomy must never ship a wrong
     * browser;</li>
     * <li>nodes without a primary function are the expected phase 1a
     * state (nothing converted yet): they are logged and reported in
     * the {@link TaxonomyValidationReport} but do NOT fail
     * initialization, so the conversion can proceed incrementally.</li>
     * </ul>
     */
    @Override
    public void postprocess(JIPipeProgressInfo progressInfo) {
        taxonomyResolver.refreshClassToNodeIdMapping(registeredNodeClasses);
        enrichNodeTaxonomy();

        // The single authoritative taxonomy validation+log of the
        // initialization (the settle loop in run() stays silent so it
        // can run on every registration cycle without re-logging). The
        // FamilyAssembler overload validates ALL error classes - function
        // tree, framework set, family steps (dangling steps / phantom
        // predecessors via the FamilyAssembler), and node membership -
        // so a broken family workflow can never ship a wrong browser.
        TaxonomyValidationReport report = TaxonomyValidationReport.run(
                taxonomyResolver.getFunctionRegistry(),
                taxonomyResolver.getFrameworkRegistry(),
                registeredNodeInfos,
                taxonomyResolver.getFamilyAssembler(),
                registeredNodeInfos.keySet());
        if (!report.errors().isEmpty()) {
            List<Throwable> errors = new ArrayList<>();
            for (String error : report.errors()) {
                errors.add(new IllegalStateException("Node taxonomy validation: " + error));
                progressInfo.warn("Node taxonomy validation: " + error);
            }
            getService().getInitializationReport().getErrors().addAll(errors);
        } else if (!report.unassignedNodeIds().isEmpty()) {
            progressInfo.log("Node taxonomy: " + report.unassignedNodeIds().size()
                    + " nodes not yet assigned a taxonomy function - expected during conversion");
        } else {
            progressInfo.log("Node taxonomy validation passed");
        }
    }
}
