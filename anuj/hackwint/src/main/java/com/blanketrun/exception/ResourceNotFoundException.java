package com.blanketrun.exception;

/**
 * Thrown when a requested DynamoDB entity does not exist
 * (typically mapped to HTTP 404 Not Found).
 */
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}
