package com.blanketrun.exception;

import java.time.Instant;

/**
 * Standardized JSON error payload returned by {@link GlobalExceptionHandler}.
 */
public class ApiErrorResponse {

    private final String timestamp;
    private final int status;
    private final String error;
    private final String code;
    private final String message;
    private final String path;

    public ApiErrorResponse(
            int status,
            String error,
            String code,
            String message,
            String path) {
        this.timestamp = Instant.now().toString();
        this.status = status;
        this.error = error;
        this.code = code;
        this.message = message;
        this.path = path;
    }

    public String getTimestamp() {
        return timestamp;
    }

    public int getStatus() {
        return status;
    }

    public String getError() {
        return error;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public String getPath() {
        return path;
    }
}
