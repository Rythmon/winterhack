package com.blanketrun.client;

import com.blanketrun.config.PythonLambdaProperties;
import com.blanketrun.exception.PythonLambdaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

public class LocalRiePythonLambdaInvoker implements PythonLambdaInvoker {

    private final HttpClient httpClient;
    private final PythonLambdaProperties properties;
    private final ObjectMapper objectMapper;

    public LocalRiePythonLambdaInvoker(PythonLambdaProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                .build();
    }

    @Override
    public JsonNode invokeOptimizer(Map<String, Object> payload) {
        return post("optimizer_lambda", properties.getOptimizerRieUrl(), payload);
    }

    @Override
    public JsonNode invokeClusterAssigner(Map<String, Object> payload) {
        return post("cluster_assigner_lambda", properties.getClusterAssignerRieUrl(), payload);
    }

    @Override
    public JsonNode invokeBackorderSweeper(Map<String, Object> payload) {
        return post("backorder_sweeper_lambda", properties.getBackorderSweeperRieUrl(), payload);
    }

    private JsonNode post(String targetName, String url, Map<String, Object> payload) {
        try {
            byte[] body = objectMapper.writeValueAsBytes(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new PythonLambdaException(
                        "LAMBDA_RIE_HTTP_ERROR",
                        502,
                        "Local Lambda RIE " + targetName + " returned HTTP " + response.statusCode(),
                        Map.of("target", targetName, "statusCode", response.statusCode()));
            }
            JsonNode node = objectMapper.readTree(response.body() == null || response.body().isBlank() ? "{}" : response.body());
            return PythonLambdaErrorMapper.unwrapOrThrow(targetName, node, objectMapper);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PythonLambdaException(
                    "LAMBDA_INVOKE_INTERRUPTED",
                    504,
                    "Interrupted invoking local Lambda " + targetName,
                    ex);
        } catch (IOException ex) {
            throw new PythonLambdaException(
                    "LAMBDA_UNAVAILABLE",
                    503,
                    "Unable to reach local Lambda " + targetName + " at " + url,
                    ex);
        }
    }
}
