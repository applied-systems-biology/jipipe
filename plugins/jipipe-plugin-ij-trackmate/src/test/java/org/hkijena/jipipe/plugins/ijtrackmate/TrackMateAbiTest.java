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

package org.hkijena.jipipe.plugins.ijtrackmate;

import fiji.plugin.trackmate.TrackMateFactoryBase;
import fiji.plugin.trackmate.detection.SpotDetectorFactory;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Guards the TrackMate ABI that this plugin's compiled code calls (work item: IDE run
 * NoSuchMethodError). JIPipe calls {@link SpotDetectorFactory#copy()} compiled against the
 * TrackMate 8.x API, where the method resolves to {@link TrackMateFactoryBase#copy()} with
 * return type {@code TrackMateFactoryBase}. TrackMate 7.x (which re-enters the dependency
 * graph at runtime scope through pom-fiji version management and was resolved by consumer
 * modules before the root-pom ABI pin) declares {@code copy()} with the return type
 * {@code SpotDetectorFactoryBase}, so a 7.x jar on the runtime classpath produces
 * {@code NoSuchMethodError} at {@code SpotDetectorNode.runIteration}.
 * <p>
 * If this test fails, the runtime classpath resolves a TrackMate that does not provide the
 * pinned 8.1.6 ABI: check the {@code sc.fiji:TrackMate} version management in the root pom.
 */
class TrackMateAbiTest {

    @Test
    void spotDetectorFactoryCopyResolvesToTheTrackMate8Abi() throws Exception {
        Method copy = SpotDetectorFactory.class.getMethod("copy");
        assertNotNull(copy);
        assertEquals(TrackMateFactoryBase.class, copy.getReturnType());
    }
}
