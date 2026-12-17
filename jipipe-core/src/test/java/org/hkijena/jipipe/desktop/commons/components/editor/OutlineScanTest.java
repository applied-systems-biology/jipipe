/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichweite-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OutlineScanTest {

    @Test
    void pythonOutlineFindsFunctionsAndClasses() {
        JIPipe.ensureInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.SCRIPT, "text/x-python", java.util.Set.of());
        area.setText(String.join("\n",
                "import numpy as np",
                "",
                "def measure(image):",
                "    return 0",
                "",
                "class Processor:",
                "    pass",
                "",
                "    def inner(self):",
                "        pass"));
        List<JIPipeDesktopCodeEditorOutline.Entry> entries = JIPipeDesktopCodeEditorOutline.scan(area, "text/x-python");
        assertEquals(3, entries.size());
        assertEquals("measure", entries.get(0).name());
        assertEquals(2, entries.get(0).line());
        assertEquals("Processor", entries.get(1).name());
        assertEquals("inner", entries.get(2).name());
    }

    @Test
    void otherLanguagesHaveTheirPatterns() {
        JIPipe.ensureInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.SCRIPT, "text/x-r", java.util.Set.of());
        area.setText("f <- function(x) {\n  return(x)\n}\n");
        List<JIPipeDesktopCodeEditorOutline.Entry> entries = JIPipeDesktopCodeEditorOutline.scan(area, "text/x-r");
        assertEquals(1, entries.size());
        assertEquals("f", entries.get(0).name());

        var openClArea = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.SCRIPT, "text/x-opencl-src", java.util.Set.of());
        openClArea.setText("__kernel void threshold(global int* image) {\n}\n");
        assertEquals(1, JIPipeDesktopCodeEditorOutline.scan(openClArea, "text/x-opencl-src").size());
        assertEquals("threshold", JIPipeDesktopCodeEditorOutline.scan(openClArea, "text/x-opencl-src").get(0).name());
    }

    @Test
    void unknownLanguagesHaveNoOutline() {
        assertFalse(JIPipeDesktopCodeEditorOutline.hasOutline("text/plain"));
        assertFalse(JIPipeDesktopCodeEditorOutline.hasOutline(null));
    }
}
