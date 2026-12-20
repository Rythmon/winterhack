package com.blanketrun.client;

import com.blanketrun.config.PythonLambdaProperties;
import com.blanketrun.exception.PythonLambdaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.lambda.model.InvocationType;
import software.amazon.awssdk.services.lambda.model.InvokeRequest;
import software.amazon.awssdk.services.lambda.model.InvokeResponse;

import java.io.IOException;
import java.util.Map;

public class AwsPythonLambdaInvoker implements PythonLambdaInvoker {

    private final LambdaClient lambdaClient;
    private final PythonLambdaProperties properties;
    private final ObjectMapper objectMapper;

    public AwsPythonLambdaInvoker(
            LambdaClient lambdaClient,
            PythonLambdaProperties properties,
            ObjectMapper objectMapper) {
        this.lambdaClient = lambdaClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public JsonNode invokeOptimizer(Map<String, Object> payload) {
        return invoke(properties.getOptimizerFunctionName(), payload);
    }

    @Override
    public JsonNode invokeClusterAssigner(Map<String, Object> payload) {
        return invoke(properties.getClusterAssignerFunctionName(), payload);
    }

    @Override
    public JsonNode invokeBackorderSweeper(Map<String, Object> payload) {
        return invoke(properties.getBackorderSweeperFunctionName(), payload);
    }

    private JsonNode invoke(String functionName, Map<String, Object> payload) {
        try {
            byte[] body = objectMapper.writeValueAsBytes(payload);
            InvokeResponse response = lambdaClient.invoke(InvokeRequest.builder()
                    .functionName(functionName)
                    .invocationType(InvocationType.REQUEST_RESPONSE)
                    .payload(SdkBytes.fromByteArray(body))
                    .build());

            String rawJson = response.payload() == null ? "{}" : response.payload().asUtf8String();
            JsonNode node = objectMapper.readTree(rawJson);

            if (response.functionError() != null && !response.functionError().isBlank()) {
                throw new PythonLambdaException(
                        "LAMBDA_EXECUTION_ERROR",
                        502,
                        "Python Lambda " + functionName + " failed: " + response.functionError(),
                        Map.of("functionName", functionName, "functionError", response.functionError()));
            }
            return PythonLambdaErrorMapper.unwrapOrThrow(functionName, node, objectMapper);
        } catch (IOException ex) {
            throw new PythonLambdaException(
                    "LAMBDA_SERIALIZATION_ERROR",
                    502,
                    "Failed to serialize/parse payload for Lambda " + functionName,
                    ex);
        } catch (PythonLambdaException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new PythonLambdaException(
                    "LAMBDA_INVOKE_FAILED",
                    502,
                    "Failed to invoke Lambda " + functionName + ": " + ex.getMessage(),
                    ex);
        }
    }
}
