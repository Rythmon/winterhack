package com.blanketrun.controller;

import com.blanketrun.config.DynamoDbProperties;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;

/**
 * Smoke-test endpoint verifying application and DynamoDB connectivity.
 */
@RestController
public class HealthController {

    private final DynamoDbClient dynamoDbClient;
    private final DynamoDbProperties properties;

    public HealthController(DynamoDbClient dynamoDbClient, DynamoDbProperties properties) {
        this.dynamoDbClient = dynamoDbClient;
        this.properties = properties;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("service", "blanket-run-api");
        try {
            String tableName = properties.getDynamodb().getTables().getCollectionPoints();
            DescribeTableResponse response = dynamoDbClient.describeTable(
                    DescribeTableRequest.builder().tableName(tableName).build()
            );
            String tableStatus = response.table().tableStatusAsString();
            if ("ACTIVE".equals(tableStatus)) {
                body.put("status", "UP");
                return ResponseEntity.ok(body);
            }
            body.put("status", "DEGRADED");
            body.put("tableStatus", tableStatus);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
        } catch (Exception ex) {
            body.put("status", "DOWN");
            body.put("error", ex.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
        }
    }
}
