package com.blanketrun.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.lambda.model.InvokeRequest;
import software.amazon.awssdk.services.lambda.model.InvokeResponse;

import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.util.Map;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

@Service
public class OptimizerService {

    private final ObjectMapper objectMapper;
    private final String functionName;
    private final String region;
    private final String endpoint;
    private volatile LambdaClient lambdaClient;

    public OptimizerService(
            ObjectMapper objectMapper,
            @Value("${optimizer.function-name:BlanketRun-OptimizerLambda}") String functionName,
            @Value("${aws.region:ap-southeast-2}") String region,
            @Value("${optimizer.endpoint:}") String endpoint
    ) {
        this.objectMapper = objectMapper;
        this.functionName = functionName;
        this.region = region;
        this.endpoint = endpoint;
    }

    private LambdaClient client() {
        if (lambdaClient == null) {
            synchronized (this) {
                if (lambdaClient == null) {
                    var builder = LambdaClient.builder()
                            .region(Region.of(region))
                            .httpClient(UrlConnectionHttpClient.builder().build());
                    if (endpoint != null && !endpoint.isBlank()) {
                        builder.endpointOverride(URI.create(endpoint))
                                .credentialsProvider(StaticCredentialsProvider.create(
                                        AwsBasicCredentials.create("local", "local")));
                    }
                    lambdaClient = builder.build();
                }
            }
        }
        return lambdaClient;
    }

    public Map<String, Object> invokeOptimizer(Map<String, Object> payload) {
        try {
            String json = objectMapper.writeValueAsString(payload == null ? Map.of() : payload);
            InvokeResponse response = client().invoke(InvokeRequest.builder()
                    .functionName(functionName)
                    .payload(SdkBytes.fromUtf8String(json))
                    .build());

            String body = response.payload() != null
                    ? response.payload().asString(StandardCharsets.UTF_8)
                    : "{}";

            if (response.functionError() != null && !response.functionError().isBlank()) {
                throw new IllegalStateException("Optimizer Lambda failed (" + response.functionError() + "): " + body);
            }

            Map<String, Object> parsed = objectMapper.readValue(body, new TypeReference<>() {});
            if (parsed.containsKey("error")) {
                throw new IllegalArgumentException(String.valueOf(parsed.getOrDefault("message", parsed.get("error"))));
            }
            return parsed;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to invoke optimizer Lambda '" + functionName + "': " + e.getMessage(), e);
        }
    }
}
