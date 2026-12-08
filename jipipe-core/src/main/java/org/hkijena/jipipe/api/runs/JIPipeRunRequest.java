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

package org.hkijena.jipipe.api.runs;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Immutable, client-visible description of a run. The semantics mirror the launcher's headless
 * {@code run} command exactly (which is the reference implementation for "what a run can be
 * told"), so a client can move between CLI and server without changing what it expresses.
 * <p>
 * The request deliberately contains no server or domain concepts: labels are opaque client
 * tags the server never interprets.
 */
public final class JIPipeRunRequest {

    private final JIPipeRunProjectSource project;
    private final Map<String, String> parameters;
    private final Map<String, String> userPaths;
    private final int numThreads;
    private final JIPipeRunStoreToDisk storeToDisk;
    private final Map<String, String> labels;
    private final List<JIPipeRunInputArtifact> inputs;

    private JIPipeRunRequest(Builder builder) {
        this.project = Objects.requireNonNull(builder.project, "project");
        if (builder.numThreads < 1) {
            throw new IllegalArgumentException("numThreads must be >= 1, got " + builder.numThreads);
        }
        this.numThreads = builder.numThreads;
        this.parameters = Map.copyOf(new TreeMap<>(builder.parameters));
        this.userPaths = Map.copyOf(new TreeMap<>(builder.userPaths));
        this.storeToDisk = builder.storeToDisk == null ? JIPipeRunStoreToDisk.NONE : builder.storeToDisk;
        this.labels = Map.copyOf(new TreeMap<>(builder.labels));
        this.inputs = List.copyOf(builder.inputs);
    }

    public static Builder builder(JIPipeRunProjectSource project) {
        return new Builder(project);
    }

    public JIPipeRunProjectSource getProject() {
        return project;
    }

    /**
     * @return overrides with key {@code "<nodeId>/<parameterId>"}; an empty node id addresses a global parameter
     */
    public Map<String, String> getParameters() {
        return parameters;
    }

    public Map<String, String> getUserPaths() {
        return userPaths;
    }

    public int getNumThreads() {
        return numThreads;
    }

    public JIPipeRunStoreToDisk getStoreToDisk() {
        return storeToDisk;
    }

    /**
     * @return opaque client tags echoed back in the job record; the server never interprets them
     */
    public Map<String, String> getLabels() {
        return labels;
    }

    public List<JIPipeRunInputArtifact> getInputs() {
        return inputs;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof JIPipeRunRequest that)) {
            return false;
        }
        return numThreads == that.numThreads
                && Objects.equals(project, that.project)
                && Objects.equals(parameters, that.parameters)
                && Objects.equals(userPaths, that.userPaths)
                && storeToDisk == that.storeToDisk
                && Objects.equals(labels, that.labels)
                && Objects.equals(inputs, that.inputs);
    }

    @Override
    public int hashCode() {
        return Objects.hash(project, parameters, userPaths, numThreads, storeToDisk, labels, inputs);
    }

    /**
     * Mutable builder; value semantics are frozen by {@link #build()}.
     */
    public static final class Builder {
        private final JIPipeRunProjectSource project;
        private final Map<String, String> parameters = new TreeMap<>();
        private final Map<String, String> userPaths = new TreeMap<>();
        private final Map<String, String> labels = new TreeMap<>();
        private final List<JIPipeRunInputArtifact> inputs = new java.util.ArrayList<>();
        private int numThreads = 1;
        private JIPipeRunStoreToDisk storeToDisk = JIPipeRunStoreToDisk.NONE;

        private Builder(JIPipeRunProjectSource project) {
            this.project = project;
        }

        public Builder parameter(String nodeIdAndParameterId, String jsonValue) {
            parameters.put(nodeIdAndParameterId, jsonValue);
            return this;
        }

        public Builder parameters(Map<String, String> overrides) {
            parameters.putAll(overrides);
            return this;
        }

        public Builder userPath(String name, String path) {
            userPaths.put(name, path);
            return this;
        }

        public Builder numThreads(int numThreads) {
            this.numThreads = numThreads;
            return this;
        }

        public Builder storeToDisk(JIPipeRunStoreToDisk storeToDisk) {
            this.storeToDisk = storeToDisk;
            return this;
        }

        public Builder label(String key, String value) {
            labels.put(key, value);
            return this;
        }

        public Builder input(JIPipeRunInputArtifact input) {
            inputs.add(input);
            return this;
        }

        public JIPipeRunRequest build() {
            return new JIPipeRunRequest(this);
        }
    }
}