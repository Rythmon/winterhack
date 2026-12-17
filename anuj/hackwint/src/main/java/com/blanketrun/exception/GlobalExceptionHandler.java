package com.blanketrun.exception;

import javax.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps domain and validation exceptions to safe, consistent HTTP JSON responses
 * without exposing AWS SDK internals, ARNs, credentials, or stack traces.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler({
            IllegalArgumentException.class,
            HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class
    })
    public ResponseEntity<ApiErrorResponse> handleBadRequest(
            Exception ex,
            HttpServletRequest request) {
        String safeMessage = sanitizeMessage(ex.getMessage(), "Invalid request parameters");
        return buildResponse(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", safeMessage, request);
    }

    @ExceptionHandler(ClaimOwnershipException.class)
    public ResponseEntity<ApiErrorResponse> handleForbidden(
            ClaimOwnershipException ex,
            HttpServletRequest request) {
        String safeMessage = sanitizeMessage(ex.getMessage(), "Access denied");
        return buildResponse(HttpStatus.FORBIDDEN, "FORBIDDEN", safeMessage, request);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNotFound(
            ResourceNotFoundException ex,
            HttpServletRequest request) {
        String safeMessage = sanitizeMessage(ex.getMessage(), "Requested resource not found");
        return buildResponse(HttpStatus.NOT_FOUND, "NOT_FOUND", safeMessage, request);
    }

    @ExceptionHandler(InsufficientStockException.class)
    public ResponseEntity<ApiErrorResponse> handleInsufficientStock(
            InsufficientStockException ex,
            HttpServletRequest request) {
        String safeMessage = sanitizeMessage(ex.getMessage(), "Insufficient available stock");
        return buildResponse(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", safeMessage, request);
    }

    @ExceptionHandler(InvalidClaimStateException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidClaimState(
            InvalidClaimStateException ex,
            HttpServletRequest request) {
        String safeMessage = sanitizeMessage(ex.getMessage(), "Invalid claim state transition");
        return buildResponse(HttpStatus.CONFLICT, "INVALID_CLAIM_STATE", safeMessage, request);
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiErrorResponse> handleConflict(
            ConflictException ex,
            HttpServletRequest request) {
        String safeMessage = sanitizeMessage(ex.getMessage(), "Request conflict");
        return buildResponse(HttpStatus.CONFLICT, "CONFLICT", safeMessage, request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(
            Exception ex,
            HttpServletRequest request) {
        log.error("Unhandled exception on path={}: {}", request.getRequestURI(), ex.getMessage(), ex);
        return buildResponse(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "An unexpected internal error occurred",
                request
        );
    }

    private ResponseEntity<ApiErrorResponse> buildResponse(
            HttpStatus status,
            String code,
            String message,
            HttpServletRequest request) {
        ApiErrorResponse body = new ApiErrorResponse(
                status.value(),
                status.getReasonPhrase(),
                code,
                message,
                request.getRequestURI()
        );
        return ResponseEntity.status(status).body(body);
    }

    private String sanitizeMessage(String rawMessage, String fallback) {
        if (rawMessage == null || rawMessage.trim().isEmpty()) {
            return fallback;
        }
        String lower = rawMessage.toLowerCase();
        if (lower.contains("arn:aws:")
                || lower.contains("service: dynamodb")
                || lower.contains("status code:")
                || lower.contains("request id:")
                || lower.contains("aws_access_key")
                || lower.contains("aws_secret")) {
            return fallback;
        }
        return rawMessage;
    }
}
