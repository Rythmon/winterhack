package com.blanketrun.integration;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.exception.ClaimOwnershipException;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.InsufficientStockException;
import com.blanketrun.exception.InvalidClaimStateException;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.InventoryItem;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.StockLedgerEntry;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.InventoryRepository;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;
import com.blanketrun.service.ClaimExpiryScheduler;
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

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opt-in live AWS DynamoDB integration tests for Member 3's database and reliability layer.
 *
 * <p>Skipped during ordinary {@code ./mvnw test}.
 * Run with:
 * {@code ./mvnw test -Dgroups=aws-integration -Daws.integration.tests=true -Dspring.profiles.active=local}
 */
@Tag("aws-integration")
@EnabledIfSystemProperty(named = "aws.integration.tests", matches = "true")
@SpringBootTest(properties = "aws.dynamodb.expiry.enabled=false")
@ActiveProfiles("local")
class LiveDynamoDbIntegrationTest {

    private static final String EXPECTED_ACCOUNT_ID = "902785551026";
    private static final String EXPECTED_REGION = "ap-southeast-2";
    private static final String ITEM_BLANKET = "BLANKET";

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
    private ClaimExpiryScheduler claimExpiryScheduler;

    private LiveTestDataManifest manifest;
    private boolean workersTerminated = true;

    @BeforeEach
    void verifyAccountAndRegionAndInitManifest() {
        workersTerminated = true;
        assertEquals(EXPECTED_REGION, dynamoDbProperties.getRegion(),
                "Aborting live write test: region mismatch");

        String claimsTable = dynamoDbProperties.getDynamodb().getTables().getClaims();
        DescribeTableResponse response = dynamoDbClient.describeTable(
                DescribeTableRequest.builder().tableName(claimsTable).build()
        );
        String expectedArn = "arn:aws:dynamodb:" + EXPECTED_REGION + ":" + EXPECTED_ACCOUNT_ID + ":table/" + claimsTable;
        assertEquals(expectedArn, response.table().tableArn(),
                "Aborting live write test: AWS project/region ARN mismatch");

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
        LiveTestDataManifest.cleanupIfWorkersTerminated(manifest, workersTerminated);
    }

    @Test
    void donationLifecycleAndIdempotency() {
        CollectionPoint cp = manifest.createCollectionPoint("don");
        String cpId = cp.getCpId();
        manifest.assertStockDoesNotExist(cpId, ITEM_BLANKET);

        String eventId = manifest.uniqueEventId("don1");
        manifest.trackStock(cpId, ITEM_BLANKET);
        manifest.trackLedgerEvent(cpId, "DONATION#" + eventId);

        InventoryItem stock = inventoryService.recordDonation(
                cpId, ITEM_BLANKET, 10, "Initial donation", "coord-test", eventId
        );
        assertEquals(10, stock.getAvailable());
        assertEquals(0, stock.getReserved());
        assertEquals(0, stock.getDelivered());
        assertEquals(10, stock.getTotalDonated());

        StockLedgerEntry ledger = stockLedgerRepository.findById(cpId, "DONATION#" + eventId).orElseThrow();
        assertEquals("DONATION", ledger.getEventType());
        assertEquals(ITEM_BLANKET, ledger.getItemType());
        assertEquals(10, ledger.getQty());

        // Repeat same eventId with identical payload -> no double increment
        InventoryItem retryStock = inventoryService.recordDonation(
                cpId, ITEM_BLANKET, 10, "Initial donation", "coord-test", eventId
        );
        assertEquals(10, retryStock.getAvailable());
        assertEquals(10, retryStock.getTotalDonated());

        // Reuse same eventId with conflicting payload -> ConflictException & unchanged stock
        assertThrows(ConflictException.class, () ->
                inventoryService.recordDonation(cpId, ITEM_BLANKET, 5, "Initial donation", "coord-test", eventId)
        );
        InventoryItem afterConflict = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(10, afterConflict.getAvailable());
        assertEquals(10, afterConflict.getTotalDonated());
    }

