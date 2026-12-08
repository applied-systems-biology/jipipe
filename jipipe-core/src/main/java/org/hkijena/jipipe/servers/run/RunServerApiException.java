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

package org.hkijena.jipipe.servers.run;

/**
 * An API error with a stable machine-readable code (design 7.4). The transport maps the
 * code to an HTTP status; the code itself is part of the protocol contract.
 */
public class RunServerApiException extends RuntimeException {

    public enum Code {
        BAD_REQUEST,
        UNAUTHORIZED,
        NOT_FOUND,
        CONFLICT,
        UNPROCESSABLE,
        PAYLOAD_TOO_LARGE,
        UNAVAILABLE,
        INTERNAL
    }

    private final Code code;

    public RunServerApiException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public RunServerApiException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code getCode() {
        return code;
    }

    /**
     * @return the HTTP status for this code
     */
    public int getHttpStatus() {
        return switch (code) {
            case BAD_REQUEST -> 400;
            case UNAUTHORIZED -> 401;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
            case UNPROCESSABLE -> 422;
            case PAYLOAD_TOO_LARGE -> 413;
            case UNAVAILABLE -> 503;
            case INTERNAL -> 500;
        };
    }
}