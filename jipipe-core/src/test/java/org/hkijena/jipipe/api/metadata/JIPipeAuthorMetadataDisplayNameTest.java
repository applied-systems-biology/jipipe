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

package org.hkijena.jipipe.api.metadata;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests for {@link JIPipeAuthorMetadata#getDisplayName()} (issue #1485):
 * unset names must never render as the string 'null'.
 */
public class JIPipeAuthorMetadataDisplayNameTest {

    @Test
    public void unsetNamesRenderAsEmptyString() {
        JIPipeAuthorMetadata author = new JIPipeAuthorMetadata();
        assertEquals("", author.getDisplayName());
    }

    @Test
    public void singleNameIsRendered() {
        JIPipeAuthorMetadata author = new JIPipeAuthorMetadata();
        author.setFirstName("Jane");
        assertEquals("Jane", author.getDisplayName());

        JIPipeAuthorMetadata author2 = new JIPipeAuthorMetadata();
        author2.setLastName("Doe");
        assertEquals("Doe", author2.getDisplayName());
    }

    @Test
    public void fullNamesAreSeparatedBySingleSpace() {
        JIPipeAuthorMetadata author = new JIPipeAuthorMetadata();
        author.setFirstName("Jane");
        author.setLastName("Doe");
        assertEquals("Jane Doe", author.getDisplayName());
    }

    @Test
    public void whitespaceIsTrimmed() {
        JIPipeAuthorMetadata author = new JIPipeAuthorMetadata();
        author.setFirstName("  Jane  ");
        author.setLastName("");
        assertEquals("Jane", author.getDisplayName());
    }
}
