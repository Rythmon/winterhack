package com.blanketrun.exception;

/**
 * Thrown when a volunteer attempts to act on a claim owned by another volunteer.
 */
public class ClaimOwnershipException extends RuntimeException {

    public ClaimOwnershipException(String message) {
        super(message);
    }
}
