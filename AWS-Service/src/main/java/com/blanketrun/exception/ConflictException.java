package com.blanketrun.exception;

/**
 * Thrown when a DynamoDB conditional check or transaction conflict occurs
 * (typically mapped to HTTP 409 Conflict).
 */
public class ConflictException extends RuntimeException {

    public ConflictException(String message) {
        super(message);
    }

    public ConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