    @Test
    void claimCreationAndIdempotentRetry() {
        CollectionPoint cp = manifest.createCollectionPoint("clm");
        Shelter shelter = manifest.createShelter("clm");
        String cpId = cp.getCpId();
        String shelterId = shelter.getShelterId();
        manifest.assertStockDoesNotExist(cpId, ITEM_BLANKET);
        manifest.assertShelterRequestDoesNotExist(shelterId, ITEM_BLANKET);

        String donEventId = manifest.uniqueEventId("clm-don");
        manifest.trackStock(cpId, ITEM_BLANKET);
        manifest.trackLedgerEvent(cpId, "DONATION#" + donEventId);
        inventoryService.recordDonation(cpId, ITEM_BLANKET, 10, "Seed stock", "coord-test", donEventId);

        manifest.trackShelterRequest(shelterId, ITEM_BLANKET);
        ShelterRequest req = shelterRequestService.upsertRequest(shelterId, ITEM_BLANKET, 8, null);

        String volunteerId = manifest.uniqueVolunteerId("v1");
        String idemKey = manifest.uniqueIdempotencyKey("k1");
        Claim created = claimTransactionService.createClaim(
                volunteerId, cpId, shelterId, ITEM_BLANKET, 3, idemKey, req.getVersion()
        );
        manifest.trackClaim(created.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + created.getClaimId());

        assertEquals(ClaimStatus.CLAIMED, created.getStatus());
        assertEquals(3, created.getQty());

        InventoryItem stockAfter = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(7, stockAfter.getAvailable());
        assertEquals(3, stockAfter.getReserved());

        ShelterRequest reqAfter = shelterRequestRepository.findByIdConsistent(shelterId, ITEM_BLANKET).orElseThrow();
        assertEquals(3, reqAfter.getInTransit());
        assertEquals(5, reqAfter.getRemainingNeed());

        StockLedgerEntry reserveLedger = stockLedgerRepository
                .findById(cpId, "RESERVE#" + created.getClaimId())
                .orElseThrow();
        assertEquals("RESERVE", reserveLedger.getEventType());
        assertEquals(3, reserveLedger.getQty());

        // Idempotent retry returns original claim without double reservation
        Claim retried = claimTransactionService.createClaim(
                volunteerId, cpId, shelterId, ITEM_BLANKET, 3, idemKey, req.getVersion()
        );
        assertEquals(created.getClaimId(), retried.getClaimId());

        InventoryItem stockAfterRetry = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(7, stockAfterRetry.getAvailable());
        assertEquals(3, stockAfterRetry.getReserved());
    }

    @Test
    void pickupAndDeliveryLifecycleAndGuards() {
        CollectionPoint cp = manifest.createCollectionPoint("pd");
        Shelter shelter = manifest.createShelter("pd");
        String cpId = cp.getCpId();
        String shelterId = shelter.getShelterId();
        manifest.assertStockDoesNotExist(cpId, ITEM_BLANKET);
        manifest.assertShelterRequestDoesNotExist(shelterId, ITEM_BLANKET);

        String donEventId = manifest.uniqueEventId("pd-don");
        manifest.trackStock(cpId, ITEM_BLANKET);
        manifest.trackLedgerEvent(cpId, "DONATION#" + donEventId);
        inventoryService.recordDonation(cpId, ITEM_BLANKET, 10, "Seed stock", "coord-test", donEventId);

        manifest.trackShelterRequest(shelterId, ITEM_BLANKET);
        ShelterRequest req = shelterRequestService.upsertRequest(shelterId, ITEM_BLANKET, 6, null);

        String volunteerId = manifest.uniqueVolunteerId("v1");
        String otherVolunteer = manifest.uniqueVolunteerId("v2");
        Claim claim = claimTransactionService.createClaim(
                volunteerId, cpId, shelterId, ITEM_BLANKET, 4,
                manifest.uniqueIdempotencyKey("pd1"), req.getVersion()
        );
        manifest.trackClaim(claim.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + claim.getClaimId());

        // Wrong volunteer cannot pick up
        assertThrows(ClaimOwnershipException.class, () ->
                claimTransactionService.pickupClaim(claim.getClaimId(), otherVolunteer)
        );

        // Cannot deliver before pickup
        assertThrows(InvalidClaimStateException.class, () ->
                claimTransactionService.deliverClaim(claim.getClaimId(), volunteerId)
        );

        // Expired claim cannot be picked up
        Claim expiredClaim = claimTransactionService.createClaim(
                volunteerId, cpId, shelterId, ITEM_BLANKET, 1,
                manifest.uniqueIdempotencyKey("pd-exp"), req.getVersion()
        );
        manifest.trackClaim(expiredClaim.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + expiredClaim.getClaimId());
        expiredClaim.setExpiresAt(Instant.now().getEpochSecond() - 60);
        claimRepository.saveForTest(expiredClaim);

        assertThrows(InvalidClaimStateException.class, () ->
                claimTransactionService.pickupClaim(expiredClaim.getClaimId(), volunteerId)
        );

        // Valid pickup and delivery on first claim
        Claim pickedUp = claimTransactionService.pickupClaim(claim.getClaimId(), volunteerId);
        assertEquals(ClaimStatus.PICKED_UP, pickedUp.getStatus());
        assertNotNull(pickedUp.getPickedUpAt());

        manifest.trackLedgerEvent(cpId, "DELIVER#" + claim.getClaimId());
        Claim delivered = claimTransactionService.deliverClaim(claim.getClaimId(), volunteerId);
        assertEquals(ClaimStatus.DELIVERED, delivered.getStatus());
        assertNotNull(delivered.getDeliveredAt());

        InventoryItem stockAfter = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(5, stockAfter.getAvailable());
        assertEquals(1, stockAfter.getReserved()); // from expiredClaim still reserved
        assertEquals(4, stockAfter.getDelivered());

        ShelterRequest reqAfter = shelterRequestRepository.findByIdConsistent(shelterId, ITEM_BLANKET).orElseThrow();
        assertEquals(4, reqAfter.getFulfilled());
        assertEquals(1, reqAfter.getInTransit());
        assertEquals(1, reqAfter.getRemainingNeed());
        assertEquals(2, reqAfter.getUnfulfilled());
        assertEquals("OPEN", reqAfter.getStatus());

        StockLedgerEntry deliverLedger = stockLedgerRepository
                .findById(cpId, "DELIVER#" + claim.getClaimId())
                .orElseThrow();
        assertEquals("DELIVER", deliverLedger.getEventType());
        assertEquals(4, deliverLedger.getQty());
    }

