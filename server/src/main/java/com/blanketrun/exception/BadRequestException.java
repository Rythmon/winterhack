package com.blanketrun.exception;

import java.util.Map;

public class BadRequestException extends RuntimeException {
    private final String code;
    private final Map<String, Object> details;

    public BadRequestException(String code, String message, Map<String, Object> details) {
        super(message);
        this.code = code;
        this.details = details == null ? Map.of() : details;
    }

    public String getCode() {
        return code;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
