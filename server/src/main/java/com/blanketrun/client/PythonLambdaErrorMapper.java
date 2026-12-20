package com.blanketrun.client;

import com.blanketrun.exception.PythonLambdaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

final class PythonLambdaErrorMapper {

    private PythonLambdaErrorMapper() {}

    static JsonNode unwrapOrThrow(String targetName, JsonNode node, ObjectMapper mapper) {
        if (node == null || node.isNull()) {
            return mapper.createObjectNode();
        }
        // Unwrap Lambda error envelope returned by our Python handlers (e.g., {"error": "...", "message": "..."})
        if (node.has("error") && node.get("error").isTextual()) {
            String errorCode = node.get("error").asText();
            String message = node.has("message") && node.get("message").isTextual()
                    ? node.get("message").asText()
                    : "Python Lambda returned error: " + errorCode;
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("target", targetName);
            if (node.has("rejectedFields")) {
                details.put("rejectedFields", mapper.convertValue(node.get("rejectedFields"), Object.class));
            }
            int httpStatus = switch (errorCode) {
                case "FORBIDDEN_RATE_OVERRIDE", "VALIDATION_ERROR", "UNSUPPORTED_ACTION" -> 400;
                case "SHELTER_NOT_FOUND" -> 404;
                default -> 502;
            };
            throw new PythonLambdaException(errorCode, httpStatus, message, details);
        }
        // Runtime error envelope from Lambda RIE ({"errorType": "...", "errorMessage": "..."})
        if (node.has("errorMessage") && node.has("errorType")) {
            throw new PythonLambdaException(
                    "LAMBDA_RUNTIME_ERROR",
                    502,
                    targetName + " error (" + node.get("errorType").asText() + "): " + node.get("errorMessage").asText(),
                    Map.of("target", targetName, "errorType", node.get("errorType").asText()));
        }
        return node;
    }
}