    @Test
    void cancellationAndExpirySingleRelease() {
        CollectionPoint cp = manifest.createCollectionPoint("ce");
        Shelter shelter = manifest.createShelter("ce");
        String cpId = cp.getCpId();
        String shelterId = shelter.getShelterId();
        manifest.assertStockDoesNotExist(cpId, ITEM_BLANKET);
        manifest.assertShelterRequestDoesNotExist(shelterId, ITEM_BLANKET);

        String donEventId = manifest.uniqueEventId("ce-don");
        manifest.trackStock(cpId, ITEM_BLANKET);
        manifest.trackLedgerEvent(cpId, "DONATION#" + donEventId);
        inventoryService.recordDonation(cpId, ITEM_BLANKET, 10, "Seed stock", "coord-test", donEventId);

        manifest.trackShelterRequest(shelterId, ITEM_BLANKET);
        ShelterRequest req = shelterRequestService.upsertRequest(shelterId, ITEM_BLANKET, 5, null);

        String volunteerId = manifest.uniqueVolunteerId("v1");

        // Cancel flow
        Claim toCancel = claimTransactionService.createClaim(
                volunteerId, cpId, shelterId, ITEM_BLANKET, 3,
                manifest.uniqueIdempotencyKey("ce-cancel"), req.getVersion()
        );
        manifest.trackClaim(toCancel.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + toCancel.getClaimId());
        manifest.trackLedgerEvent(cpId, "CANCEL#" + toCancel.getClaimId());

        Claim cancelled = claimTransactionService.cancelClaim(toCancel.getClaimId(), volunteerId);
        assertEquals(ClaimStatus.CANCELLED, cancelled.getStatus());
        assertNull(cancelled.getActiveExpiryPk());

        // Duplicate cancel is idempotent without double release
        Claim duplicateCancel = claimTransactionService.cancelClaim(toCancel.getClaimId(), volunteerId);
        assertEquals(toCancel.getClaimId(), duplicateCancel.getClaimId());
        assertEquals(ClaimStatus.CANCELLED, duplicateCancel.getStatus());
        assertNull(duplicateCancel.getActiveExpiryPk());

        InventoryItem stockAfterCancel = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(10, stockAfterCancel.getAvailable());
        assertEquals(0, stockAfterCancel.getReserved());

        ShelterRequest reqAfterCancel = shelterRequestRepository
                .findByIdConsistent(shelterId, ITEM_BLANKET).orElseThrow();
        assertEquals(0, reqAfterCancel.getInTransit());
        assertEquals(5, reqAfterCancel.getRemainingNeed());

        StockLedgerEntry cancelLedger = stockLedgerRepository
                .findById(cpId, "CANCEL#" + toCancel.getClaimId())
                .orElseThrow();
        assertEquals("CANCEL", cancelLedger.getEventType());
        assertEquals(3, cancelLedger.getQty());

        // Expiry flow
        Claim toExpire = claimTransactionService.createClaim(
                volunteerId, cpId, shelterId, ITEM_BLANKET, 2,
                manifest.uniqueIdempotencyKey("ce-expire"), req.getVersion()
        );
        manifest.trackClaim(toExpire.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + toExpire.getClaimId());
        manifest.trackLedgerEvent(cpId, "EXPIRE#" + toExpire.getClaimId());

        ShelterRequest reqBeforeExpire = shelterRequestRepository
                .findByIdConsistent(shelterId, ITEM_BLANKET).orElseThrow();
        assertEquals(2, reqBeforeExpire.getInTransit());
        assertEquals(3, reqBeforeExpire.getRemainingNeed());

        toExpire.setExpiresAt(Instant.now().getEpochSecond() - 120);
        claimRepository.saveForTest(toExpire);

        int expiredFirstRun = claimExpiryScheduler.expireStaleClaims(Instant.now().getEpochSecond());
        assertTrue(expiredFirstRun >= 1, "Expected at least the test claim to expire");

        Claim expired = claimRepository.findById(toExpire.getClaimId()).orElseThrow();
        assertEquals(ClaimStatus.EXPIRED, expired.getStatus());
        assertNull(expired.getActiveExpiryPk());

        InventoryItem stockAfterExpire = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(10, stockAfterExpire.getAvailable());
        assertEquals(0, stockAfterExpire.getReserved());

        ShelterRequest reqAfterExpire = shelterRequestRepository
                .findByIdConsistent(shelterId, ITEM_BLANKET).orElseThrow();
        assertEquals(0, reqAfterExpire.getInTransit());
        assertEquals(5, reqAfterExpire.getRemainingNeed());

        StockLedgerEntry expireLedger = stockLedgerRepository
                .findById(cpId, "EXPIRE#" + toExpire.getClaimId())
                .orElseThrow();
        assertEquals("EXPIRE", expireLedger.getEventType());
        assertEquals(2, expireLedger.getQty());

        // Second scheduler run must not release again
        int expiredSecondRun = claimExpiryScheduler.expireStaleClaims(Instant.now().getEpochSecond());
        assertEquals(0, expiredSecondRun, "Repeated expiry run must not re-expire claims");

        InventoryItem stockAfterSecondExpire = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(10, stockAfterSecondExpire.getAvailable());
        assertEquals(0, stockAfterSecondExpire.getReserved());

        ShelterRequest reqAfterSecondExpire = shelterRequestRepository
                .findByIdConsistent(shelterId, ITEM_BLANKET).orElseThrow();
        assertEquals(0, reqAfterSecondExpire.getInTransit());
        assertEquals(5, reqAfterSecondExpire.getRemainingNeed());
    }

