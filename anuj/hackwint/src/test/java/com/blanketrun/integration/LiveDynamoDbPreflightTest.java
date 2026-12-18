package com.blanketrun.integration;

import com.blanketrun.config.DynamoDbProperties;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndexDescription;
import software.amazon.awssdk.services.dynamodb.model.IndexStatus;
import software.amazon.awssdk.services.dynamodb.model.StreamViewType;
import software.amazon.awssdk.services.dynamodb.model.TableDescription;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Read-only preflight verification against the live AWS DynamoDB tables in ap-southeast-2.
 *
 * <p>Opt-in only: skipped during ordinary {@code ./mvnw test}.
 * Run with:
 * {@code ./mvnw test -Dgroups=aws-preflight -Daws.preflight.tests=true -Dspring.profiles.active=local}
 */
@Tag("aws-preflight")
@EnabledIfSystemProperty(named = "aws.preflight.tests", matches = "true")
@SpringBootTest(properties = "aws.dynamodb.expiry.enabled=false")
@ActiveProfiles("local")
class LiveDynamoDbPreflightTest {

    private static final String EXPECTED_ACCOUNT_ID = "902785551026";
    private static final String EXPECTED_REGION = "ap-southeast-2";

    @Autowired
    private DynamoDbClient dynamoDbClient;

    @Autowired
    private DynamoDbProperties dynamoDbProperties;

    @Test
    void verifyAwsProjectRegionTablesGsisAndStreams() {
        assertEquals(EXPECTED_REGION, dynamoDbProperties.getRegion(), "Configured AWS region mismatch");

        DynamoDbProperties.Tables tables = dynamoDbProperties.getDynamodb().getTables();
        assertEquals("BlanketRun_CollectionPoints", tables.getCollectionPoints());
        assertEquals("BlanketRun_Stock", tables.getStock());
        assertEquals("BlanketRun_Shelters", tables.getShelters());
        assertEquals("BlanketRun_ShelterRequests", tables.getShelterRequests());
        assertEquals("BlanketRun_Claims", tables.getClaims());
        assertEquals("BlanketRun_StockLedger", tables.getStockLedger());

        List<String> expectedTables = List.of(
                tables.getCollectionPoints(),
                tables.getStock(),
                tables.getShelters(),
                tables.getShelterRequests(),
                tables.getClaims(),
                tables.getStockLedger()
        );

        for (String tableName : expectedTables) {
            TableDescription desc = describeTable(tableName);
            assertEquals(TableStatus.ACTIVE, desc.tableStatus(), "Table not ACTIVE: " + tableName);
            String expectedArnPrefix = "arn:aws:dynamodb:" + EXPECTED_REGION + ":" + EXPECTED_ACCOUNT_ID + ":table/" + tableName;
            assertEquals(expectedArnPrefix, desc.tableArn(), "Table ARN project/region mismatch for " + tableName);
        }

        // Verify BlanketRun_ShelterRequests GSI and Stream
        TableDescription shelterReqDesc = describeTable(tables.getShelterRequests());
        Map<String, IndexStatus> shelterReqGsis = toGsiStatusMap(shelterReqDesc);
        assertEquals(IndexStatus.ACTIVE, shelterReqGsis.get("status-index"), "status-index must be ACTIVE");
        assertNotNull(shelterReqDesc.streamSpecification(), "StreamSpecification must be present on ShelterRequests");
        assertTrue(Boolean.TRUE.equals(shelterReqDesc.streamSpecification().streamEnabled()),
                "DynamoDB Stream must be enabled on ShelterRequests");
        assertEquals(StreamViewType.NEW_AND_OLD_IMAGES, shelterReqDesc.streamSpecification().streamViewType(),
                "ShelterRequests stream view type must be NEW_AND_OLD_IMAGES");

        // Verify BlanketRun_Claims GSIs
        TableDescription claimsDesc = describeTable(tables.getClaims());
        Map<String, IndexStatus> claimsGsis = toGsiStatusMap(claimsDesc);
        assertEquals(IndexStatus.ACTIVE, claimsGsis.get("volunteerId-index"), "volunteerId-index must be ACTIVE");
        assertEquals(IndexStatus.ACTIVE, claimsGsis.get("active-expiry-index"), "active-expiry-index must be ACTIVE");
        assertEquals(IndexStatus.ACTIVE, claimsGsis.get("shelter-item-index"), "shelter-item-index must be ACTIVE");
    }

    private TableDescription describeTable(String tableName) {
        DescribeTableResponse response = dynamoDbClient.describeTable(
                DescribeTableRequest.builder().tableName(tableName).build()
        );
        return response.table();
    }

    private Map<String, IndexStatus> toGsiStatusMap(TableDescription tableDescription) {
        return tableDescription.globalSecondaryIndexes().stream()
                .collect(Collectors.toMap(
                        GlobalSecondaryIndexDescription::indexName,
                        GlobalSecondaryIndexDescription::indexStatus
                ));
    }
}
