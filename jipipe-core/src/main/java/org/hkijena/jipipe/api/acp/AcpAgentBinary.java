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

package org.hkijena.jipipe.api.acp;

/**
 * One platform entry of an agent's binary distribution: where to download
 * the archive from, the binary to run once it is extracted, and the archive's
 * SHA-256 hex digest (verified before extraction).
 *
 * @param archiveUrl the download URL of the platform archive
 * @param cmd        the binary to run, relative to the archive root
 *                   (e.g. {@code ./amp-acp}); the installer strips a leading
 *                   {@code ./}
 * @param sha256     the archive's SHA-256 hex digest
 */
public record AcpAgentBinary(String archiveUrl, String cmd, String sha256) {
}
