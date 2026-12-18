package com.blanketrun.integration;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.InventoryItem;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.InventoryRepository;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;
import com.blanketrun.service.ClaimReviewService;
import com.blanketrun.service.ClaimTransactionService;
import com.blanketrun.service.InventoryService;
import com.blanketrun.service.ShelterRequestService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opt-in live end-to-end verification of DynamoDB Streams -> AWS Lambda
 * ({@code BlanketRun-ShelterRequestStreamProcessor}) -> {@code NEEDS_REVIEW} claim transitions.
 *
 * <p>Skipped during ordinary {@code ./mvnw test}.
 * Run with:
 * {@code ./mvnw test -Dgroups=aws-streams-e2e -Daws.streams.e2e.tests=true -Dspring.profiles.active=local}
 */
@Tag("aws-streams-e2e")
@EnabledIfSystemProperty(named = "aws.streams.e2e.tests", matches = "true")
@SpringBootTest(properties = "aws.dynamodb.expiry.enabled=false")
@ActiveProfiles("local")
class LiveDynamoDbStreamsLambdaIntegrationTest {

    private static final String EXPECTED_ACCOUNT_ID = "902785551026";
    private static final String EXPECTED_REGION = "ap-southeast-2";
    private static final String ITEM_BLANKET = "BLANKET";
    private static final Duration STREAM_POLL_TIMEOUT = Duration.ofSeconds(25);

    @Autowired
    private DynamoDbClient dynamoDbClient;

    @Autowired
    private DynamoDbProperties dynamoDbProperties;

    @Autowired
    private CollectionPointRepository collectionPointRepository;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private ShelterRepository shelterRepository;

    @Autowired
    private ShelterRequestRepository shelterRequestRepository;

    @Autowired
    private ClaimRepository claimRepository;

    @Autowired
    private StockLedgerRepository stockLedgerRepository;

    @Autowired
    private InventoryService inventoryService;

    @Autowired
    private ShelterRequestService shelterRequestService;

    @Autowired
    private ClaimTransactionService claimTransactionService;

    @Autowired
    private ClaimReviewService claimReviewService;

    private LiveTestDataManifest manifest;

    @BeforeEach
    void verifyAccountAndRegionAndInitManifest() {
        assertEquals(EXPECTED_REGION, dynamoDbProperties.getRegion());
        String claimsTable = dynamoDbProperties.getDynamodb().getTables().getClaims();
        DescribeTableResponse response = dynamoDbClient.describeTable(
                DescribeTableRequest.builder().tableName(claimsTable).build()
        );
        String expectedArn = "arn:aws:dynamodb:" + EXPECTED_REGION + ":" + EXPECTED_ACCOUNT_ID + ":table/" + claimsTable;
        assertEquals(expectedArn, response.table().tableArn());

        manifest = new LiveTestDataManifest(
                collectionPointRepository,
                inventoryRepository,
                shelterRepository,
                shelterRequestRepository,
                claimRepository,
                stockLedgerRepository
        );
    }

    @AfterEach
    void cleanupCreatedRecords() {
        if (manifest != null) {
            manifest.cleanup();
        }
    }

    @Test
    void closingShelterRequestTriggersLambdaNeedsReviewWithoutReleasingStock() throws Exception {
        CollectionPoint cp = manifest.createCollectionPoint("stm-cls");
        Shelter shelter = manifest.createShelter("stm-cls");
        String cpId = cp.getCpId();
        String shelterId = shelter.getShelterId();
        manifest.assertStockDoesNotExist(cpId, ITEM_BLANKET);
        manifest.assertShelterRequestDoesNotExist(shelterId, ITEM_BLANKET);

        String donEventId = manifest.uniqueEventId("stm-cls-don");
        manifest.trackStock(cpId, ITEM_BLANKET);
        manifest.trackLedgerEvent(cpId, "DONATION#" + donEventId);
        inventoryService.recordDonation(cpId, ITEM_BLANKET, 10, "Stream test seed", "coord-test", donEventId);

        manifest.trackShelterRequest(shelterId, ITEM_BLANKET);
        ShelterRequest req = shelterRequestService.upsertRequest(shelterId, ITEM_BLANKET, 5, null);

        String vol = manifest.uniqueVolunteerId("v1");
        Claim claim = claimTransactionService.createClaim(
                vol, cpId, shelterId, ITEM_BLANKET, 3,
                manifest.uniqueIdempotencyKey("stm-cls-1"), req.getVersion()
        );
        manifest.trackClaim(claim.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + claim.getClaimId());

        // Close request -> DynamoDB Stream -> Lambda -> Claim transitions to NEEDS_REVIEW
        shelterRequestService.closeRequest(shelterId, ITEM_BLANKET, req.getVersion());

        Claim updated = awaitClaimStatus(claim.getClaimId(), ClaimStatus.NEEDS_REVIEW);
        assertEquals(ClaimStatus.NEEDS_REVIEW, updated.getStatus());
        assertEquals(ClaimStatus.CLAIMED, updated.getPreviousStatus());
        assertNull(updated.getActiveExpiryPk());

        InventoryItem stock = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(7, stock.getAvailable());
        assertEquals(3, stock.getReserved());

        ShelterRequest reqAfter = shelterRequestRepository.findByIdConsistent(shelterId, ITEM_BLANKET).orElseThrow();
        assertEquals(ShelterRequest.STATUS_CLOSED, reqAfter.getStatus());
        assertEquals(3, reqAfter.getInTransit());
        assertEquals(0, reqAfter.getFulfilled());
        assertEquals(5, reqAfter.getNeeded());
    }

