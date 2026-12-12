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

package org.hkijena.jipipe.plugins.imagejdatatypes.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests for {@link ImageJUtils#d2s(double)}: floating point artifacts must not leak
 * into display strings (issue #1222), while meaningful precision is retained.
 */
public class ImageJUtilsD2sTest {

    @Test
    public void floatingPointArtifactsAreRemoved() {
        assertEquals("15", ImageJUtils.d2s(15.000008));
        assertEquals("5", ImageJUtils.d2s(5.000002666));
        assertEquals("15", ImageJUtils.d2s(3 * 5.000002666));
        assertEquals("0.3", ImageJUtils.d2s(0.30000000000000004));
    }

    @Test
    public void meaningfulPrecisionIsRetained() {
        assertEquals("0.108", ImageJUtils.d2s(0.108));
        assertEquals("0.5", ImageJUtils.d2s(0.5));
        assertEquals("123.4568", ImageJUtils.d2s(123.456789));
    }

    @Test
    public void trailingZerosAreTrimmed() {
        assertEquals("15", ImageJUtils.d2s(15.0));
        assertEquals("3", ImageJUtils.d2s(3.0));
        assertEquals("100", ImageJUtils.d2s(100.0));
        assertEquals("0", ImageJUtils.d2s(0.0));
    }

    @Test
    public void tinyValuesUseScientificNotation() {
        assertEquals("4E-4", ImageJUtils.d2s(0.0004));
        assertEquals("2.5E-8", ImageJUtils.d2s(0.000000025));
    }

    @Test
    public void specialValuesPassThrough() {
        assertEquals("NaN", ImageJUtils.d2s(Double.NaN));
        assertEquals("Infinity", ImageJUtils.d2s(Double.POSITIVE_INFINITY));
        assertEquals("-Infinity", ImageJUtils.d2s(Double.NEGATIVE_INFINITY));
    }
}
