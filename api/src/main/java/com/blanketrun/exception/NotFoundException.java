package com.blanketrun.exception;

import java.util.Map;

public class NotFoundException extends RuntimeException {
    private final Map<String, Object> details;

    public NotFoundException(String message, Map<String, Object> details) {
        super(message);
        this.details = details == null ? Map.of() : details;
    }

    public Map<String, Object> getDetails() { return details; }
}