    @Test
    void rerouteClaimBetweenShelters() {
        CollectionPoint cp = manifest.createCollectionPoint("rr");
        Shelter shelterA = manifest.createShelter("rr-a");
        Shelter shelterB = manifest.createShelter("rr-b");
        String cpId = cp.getCpId();
        manifest.assertStockDoesNotExist(cpId, ITEM_BLANKET);
        manifest.assertShelterRequestDoesNotExist(shelterA.getShelterId(), ITEM_BLANKET);
        manifest.assertShelterRequestDoesNotExist(shelterB.getShelterId(), ITEM_BLANKET);

        String donEventId = manifest.uniqueEventId("rr-don");
        manifest.trackStock(cpId, ITEM_BLANKET);
        manifest.trackLedgerEvent(cpId, "DONATION#" + donEventId);
        inventoryService.recordDonation(cpId, ITEM_BLANKET, 10, "Seed stock", "coord-test", donEventId);

        manifest.trackShelterRequest(shelterA.getShelterId(), ITEM_BLANKET);
        ShelterRequest reqA = shelterRequestService.upsertRequest(shelterA.getShelterId(), ITEM_BLANKET, 6, null);

        manifest.trackShelterRequest(shelterB.getShelterId(), ITEM_BLANKET);
        shelterRequestService.upsertRequest(shelterB.getShelterId(), ITEM_BLANKET, 6, null);

        String volunteerId = manifest.uniqueVolunteerId("v1");
        Claim claim = claimTransactionService.createClaim(
                volunteerId, cpId, shelterA.getShelterId(), ITEM_BLANKET, 4,
                manifest.uniqueIdempotencyKey("rr1"), reqA.getVersion()
        );
        manifest.trackClaim(claim.getClaimId());
        manifest.trackLedgerEvent(cpId, "RESERVE#" + claim.getClaimId());

        Claim rerouted = claimTransactionService.rerouteClaim(claim.getClaimId(), shelterB.getShelterId(), volunteerId);
        assertEquals(shelterB.getShelterId(), rerouted.getShelterId());
        assertEquals(shelterB.getShelterId() + "#" + ITEM_BLANKET, rerouted.getShelterItemKey());
        assertEquals(ClaimStatus.CLAIMED, rerouted.getStatus());

        ShelterRequest reqAAfter = shelterRequestRepository
                .findByIdConsistent(shelterA.getShelterId(), ITEM_BLANKET).orElseThrow();
        assertEquals(0, reqAAfter.getInTransit());
        assertEquals(6, reqAAfter.getRemainingNeed());

        ShelterRequest reqBAfter = shelterRequestRepository
                .findByIdConsistent(shelterB.getShelterId(), ITEM_BLANKET).orElseThrow();
        assertEquals(4, reqBAfter.getInTransit());
        assertEquals(2, reqBAfter.getRemainingNeed());

        InventoryItem stockAfter = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
        assertEquals(6, stockAfter.getAvailable());
        assertEquals(4, stockAfter.getReserved());

        assertTrue(stockLedgerRepository.findById(cpId, "REROUTE#" + claim.getClaimId()).isEmpty());
    }

