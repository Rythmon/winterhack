package com.blanketrun.exception;

/**
 * Thrown when a claim transition is invalid for the claim's current status.
 */
public class InvalidClaimStateException extends ConflictException {

    public InvalidClaimStateException(String message) {
        super(message);
    }

    public InvalidClaimStateException(String message, Throwable cause) {
        super(message, cause);
    }
}
