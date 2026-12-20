package com.blanketrun.config;

import com.blanketrun.client.AwsPythonLambdaInvoker;
import com.blanketrun.client.LocalRiePythonLambdaInvoker;
import com.blanketrun.client.PythonLambdaInvoker;
import com.blanketrun.exception.PythonLambdaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.lambda.LambdaClient;

import java.time.Duration;
import java.util.Map;

@Configuration
@EnableConfigurationProperties(PythonLambdaProperties.class)
public class PythonLambdaConfig {

    @Bean
    public PythonLambdaInvoker pythonLambdaInvoker(
            PythonLambdaProperties properties,
            ObjectMapper objectMapper,
            @Value("${aws.region:ap-south-1}") String region) {
        String mode = properties.getMode() == null ? "disabled" : properties.getMode().trim().toLowerCase();
        return switch (mode) {
            case "aws" -> {
                LambdaClient client = LambdaClient.builder()
                        .region(Region.of(region))
                        .httpClientBuilder(UrlConnectionHttpClient.builder()
                                .socketTimeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                                .connectionTimeout(Duration.ofSeconds(5)))
                        .build();
                yield new AwsPythonLambdaInvoker(client, properties, objectMapper);
            }
            case "rie" -> new LocalRiePythonLambdaInvoker(properties, objectMapper);
            default -> new DisabledPythonLambdaInvoker();
        };
    }

    private static final class DisabledPythonLambdaInvoker implements PythonLambdaInvoker {
        private JsonNode disabled() {
            throw new PythonLambdaException(
                    "LAMBDAS_DISABLED",
                    503,
                    "Python Lambda integration is disabled (blanketrun.lambdas.mode=disabled)",
                    Map.of());
        }

        @Override public JsonNode invokeOptimizer(Map<String, Object> payload) { return disabled(); }
        @Override public JsonNode invokeClusterAssigner(Map<String, Object> payload) { return disabled(); }
        @Override public JsonNode invokeBackorderSweeper(Map<String, Object> payload) { return disabled(); }
    }
}
