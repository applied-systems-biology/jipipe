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

package org.hkijena.jipipe.plugins.parameters.api.collections;

import org.hkijena.jipipe.api.parameters.JIPipeParameterAccess;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.utils.json.JIPipePathMetadataStore;
import org.scijava.Priority;

import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Parameter access for one entry in {@link JIPipeListParameter}
 */
public class JIPipeListParameterItemParameterAccess<T> implements JIPipeParameterAccess {

    private final List<T> entryList;
    private final Class<T> entryType;
    private final int index;
    private final JIPipeParameterAccess parent;
    private JIPipePathMetadataStore metadata = new JIPipePathMetadataStore();

    /**
     * Creates a new instance
     *
     * @param parent    the parent access
     * @param entryList the list
     * @param entryType type of the content
     * @param index     the list entry index
     */
    public JIPipeListParameterItemParameterAccess(JIPipeParameterAccess parent, List<T> entryList, Class<T> entryType, int index) {
        this.entryList = entryList;
        this.entryType = entryType;
        this.index = index;
        this.parent = parent;
    }

    @Override
    public String getKey() {
        return parent.getKey() + "/" + index;
    }

    @Override
    public String getName() {
        return "Item #" + (index + 1);
    }

    @Override
    public String getDescription() {
        return "Item in the collection";
    }

    @Override
    public boolean isHidden() {
        return false;
    }

    @Override
    public boolean isImportant() {
        return false;
    }

    @Override
    public <T extends Annotation> T getAnnotationOfType(Class<T> klass) {
        return parent.getAnnotationOfType(klass);
    }

    @Override
    public <T extends Annotation> List<T> getAnnotationsOfType(Class<T> klass) {
        return parent.getAnnotationsOfType(klass);
    }

    @Override
    public Collection<Annotation> getAnnotations() {
        return parent.getAnnotations();
    }

    @Override
    public Class<?> getFieldClass() {
        return entryType;
    }

    @Override
    public <U> U get(Class<U> klass) {
        return (U) entryList.get(index);
    }

    @Override
    public <U> boolean set(U value) {
        T existing = entryList.get(index);
        if (existing != value && Objects.equals(existing, value)) {
            return true;
        }
        entryList.set(index, (T) value);

        // Notify the root collection that the list was modified.
        // Without this event, edits of entries do not reach change listeners
        // (e.g. settings sheets that persist on change), so they are lost on restart.
        JIPipeParameterCollection source = getSource();
        if (source != null) {
            source.getParameterChangedEventEmitter().emit(new JIPipeParameterCollection.ParameterChangedEvent(source, getKey()));
        }
        return true;
    }

    @Override
    public JIPipeParameterCollection getSource() {
        return parent.getSource();
    }

    @Override
    public double getPriority() {
        return Priority.NORMAL;
    }

    @Override
    public String getShortKey() {
        return getKey();
    }

    @Override
    public int getUIOrder() {
        return 0;
    }

    @Override
    public JIPipePathMetadataStore getMetadata() {
        return metadata;
    }

    public void setMetadata(JIPipePathMetadataStore metadata) {
        this.metadata = metadata;
    }
}
