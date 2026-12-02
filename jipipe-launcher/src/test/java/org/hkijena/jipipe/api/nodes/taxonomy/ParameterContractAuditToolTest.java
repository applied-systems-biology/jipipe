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

package org.hkijena.jipipe.api.nodes.taxonomy;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.operations.InfoOperations;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.parameters.JIPipeParameterAccess;
import org.hkijena.jipipe.api.parameters.JIPipeParameterTree;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameter;
import org.hkijena.jipipe.plugins.parameters.api.collections.JIPipeListParameter;
import org.hkijena.jipipe.plugins.parameters.api.optional.JIPipeOptionalParameter;
import org.hkijena.jipipe.utils.DocumentationUtils;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * THROWAWAY tool test (not a regression gate): audits whether every
 * parameter type carries a value-form contract - the type documentation that
 * {@code parameterTypeDocs} appends to get_node_docs and query_node
 * (include-docs) parameter descriptions (#1425: the annotation-name types
 * had none, and an agent inferred the wrong value form). Run explicitly via
 * {@code -Dtest=ParameterContractAuditToolTest
 * -Djipipe.param-audit.path=<json>}; ignored by normal suite runs via the
 * dump-path guard.
 * <p>
 * For every field class used as a parameter (across the whole registry) the
 * dump reports: whether the class chain carries a contract (the same
 * {@link DocumentationUtils#getDocumentationDescription(Class)} check the
 * agent surface runs), its category (primitive, enum, optional, list,
 * expression, other), the content class and its contract for optional and
 * list parameters, the usage count (how many node parameters use it), and
 * sample usages.
 */
class ParameterContractAuditToolTest {

    private static final String AUDIT_PATH = System.getProperty("jipipe.param-audit.path", "");

    @BeforeAll
    static void init() {
        JIPipe.ensureInstance();
    }

    @Test
    void auditParameterContracts() throws IOException {
        if (AUDIT_PATH.isEmpty()) {
            return; // no-op in normal suite runs
        }
        AutomationContext context = new AutomationContext(new JIPipeProject(), "audit",
                new JIPipeProgressInfo(), new InstrumentationEventBus(),
                new InstrumentationJobManager(new InstrumentationEventBus(), "audit"));

        Map<String, ParameterClassAudit> classes = new LinkedHashMap<>();
        int parametersVisited = 0;
        int nodesVisited = 0;
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            JIPipeGraphNode node;
            try {
                node = info.newInstance();
            } catch (Exception ignored) {
                continue; // uninstantiable node types contribute nothing
            }
            nodesVisited++;
            for (Map.Entry<String, JIPipeParameterAccess> entry : JIPipeParameterTree.getParameters(node).entrySet()) {
                String key = entry.getKey();
                if (key == null || key.startsWith("jipipe:") || key.startsWith("jipipe-ui:")) {
                    continue; // the same keys the agent-facing operations skip
                }
                JIPipeParameterAccess access = entry.getValue();
                Class<?> fieldClass = access.getFieldClass();
                if (fieldClass == null) {
                    continue;
                }
                parametersVisited++;
                ParameterClassAudit audit = classes.computeIfAbsent(fieldClass.getName(), k -> new ParameterClassAudit(fieldClass));
                audit.usages.add(info.getId() + ":" + key);
                // Content classes of optional and list parameters: what the
                // plain content value must look like
                try {
                    Object value = access.get(Object.class);
                    if (value instanceof JIPipeOptionalParameter<?> optional) {
                        audit.contentClasses.add(String.valueOf(optional.getContentClass().getName()));
                    } else if (value instanceof JIPipeListParameter<?> list) {
                        audit.contentClasses.add(String.valueOf(list.getContentClass().getName()));
                    }
                } catch (Exception ignored) {
                    // An unreadable parameter still counts as a usage
                }
            }
        }

        var root = JsonUtils.getObjectMapper().createObjectNode();
        root.put("nodesVisited", nodesVisited);
        root.put("parametersVisited", parametersVisited);
        var entries = root.putObject("classes");
        for (ParameterClassAudit audit : classes.values()) {
            var entry = entries.putObject(audit.className);
            entry.put("simpleName", audit.fieldClass.getSimpleName());
            entry.put("category", audit.category());
            entry.put("documented", audit.isDocumented());
            String contract = audit.isDocumented() ? StringUtils.orElse(InfoOperations.findParameterTypeDocs(audit.fieldClass), "") : "";
            entry.put("contractText", contract.length() > 300 ? contract.substring(0, 300) + "..." : contract);
            var content = entry.putArray("contentClasses");
            audit.contentClasses.stream().sorted().forEach(content::add);
            entry.put("usageCount", audit.usages.size());
            var samples = entry.putArray("sampleUsages");
            audit.usages.stream().sorted().limit(8).forEach(samples::add);
        }
        Path target = Paths.get(AUDIT_PATH);
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.writeString(target, root.toPrettyString(), StandardCharsets.UTF_8);
        System.out.println("AUDITED " + nodesVisited + " nodes, " + parametersVisited
                + " parameters, " + classes.size() + " distinct parameter classes -> " + target);
    }

    /**
     * Mutable per-class accumulator (the collections are filled through
     * computeIfAbsent, so a record cannot carry them).
     */
    private static final class ParameterClassAudit {
        final Class<?> fieldClass;
        final String className;
        final Set<String> usages = new LinkedHashSet<>();
        final Set<String> contentClasses = new LinkedHashSet<>();

        ParameterClassAudit(Class<?> fieldClass) {
            this.fieldClass = fieldClass;
            this.className = fieldClass.getName();
        }

        boolean isDocumented() {
            return !StringUtils.isNullOrEmpty(DocumentationUtils.getDocumentationDescription(fieldClass));
        }

        String category() {
            if (fieldClass.isEnum()) {
                return "enum";
            }
            String name = fieldClass.getName();
            if (fieldClass.isPrimitive() || name.startsWith("java.lang.")
                    || name.equals("java.awt.Color") || name.equals("java.nio.file.Path") || name.equals("java.io.File")) {
                return "primitive";
            }
            if (JIPipeOptionalParameter.class.isAssignableFrom(fieldClass)) {
                return "optional";
            }
            if (JIPipeListParameter.class.isAssignableFrom(fieldClass)) {
                return "list";
            }
            if (JIPipeExpressionParameter.class.isAssignableFrom(fieldClass)) {
                return "expression";
            }
            return "other";
        }
    }
}