    @Test
    void concurrentClaimsAndConcurrentDeliveries() throws Exception {
        // Part A: 10 blankets, concurrent 7 vs 6 claims -> at most 1 succeeds and available >= 0
        CollectionPoint cp = manifest.createCollectionPoint("conc");
        Shelter shelter = manifest.createShelter("conc");
        String cpId = cp.getCpId();
        String shelterId = shelter.getShelterId();
        manifest.assertStockDoesNotExist(cpId, ITEM_BLANKET);
        manifest.assertShelterRequestDoesNotExist(shelterId, ITEM_BLANKET);

        String donEventId = manifest.uniqueEventId("conc-don");
        manifest.trackStock(cpId, ITEM_BLANKET);
        manifest.trackLedgerEvent(cpId, "DONATION#" + donEventId);
        inventoryService.recordDonation(cpId, ITEM_BLANKET, 10, "Seed stock", "coord-test", donEventId);

        manifest.trackShelterRequest(shelterId, ITEM_BLANKET);
        ShelterRequest req = shelterRequestService.upsertRequest(shelterId, ITEM_BLANKET, 20, null);

        String volA = manifest.uniqueVolunteerId("concA");
        String volB = manifest.uniqueVolunteerId("concB");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<?>> submittedFutures = new ArrayList<>();
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);

