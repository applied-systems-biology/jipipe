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

import com.agentclientprotocol.sdk.spec.AcpSchema;

import java.util.List;

/**
 * The agent demands a login before a session can be opened: a
 * {@code session/new} or {@code session/load} call of the open ladder failed
 * with the ACP {@code authentication required} error (code {@code -32000}, or
 * the {@code data.authRequired} flag). Carries the auth methods the agent
 * advertised in its {@code initialize} answer, so the UI can offer them
 * (agent-type methods run through {@code session/authenticate}, terminal-type
 * methods by re-running the agent binary interactively).
 * <p>
 * Auth is not fallbackable: the session manager raises this exception instead
 * of running the re-injection fallback, and the panel answers it with the
 * login dialog followed by exactly one automatic retry open.
 */
public class AcpAuthenticationRequiredException extends RuntimeException {

    private final List<AcpSchema.AuthMethod> methods;

    /**
     * @param methods the auth methods the agent advertised, never null (empty
     *                when the agent advertised none)
     */
    public AcpAuthenticationRequiredException(List<AcpSchema.AuthMethod> methods) {
        this(methods, null);
    }

    /**
     * @param methods the auth methods the agent advertised, never null (empty
     *                when the agent advertised none)
     * @param cause   the protocol error that reported the missing login
     */
    public AcpAuthenticationRequiredException(List<AcpSchema.AuthMethod> methods, Throwable cause) {
        super("The agent requires a login before a session can be opened", cause);
        this.methods = methods == null ? List.of() : List.copyOf(methods);
    }

    /**
     * @return the auth methods the agent advertised, never null
     */
    public List<AcpSchema.AuthMethod> getMethods() {
        return methods;
    }
}
