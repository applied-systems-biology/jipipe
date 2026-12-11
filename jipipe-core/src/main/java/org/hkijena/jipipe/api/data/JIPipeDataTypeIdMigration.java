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

package org.hkijena.jipipe.api.data;

/**
 * Declares that saved projects referencing the data type id {@code fromId}
 * must load the data type {@code toId} instead. Migrations are registered by
 * plugins on {@link org.hkijena.jipipe.api.service.components.JIPipeDatatypesServiceComponent}
 * (usually via {@link org.hkijena.jipipe.JIPipeDefaultJavaPlugin#registerDatatypeMigration(String, String)})
 * and are applied when a graph is loaded from JSON: the {@code slot-data-type}
 * values of a migrated node's slot configuration are rewritten before the node
 * deserializes its slots (the slot info deserializer resolves the data type by
 * id and fails on unknown ids).
 * <p>
 * The rewrite is structural, so there is no per-value hook. A migration only
 * fires when {@code fromId} itself is not registered, and the resolution is
 * fail-safe: if {@code toId} is not registered, the original id is kept.
 */
public final class JIPipeDataTypeIdMigration {

    private final String fromId;
    private final String toId;

    private JIPipeDataTypeIdMigration(String fromId, String toId) {
        this.fromId = fromId;
        this.toId = toId;
    }

    /**
     * Creates a datatype id migration.
     *
     * @param fromId the legacy data type id as it is saved in projects
     * @param toId   the replacement data type id
     * @return the migration
     */
    public static JIPipeDataTypeIdMigration of(String fromId, String toId) {
        return new JIPipeDataTypeIdMigration(fromId, toId);
    }

    /**
     * @return the legacy data type id as it is saved in projects
     */
    public String getFromId() {
        return fromId;
    }

    /**
     * @return the replacement data type id
     */
    public String getToId() {
        return toId;
    }
}
