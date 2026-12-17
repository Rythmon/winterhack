package com.blanketrun.exception;

/**
 * Thrown when available collection-point stock is insufficient for a claim.
 */
public class InsufficientStockException extends ConflictException {

    public InsufficientStockException(String message) {
        super(message);
    }

    public InsufficientStockException(String message, Throwable cause) {
        super(message, cause);
    }
}
