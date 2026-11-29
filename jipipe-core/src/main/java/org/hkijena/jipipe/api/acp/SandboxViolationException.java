package org.hkijena.jipipe.api.acp;

/**
 * A file system access that the session's sandbox refused: the path fell
 * outside the root set (or the root could not be resolved).
 * <p>
 * This is a plain {@link RuntimeException} on purpose: the engine layer must
 * not depend on the ACP SDK. The ACP connection's file system handlers map
 * it to the JSON-RPC error the agent receives, using {@link #getCode()}
 * (invalid params, {@code -32602}).
 */
public class SandboxViolationException extends RuntimeException {
    /** The JSON-RPC error code the ACP layer answers with: invalid params. */
    private final int code;

    /**
     * Creates a violation with the given message and the invalid-params code.
     *
     * @param message a human readable description of the refused access
     */
    public SandboxViolationException(String message) {
        this(message, (Throwable) null, -32602);
    }

    /**
     * Creates a violation with the given message, cause and the invalid-params code.
     *
     * @param message a human readable description of the refused access
     * @param cause   the underlying failure, or null
     */
    public SandboxViolationException(String message, Throwable cause) {
        this(message, cause, -32602);
    }

    /**
     * Creates a violation with an explicit JSON-RPC error code.
     *
     * @param message a human readable description of the refused access
     * @param code    the JSON-RPC error code the ACP layer answers with
     */
    public SandboxViolationException(String message, int code) {
        this(message, null, code);
    }

    private SandboxViolationException(String message, Throwable cause, int code) {
        super(message, cause);
        this.code = code;
    }

    /**
     * @return the JSON-RPC error code, {@code -32602} unless constructed otherwise
     */
    public int getCode() {
        return code;
    }
}