    @Test
    void negativeRemainingNeedTriggersQuantityAwareOldestFirstReviewAndSafeRetries() throws Exception {
        CollectionPoint cp = manifest.createCollectionPoint("stm-neg");
        Shelter shelter = manifest.createShelter("stm-neg");
        String cpId = cp.getCpId();
        String shelterId = shelter.getShelterId();
        manifest.assertStockDoesNotExist(cpId, ITEM_BLANKET);
        manifest.assertShelterRequestDoesNotExist(shelterId, ITEM_BLANKET);

        String donEventId = manifest.uniqueEventId("stm-neg-don");
        manifest.trackStock(cpId, ITEM_BLANKET);
        manifest.trackLedgerEvent(cpId, "DONATION#" + donEventId);
        inventoryService.recordDonation(cpId, ITEM_BLANKET, 15, "Stream neg test seed", "coord-test", donEventId);

        manifest.trackShelterRequest(shelterId, ITEM_BLANKET);
        ShelterRequest req = shelterRequestService.upsertRequest(shelterId, ITEM_BLANKET, 10, null);

        String vol1 = manifest.uniqueVolunteerId("v1");
        String vol2 = manifest.uniqueVolunteerId("v2");
        String vol3 = manifest.uniqueVolunteerId("v3");

        Claim c1 = claimTransactionService.createClaim(
                vol1, cpId, shelterId, ITEM_BLANKET, 3,
                manifest.uniqueIdempotencyKey("stm-neg-1"), req.getVersion()
        );
        manifest.trackClaim(c1.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + c1.getClaimId());
        Thread.sleep(25);

        Claim c2 = claimTransactionService.createClaim(
                vol2, cpId, shelterId, ITEM_BLANKET, 4,
                manifest.uniqueIdempotencyKey("stm-neg-2"), req.getVersion()
        );
        manifest.trackClaim(c2.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + c2.getClaimId());
        Thread.sleep(25);

        Claim c3 = claimTransactionService.createClaim(
                vol3, cpId, shelterId, ITEM_BLANKET, 2,
                manifest.uniqueIdempotencyKey("stm-neg-3"), req.getVersion()
        );
        manifest.trackClaim(c3.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + c3.getClaimId());

        // Lower needed from 10 to 4 -> inTransit=9 -> remainingNeed=-5 (excess=5).
        // Oldest-first quantity-aware selection flags c1 (3) + c2 (4) = 7 >= 5, leaving c3 (2) CLAIMED.
        shelterRequestService.upsertRequest(shelterId, ITEM_BLANKET, 4, req.getVersion());

        Claim c1After = awaitClaimStatus(c1.getClaimId(), ClaimStatus.NEEDS_REVIEW);
        Claim c2After = awaitClaimStatus(c2.getClaimId(), ClaimStatus.NEEDS_REVIEW);
        Claim c3After = claimRepository.findById(c3.getClaimId()).orElseThrow();

        assertEquals(ClaimStatus.NEEDS_REVIEW, c1After.getStatus());
        assertEquals(ClaimStatus.NEEDS_REVIEW, c2After.getStatus());
        assertEquals(ClaimStatus.CLAIMED, c3After.getStatus(), "Newest non-excess claim must remain CLAIMED");

        InventoryItem stock = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(6, stock.getAvailable());
        assertEquals(9, stock.getReserved());

        ShelterRequest reqAfter = shelterRequestRepository.findByIdConsistent(shelterId, ITEM_BLANKET).orElseThrow();
        assertEquals(9, reqAfter.getInTransit());
        assertEquals(-5, reqAfter.getRemainingNeed());
        assertEquals(ShelterRequest.STATUS_OPEN, reqAfter.getStatus());

        // Test C: Duplicate / retry reconciliation is harmless and flags 0 additional claims
        List<Claim> duplicatePass = claimReviewService.reconcileRequest(shelterId, ITEM_BLANKET, null);
        assertTrue(duplicatePass.isEmpty(), "Repeated reconciliation must not flag additional claims");
        assertEquals(ClaimStatus.CLAIMED, claimRepository.findById(c3.getClaimId()).orElseThrow().getStatus());
    }

    private Claim awaitClaimStatus(String claimId, ClaimStatus expectedStatus) throws InterruptedException {
        long deadline = System.currentTimeMillis() + STREAM_POLL_TIMEOUT.toMillis();
        Claim latest = null;
        while (System.currentTimeMillis() < deadline) {
            latest = claimRepository.findById(claimId).orElse(null);
            if (latest != null && latest.getStatus() == expectedStatus) {
                return latest;
            }
            Thread.sleep(500);
        }
        assertNotNullStatus(claimId, expectedStatus, latest);
        return latest;
    }

    private void assertNotNullStatus(String claimId, ClaimStatus expectedStatus, Claim latest) {
        ClaimStatus actual = latest != null ? latest.getStatus() : null;
        assertEquals(expectedStatus, actual,
                "Timed out waiting for Lambda stream processing on claimId=" + claimId);
    }
}