            Callable<Claim> task7 = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return claimTransactionService.createClaim(
                        volA, cpId, shelterId, ITEM_BLANKET, 7,
                        manifest.uniqueIdempotencyKey("conc7"), req.getVersion()
                );
            };
            Callable<Claim> task6 = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return claimTransactionService.createClaim(
                        volB, cpId, shelterId, ITEM_BLANKET, 6,
                        manifest.uniqueIdempotencyKey("conc6"), req.getVersion()
                );
            };

            Future<Claim> f7 = pool.submit(task7);
            Future<Claim> f6 = pool.submit(task6);
            submittedFutures.add(f7);
            submittedFutures.add(f6);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            int succeeded = 0;
            int failed = 0;
            for (Future<Claim> f : List.of(f7, f6)) {
                try {
                    Claim c = f.get(15, TimeUnit.SECONDS);
                    manifest.trackClaim(c.getClaimId());
                    manifest.trackLedgerEvent(cpId, "RESERVE#" + c.getClaimId());
                    succeeded++;
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    assertTrue(cause instanceof InsufficientStockException || cause instanceof ConflictException,
                            "Unexpected exception during concurrent claim race: " + cause);
                    failed++;
                }
            }
            assertEquals(1, succeeded, "Exactly one of 7 vs 6 claims should succeed");
            assertEquals(1, failed, "Exactly one of 7 vs 6 claims should fail");

            InventoryItem stockAfterRace = inventoryRepository.findById(cpId, ITEM_BLANKET).orElseThrow();
            assertTrue(stockAfterRace.getAvailable() >= 0, "Available stock must never become negative");
            assertEquals(10, stockAfterRace.getAvailable() + stockAfterRace.getReserved());

            // Part B: Two separate deliveries against the same shelter request -> bounded retries succeed cleanly
            CollectionPoint cp2 = manifest.createCollectionPoint("conc-del");
            Shelter shelter2 = manifest.createShelter("conc-del");
            String cp2Id = cp2.getCpId();
            String sh2Id = shelter2.getShelterId();
            manifest.assertStockDoesNotExist(cp2Id, ITEM_BLANKET);
            manifest.assertShelterRequestDoesNotExist(sh2Id, ITEM_BLANKET);

            String don2EventId = manifest.uniqueEventId("conc-del-don");
            manifest.trackStock(cp2Id, ITEM_BLANKET);
            manifest.trackLedgerEvent(cp2Id, "DONATION#" + don2EventId);
            inventoryService.recordDonation(cp2Id, ITEM_BLANKET, 10, "Seed stock", "coord-test", don2EventId);

            manifest.trackShelterRequest(sh2Id, ITEM_BLANKET);
            ShelterRequest req2 = shelterRequestService.upsertRequest(sh2Id, ITEM_BLANKET, 10, null);

            Claim c1 = claimTransactionService.createClaim(
                    volA, cp2Id, sh2Id, ITEM_BLANKET, 3,
                    manifest.uniqueIdempotencyKey("cdel1"), req2.getVersion()
            );
            manifest.trackClaim(c1.getClaimId());
            manifest.trackLedgerEvent(cp2Id, "RESERVE#" + c1.getClaimId());
            manifest.trackLedgerEvent(cp2Id, "DELIVER#" + c1.getClaimId());

            Claim c2 = claimTransactionService.createClaim(
                    volB, cp2Id, sh2Id, ITEM_BLANKET, 4,
                    manifest.uniqueIdempotencyKey("cdel2"), req2.getVersion()
            );
            manifest.trackClaim(c2.getClaimId());
            manifest.trackLedgerEvent(cp2Id, "RESERVE#" + c2.getClaimId());
            manifest.trackLedgerEvent(cp2Id, "DELIVER#" + c2.getClaimId());

            claimTransactionService.pickupClaim(c1.getClaimId(), volA);
            claimTransactionService.pickupClaim(c2.getClaimId(), volB);

            CountDownLatch delReady = new CountDownLatch(2);
            CountDownLatch delStart = new CountDownLatch(1);
            List<Future<Claim>> delFutures = new ArrayList<>();
            for (Claim c : List.of(c1, c2)) {
                Future<Claim> df = pool.submit(() -> {
                    delReady.countDown();
                    delStart.await(5, TimeUnit.SECONDS);
                    return claimTransactionService.deliverClaim(c.getClaimId(), c.getVolunteerId());
                });
                delFutures.add(df);
                submittedFutures.add(df);
            }
            assertTrue(delReady.await(5, TimeUnit.SECONDS));
            delStart.countDown();

            for (Future<Claim> df : delFutures) {
                Claim delivered = df.get(15, TimeUnit.SECONDS);
                assertEquals(ClaimStatus.DELIVERED, delivered.getStatus());
            }

            ShelterRequest req2After = shelterRequestRepository.findByIdConsistent(sh2Id, ITEM_BLANKET).orElseThrow();
            assertEquals(7, req2After.getFulfilled());
            assertEquals(0, req2After.getInTransit());
            assertEquals(3, req2After.getRemainingNeed());
            assertEquals(3, req2After.getUnfulfilled());
        } finally {
            boolean terminated = LiveTestDataManifest.shutdownAndAwaitTermination(
                    pool, submittedFutures, 10, TimeUnit.SECONDS
            );
            if (!terminated) {
                workersTerminated = false;
                throw new IllegalStateException(
                        "Concurrent worker threads did not terminate within 10s; leaving isolated test records in DynamoDB"
                );
            }
        }
    }
}
