package com.blanketrun.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.exception.ClaimOwnershipException;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.InsufficientStockException;
import com.blanketrun.exception.InvalidClaimStateException;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.StockLedgerEntry;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

class ClaimTransactionServiceTest {

    private DynamoDbClient dynamoDbClient;
    private DynamoDbProperties properties;
    private ClaimRepository claimRepository;
    private ShelterRepository shelterRepository;
    private ShelterRequestRepository shelterRequestRepository;
    private StockLedgerRepository stockLedgerRepository;
    private ClaimTransactionService service;

    @BeforeEach
    void setUp() {
        dynamoDbClient = mock(DynamoDbClient.class);
        properties = new DynamoDbProperties();
        properties.getDynamodb().setClaimExpirySeconds(1800L);
        claimRepository = mock(ClaimRepository.class);
        shelterRepository = mock(ShelterRepository.class);
        shelterRequestRepository = mock(ShelterRequestRepository.class);
        stockLedgerRepository = mock(StockLedgerRepository.class);
        service = new ClaimTransactionService(
                dynamoDbClient,
                properties,
                claimRepository,
                shelterRepository,
                shelterRequestRepository,
                stockLedgerRepository
        );
    }

    @Test
    void createClaimBuildsFourOperationTransactionWithGsiAttributesAndDeterministicIds() {
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());

        Claim claim = service.createClaim(
                "vol-1", "cp-1", "sh-1", "BLANKET", 5, "idem-123", 2L
        );

        String expectedId = ClaimTransactionService.generateClaimId("vol-1", "idem-123");
        String expectedHash = ClaimTransactionService.generateRequestHash("cp-1", "sh-1", "BLANKET", 5);
        assertEquals(expectedId, claim.getClaimId());
        assertTrue(expectedId.startsWith("clm-"));
        assertEquals(20, expectedId.length());
        assertEquals(expectedHash, claim.getRequestHash());
        assertEquals(ClaimStatus.CLAIMED, claim.getStatus());
        assertNull(claim.getPreviousStatus());
        assertEquals(2L, claim.getRequestVersion());
        assertEquals("sh-1#BLANKET", claim.getShelterItemKey());
        assertEquals(claim.getCreatedAt() + "#" + expectedId, claim.getCreatedAtClaimId());
        assertEquals("CLAIMED#" + claim.getCreatedAt() + "#" + expectedId, claim.getStatusCreatedAtClaimId());
        assertTrue(claim.getActiveExpiryPk().matches("CLAIMED#[0-3]"));
        long createdEpoch = Instant.parse(claim.getCreatedAt()).getEpochSecond();
        assertEquals(createdEpoch + 1800L, claim.getExpiresAt());

        ArgumentCaptor<TransactWriteItemsRequest> captor =
                ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDbClient).transactWriteItems(captor.capture());
        TransactWriteItemsRequest tx = captor.getValue();
        assertEquals(4, tx.transactItems().size());

        Put claimPut = tx.transactItems().get(0).put();
        assertEquals("BlanketRun_Claims", claimPut.tableName());
        assertEquals("attribute_not_exists(claimId)", claimPut.conditionExpression());

        Update stockUpdate = tx.transactItems().get(1).update();
        assertEquals("BlanketRun_Stock", stockUpdate.tableName());
        assertEquals("available >= :qty", stockUpdate.conditionExpression());
        assertTrue(stockUpdate.updateExpression().contains("available = available - :qty"));
        assertTrue(stockUpdate.updateExpression().contains("reserved = if_not_exists(reserved, :zero) + :qty"));

        Update reqUpdate = tx.transactItems().get(2).update();
        assertEquals("BlanketRun_ShelterRequests", reqUpdate.tableName());
        assertEquals(
                "version = :expectedRequestVersion AND #status = :openStatus AND remainingNeed >= :qty",
                reqUpdate.conditionExpression()
        );
        assertTrue(!reqUpdate.updateExpression().contains("version"));

        Put ledgerPut = tx.transactItems().get(3).put();
        assertEquals("BlanketRun_StockLedger", ledgerPut.tableName());
        assertEquals("attribute_not_exists(eventKey)", ledgerPut.conditionExpression());
        assertEquals("RESERVE#" + expectedId, ledgerPut.item().get("eventKey").s());
        assertEquals("RESERVE", ledgerPut.item().get("eventType").s());
    }

    @Test
    void createClaimHandlesDuplicateMatchingIdempotencyKeyAndMismatchedPayload() {
        String claimId = ClaimTransactionService.generateClaimId("vol-1", "idem-123");
        String matchingHash = ClaimTransactionService.generateRequestHash("cp-1", "sh-1", "BLANKET", 5);

        Claim existing = new Claim();
        existing.setClaimId(claimId);
        existing.setRequestHash(matchingHash);
        existing.setStatus(ClaimStatus.CLAIMED);

        TransactionCanceledException dupEx = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("dup")
                .build();

        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(dupEx);
        when(claimRepository.findById(claimId)).thenReturn(Optional.of(existing));

        // Same payload -> returns existing claim
        Claim returned = service.createClaim("vol-1", "cp-1", "sh-1", "BLANKET", 5, "idem-123", 2L);
        assertEquals(claimId, returned.getClaimId());

        // Different qty -> ConflictException
        assertThrows(
                ConflictException.class,
                () -> service.createClaim("vol-1", "cp-1", "sh-1", "BLANKET", 6, "idem-123", 2L)
        );
    }

    @Test
    void createClaimDistinguishesInsufficientStockAndShelterRequestFailures() {
        TransactionCanceledException stockFail = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("stock")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(stockFail);

        assertThrows(
                InsufficientStockException.class,
                () -> service.createClaim("vol-1", "cp-1", "sh-1", "BLANKET", 5, "idem-1", 1L)
        );

        TransactionCanceledException reqFail = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("req")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(reqFail);

        assertThrows(
                ConflictException.class,
                () -> service.createClaim("vol-1", "cp-1", "sh-1", "BLANKET", 5, "idem-2", 1L)
        );

        // Missing cancellation reasons handled safely
        TransactionCanceledException noReasons = TransactionCanceledException.builder()
                .cancellationReasons(Collections.emptyList())
                .message("none")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(noReasons);

        assertThrows(
                ConflictException.class,
                () -> service.createClaim("vol-1", "cp-1", "sh-1", "BLANKET", 5, "idem-3", 1L)
        );
    }

    @Test
    void pickupClaimTransitionsAndRemovesActiveExpiryPk() {
        Claim existing = claimed("clm-1", "vol-1", 4);
        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(existing));
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build());

        Claim pickedUp = service.pickupClaim("clm-1", "vol-1");

        assertEquals(ClaimStatus.PICKED_UP, pickedUp.getStatus());
        assertNull(pickedUp.getActiveExpiryPk());
        assertNotNull(pickedUp.getPickedUpAt());
        assertEquals("PICKED_UP#" + existing.getCreatedAt() + "#clm-1", pickedUp.getStatusCreatedAtClaimId());

        ArgumentCaptor<UpdateItemRequest> captor = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoDbClient).updateItem(captor.capture());
        assertTrue(captor.getValue().updateExpression().contains("REMOVE activeExpiryPk"));
        assertEquals(
                "#status = :claimed AND volunteerId = :volunteerId AND expiresAt > :nowEpoch",
                captor.getValue().conditionExpression()
        );
    }

    @Test
    void pickupRejectsExpiredAtOrBeforeNowWrongVolunteerInvalidStatusAndConcurrentRace() {
        Claim existing = claimed("clm-1", "vol-1", 4);
        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(existing));

        assertThrows(ClaimOwnershipException.class, () -> service.pickupClaim("clm-1", "vol-2"));

        existing.setStatus(ClaimStatus.PICKED_UP);
        assertThrows(InvalidClaimStateException.class, () -> service.pickupClaim("clm-1", "vol-1"));

        // Expiry == now (or in the past) cannot be picked up
        existing.setStatus(ClaimStatus.CLAIMED);
        existing.setExpiresAt(Instant.now().getEpochSecond());
        assertThrows(InvalidClaimStateException.class, () -> service.pickupClaim("clm-1", "vol-1"));

        existing.setExpiresAt(Instant.now().getEpochSecond() - 30L);
        assertThrows(InvalidClaimStateException.class, () -> service.pickupClaim("clm-1", "vol-1"));

        // Future expiry in Java, but expires concurrently in DynamoDB before updateItem
        existing.setExpiresAt(Instant.now().getEpochSecond() + 600L);
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(ConditionalCheckFailedException.builder().message("expired").build());
        assertThrows(InvalidClaimStateException.class, () -> service.pickupClaim("clm-1", "vol-1"));
    }

    @Test
    void deliverClaimUpdatesStockShelterRequestAndWritesLedgerAtomically() {
        Claim existing = claimed("clm-1", "vol-1", 5);
        existing.setStatus(ClaimStatus.PICKED_UP);
        existing.setActiveExpiryPk(null);

        ShelterRequest req = new ShelterRequest();
        req.setShelterId("sh-1");
        req.setItemType("BLANKET");
        req.setNeeded(10);
        req.setFulfilled(5);
        req.setInTransit(5);
        req.setStatus(ShelterRequest.STATUS_OPEN);

        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(existing));
        when(shelterRequestRepository.findByIdConsistent("sh-1", "BLANKET")).thenReturn(Optional.of(req));
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());

        Claim delivered = service.deliverClaim("clm-1", "vol-1");
        assertEquals(ClaimStatus.DELIVERED, delivered.getStatus());
        assertEquals("DELIVERED#" + existing.getCreatedAt() + "#clm-1", delivered.getStatusCreatedAtClaimId());

        ArgumentCaptor<TransactWriteItemsRequest> captor =
                ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDbClient).transactWriteItems(captor.capture());
        TransactWriteItemsRequest tx = captor.getValue();
        assertEquals(4, tx.transactItems().size());

        Update stockUpdate = tx.transactItems().get(1).update();
        assertEquals("reserved >= :qty", stockUpdate.conditionExpression());
        assertTrue(stockUpdate.updateExpression().contains("reserved = reserved - :qty"));
        assertTrue(stockUpdate.updateExpression().contains("delivered = if_not_exists(delivered, :zero) + :qty"));

        Update reqUpdate = tx.transactItems().get(2).update();
        assertEquals("FULFILLED", reqUpdate.expressionAttributeValues().get(":newStatus").s());
        assertEquals("0", reqUpdate.expressionAttributeValues().get(":newUnfulfilled").n());

        Put ledgerPut = tx.transactItems().get(3).put();
        assertEquals("DELIVER#clm-1", ledgerPut.item().get("eventKey").s());
        assertEquals("DELIVER", ledgerPut.item().get("eventType").s());
    }

    @Test
    void deliverPreservesClosedStatusAndRejectsInvalidStatusOrStockConflict() {
        Claim existing = claimed("clm-1", "vol-1", 5);
        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(existing));
        assertThrows(InvalidClaimStateException.class, () -> service.deliverClaim("clm-1", "vol-1"));

        existing.setStatus(ClaimStatus.PICKED_UP);
        ShelterRequest closedReq = new ShelterRequest();
        closedReq.setShelterId("sh-1");
        closedReq.setItemType("BLANKET");
        closedReq.setNeeded(10);
        closedReq.setFulfilled(2);
        closedReq.setInTransit(5);
        closedReq.setStatus(ShelterRequest.STATUS_CLOSED);

        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(existing));
        when(shelterRequestRepository.findByIdConsistent("sh-1", "BLANKET")).thenReturn(Optional.of(closedReq));
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());

        service.deliverClaim("clm-1", "vol-1");
        ArgumentCaptor<TransactWriteItemsRequest> captor =
                ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDbClient).transactWriteItems(captor.capture());
        assertEquals(
                "CLOSED",
                captor.getValue().transactItems().get(2).update().expressionAttributeValues().get(":newStatus").s()
        );

        // Insufficient reserved
        TransactionCanceledException stockFail = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("reserved")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(stockFail);
        assertThrows(ConflictException.class, () -> service.deliverClaim("clm-1", "vol-1"));
    }

    @Test
    void cancelClaimReleasesStockRestoresShelterRequestAndHandlesDuplicateSafely() {
        Claim existing = claimed("clm-1", "vol-1", 4);
        ShelterRequest req = new ShelterRequest();
        req.setShelterId("sh-1");
        req.setItemType("BLANKET");
        req.setNeeded(10);
        req.setFulfilled(2);
        req.setInTransit(4);
        req.setStatus(ShelterRequest.STATUS_OPEN);

        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(existing));
        when(shelterRequestRepository.findByIdConsistent("sh-1", "BLANKET")).thenReturn(Optional.of(req));
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());

        Claim cancelled = service.cancelClaim("clm-1", "vol-1");
        assertEquals(ClaimStatus.CANCELLED, cancelled.getStatus());
        assertNull(cancelled.getActiveExpiryPk());
        assertEquals("CANCELLED#" + existing.getCreatedAt() + "#clm-1", cancelled.getStatusCreatedAtClaimId());

        ArgumentCaptor<TransactWriteItemsRequest> captor =
                ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDbClient).transactWriteItems(captor.capture());
        TransactWriteItemsRequest tx = captor.getValue();
        assertEquals(4, tx.transactItems().size());
        assertTrue(tx.transactItems().get(1).update().updateExpression().contains("available = available + :qty"));
        assertTrue(tx.transactItems().get(2).update().updateExpression().contains("remainingNeed = remainingNeed + :qty"));
        assertEquals("CANCEL#clm-1", tx.transactItems().get(3).put().item().get("eventKey").s());

        // Wrong volunteer & PICKED_UP rejection
        assertThrows(ClaimOwnershipException.class, () -> service.cancelClaim("clm-1", "vol-2"));
        existing.setStatus(ClaimStatus.PICKED_UP);
        assertThrows(InvalidClaimStateException.class, () -> service.cancelClaim("clm-1", "vol-1"));

        // Duplicate cancellation idempotent replay
        existing.setStatus(ClaimStatus.CANCELLED);
        StockLedgerEntry cancelEntry = new StockLedgerEntry();
        cancelEntry.setEventType("CANCEL");
        when(stockLedgerRepository.findById("cp-1", "CANCEL#clm-1"))
                .thenReturn(Optional.of(cancelEntry));
        Claim replayed = service.cancelClaim("clm-1", "vol-1");
        assertEquals(ClaimStatus.CANCELLED, replayed.getStatus());

        assertNotEquals(
                ClaimTransactionService.generateClaimId("vol-1", "a"),
                ClaimTransactionService.generateClaimId("vol-1", "b")
        );
    }

    @Test
    void rerouteNormalClaimMovesReservationWithoutTouchingStock() {
        Claim existing = claimed("clm-1", "vol-1", 4);
        ShelterRequest oldReq = request("sh-1", "BLANKET", 10, 2, 4, 4, ShelterRequest.STATUS_OPEN, 1L);
        ShelterRequest newReq = request("sh-2", "BLANKET", 15, 0, 0, 15, ShelterRequest.STATUS_OPEN, 3L);

        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(existing));
        when(shelterRepository.findById("sh-2")).thenReturn(Optional.of(new Shelter()));
        when(shelterRequestRepository.findById("sh-1", "BLANKET")).thenReturn(Optional.of(oldReq));
        when(shelterRequestRepository.findById("sh-2", "BLANKET")).thenReturn(Optional.of(newReq));
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());

        Claim rerouted = service.rerouteClaim("clm-1", "sh-2", "vol-1");

        assertEquals("sh-2", rerouted.getShelterId());
        assertEquals("sh-2#BLANKET", rerouted.getShelterItemKey());
        assertEquals(3L, rerouted.getRequestVersion());
        assertEquals(ClaimStatus.CLAIMED, rerouted.getStatus());
        assertNotNull(rerouted.getActiveExpiryPk());

        ArgumentCaptor<TransactWriteItemsRequest> captor =
                ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDbClient).transactWriteItems(captor.capture());
        TransactWriteItemsRequest tx = captor.getValue();
        assertEquals(3, tx.transactItems().size());
        assertTrue(tx.transactItems().get(1).update().updateExpression().contains("inTransit = inTransit - :qty"));
        assertTrue(tx.transactItems().get(2).update().updateExpression().contains("remainingNeed = remainingNeed - :qty"));
    }

    @Test
    void rerouteValidatesSameSourceClosedDestinationAndInsufficientNeed() {
        Claim existing = claimed("clm-1", "vol-1", 5);
        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(existing));

        assertThrows(IllegalArgumentException.class, () -> service.rerouteClaim("clm-1", "sh-1", "vol-1"));

        when(shelterRepository.findById("sh-2")).thenReturn(Optional.of(new Shelter()));
        ShelterRequest closed = request("sh-2", "BLANKET", 10, 0, 0, 10, ShelterRequest.STATUS_CLOSED, 1L);
        when(shelterRequestRepository.findById("sh-2", "BLANKET")).thenReturn(Optional.of(closed));
        assertThrows(ConflictException.class, () -> service.rerouteClaim("clm-1", "sh-2", "vol-1"));

        ShelterRequest lowNeed = request("sh-2", "BLANKET", 10, 6, 0, 4, ShelterRequest.STATUS_OPEN, 1L);
        when(shelterRequestRepository.findById("sh-2", "BLANKET")).thenReturn(Optional.of(lowNeed));
        assertThrows(ConflictException.class, () -> service.rerouteClaim("clm-1", "sh-2", "vol-1"));
    }

    @Test
    void rerouteFromNeedsReviewRestoresClaimedOrPickedUpOrExpiresIfPastDue() {
        long futureEpoch = Instant.now().getEpochSecond() + 900L;
        long pastEpoch = Instant.now().getEpochSecond() - 60L;

        ShelterRequest oldReq = request("sh-1", "BLANKET", 10, 0, 4, 6, ShelterRequest.STATUS_CLOSED, 2L);
        ShelterRequest newReq = request("sh-2", "BLANKET", 20, 0, 0, 20, ShelterRequest.STATUS_OPEN, 5L);
        when(shelterRepository.findById("sh-2")).thenReturn(Optional.of(new Shelter()));
        when(shelterRequestRepository.findById("sh-1", "BLANKET")).thenReturn(Optional.of(oldReq));
        when(shelterRequestRepository.findById("sh-2", "BLANKET")).thenReturn(Optional.of(newReq));
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());

        // 1. NEEDS_REVIEW (previousStatus=CLAIMED, expiresAt in future) -> restores CLAIMED + activeExpiryPk
        Claim nrClaimed = claimed("clm-nr1", "vol-1", 4);
        nrClaimed.setStatus(ClaimStatus.NEEDS_REVIEW);
        nrClaimed.setPreviousStatus(ClaimStatus.CLAIMED);
        nrClaimed.setActiveExpiryPk(null);
        nrClaimed.setExpiresAt(futureEpoch);
        when(claimRepository.findById("clm-nr1")).thenReturn(Optional.of(nrClaimed));

        Claim restoredClaimed = service.rerouteClaim("clm-nr1", "sh-2", "vol-1");
        assertEquals(ClaimStatus.CLAIMED, restoredClaimed.getStatus());
        assertNull(restoredClaimed.getPreviousStatus());
        assertTrue(restoredClaimed.getActiveExpiryPk().matches("CLAIMED#[0-3]"));
        assertEquals(futureEpoch, restoredClaimed.getExpiresAt());

        // 2. NEEDS_REVIEW (previousStatus=PICKED_UP) -> restores PICKED_UP without activeExpiryPk
        Claim nrPickedUp = claimed("clm-nr2", "vol-1", 4);
        nrPickedUp.setStatus(ClaimStatus.NEEDS_REVIEW);
        nrPickedUp.setPreviousStatus(ClaimStatus.PICKED_UP);
        nrPickedUp.setActiveExpiryPk(null);
        when(claimRepository.findById("clm-nr2")).thenReturn(Optional.of(nrPickedUp));

        Claim restoredPickedUp = service.rerouteClaim("clm-nr2", "sh-2", "vol-1");
        assertEquals(ClaimStatus.PICKED_UP, restoredPickedUp.getStatus());
        assertNull(restoredPickedUp.getActiveExpiryPk());

        // 3. NEEDS_REVIEW (previousStatus=CLAIMED, expiresAt passed) -> expires instead of restoring
        Claim nrExpired = claimed("clm-nr3", "vol-1", 4);
        nrExpired.setStatus(ClaimStatus.NEEDS_REVIEW);
        nrExpired.setPreviousStatus(ClaimStatus.CLAIMED);
        nrExpired.setActiveExpiryPk(null);
        nrExpired.setExpiresAt(pastEpoch);
        when(claimRepository.findById("clm-nr3")).thenReturn(Optional.of(nrExpired));

        Claim expiredResult = service.rerouteClaim("clm-nr3", "sh-2", "vol-1");
        assertEquals(ClaimStatus.EXPIRED, expiredResult.getStatus());
        assertNull(expiredResult.getActiveExpiryPk());

        // 4. Expires between Java read and transaction execution -> DynamoDB index 0 fails -> expires
        Claim nrMidRace = claimed("clm-nr4", "vol-1", 4);
        nrMidRace.setStatus(ClaimStatus.NEEDS_REVIEW);
        nrMidRace.setPreviousStatus(ClaimStatus.CLAIMED);
        nrMidRace.setActiveExpiryPk(null);
        nrMidRace.setExpiresAt(futureEpoch);

        Claim nrMidRaceNowExpired = claimed("clm-nr4", "vol-1", 4);
        nrMidRaceNowExpired.setStatus(ClaimStatus.NEEDS_REVIEW);
        nrMidRaceNowExpired.setPreviousStatus(ClaimStatus.CLAIMED);
        nrMidRaceNowExpired.setActiveExpiryPk(null);
        nrMidRaceNowExpired.setExpiresAt(pastEpoch);

        when(claimRepository.findById("clm-nr4"))
                .thenReturn(Optional.of(nrMidRace))
                .thenReturn(Optional.of(nrMidRaceNowExpired));
        TransactionCanceledException expiredRace = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("expired mid-flight")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(expiredRace)
                .thenReturn(TransactWriteItemsResponse.builder().build());

        Claim midRaceResult = service.rerouteClaim("clm-nr4", "sh-2", "vol-1");
        assertEquals(ClaimStatus.EXPIRED, midRaceResult.getStatus());
    }

    @Test
    void deliverAndCancelRetryBoundedlyOnlyOnShelterRequestContention() {
        // 1. Concurrent delivery contention on ShelterRequest (index 2) -> retries with fresh fulfilled and succeeds
        Claim p1 = claimed("clm-del", "vol-1", 3);
        p1.setStatus(ClaimStatus.PICKED_UP);
        ShelterRequest req1 = request("sh-1", "BLANKET", 10, 0, 6, 4, ShelterRequest.STATUS_OPEN, 1L);
        ShelterRequest req2 = request("sh-1", "BLANKET", 10, 3, 3, 4, ShelterRequest.STATUS_OPEN, 1L);

        when(claimRepository.findById("clm-del")).thenReturn(Optional.of(p1));
        when(shelterRequestRepository.findByIdConsistent("sh-1", "BLANKET"))
                .thenReturn(Optional.of(req1))
                .thenReturn(Optional.of(req2));

        TransactionCanceledException shelterConflict = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("shelter conflict")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(shelterConflict)
                .thenReturn(TransactWriteItemsResponse.builder().build());

        Claim delivered = service.deliverClaim("clm-del", "vol-1");
        assertEquals(ClaimStatus.DELIVERED, delivered.getStatus());
        verify(dynamoDbClient, times(2)).transactWriteItems(any(TransactWriteItemsRequest.class));

        // 2. Retry limit respected (max 3 total attempts -> ConflictException)
        Claim p2 = claimed("clm-del2", "vol-1", 3);
        p2.setStatus(ClaimStatus.PICKED_UP);
        when(claimRepository.findById("clm-del2")).thenReturn(Optional.of(p2));
        when(shelterRequestRepository.findByIdConsistent("sh-1", "BLANKET"))
                .thenReturn(Optional.of(req1));
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(shelterConflict);
        assertThrows(ConflictException.class, () -> service.deliverClaim("clm-del2", "vol-1"));
        verify(dynamoDbClient, times(5)).transactWriteItems(any(TransactWriteItemsRequest.class));

        // 3. Stock failure (index 1) is NOT retried
        TransactionCanceledException stockFail = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("stock")
                .build();
        Claim c1 = claimed("clm-can1", "vol-1", 3);
        when(claimRepository.findById("clm-can1")).thenReturn(Optional.of(c1));
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(stockFail);
        assertThrows(ConflictException.class, () -> service.cancelClaim("clm-can1", "vol-1"));
        verify(dynamoDbClient, times(6)).transactWriteItems(any(TransactWriteItemsRequest.class));

        // 4. Cancel retries on index 2 contention and succeeds
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(shelterConflict)
                .thenReturn(TransactWriteItemsResponse.builder().build());
        Claim cancelled = service.cancelClaim("clm-can1", "vol-1");
        assertEquals(ClaimStatus.CANCELLED, cancelled.getStatus());
        verify(dynamoDbClient, times(8)).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void rerouteDuplicateConcurrentRetryReturnsAlreadyReroutedClaim() {
        Claim existing = claimed("clm-dup-rr", "vol-1", 4);
        ShelterRequest oldReq = request("sh-1", "BLANKET", 10, 0, 4, 6, ShelterRequest.STATUS_OPEN, 1L);
        ShelterRequest newReq = request("sh-2", "BLANKET", 20, 0, 0, 20, ShelterRequest.STATUS_OPEN, 2L);

        Claim alreadyMoved = claimed("clm-dup-rr", "vol-1", 4);
        alreadyMoved.setShelterId("sh-2");
        alreadyMoved.setStatus(ClaimStatus.CLAIMED);

        when(claimRepository.findById("clm-dup-rr"))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.of(alreadyMoved));
        when(shelterRepository.findById("sh-2")).thenReturn(Optional.of(new Shelter()));
        when(shelterRequestRepository.findById("sh-1", "BLANKET")).thenReturn(Optional.of(oldReq));
        when(shelterRequestRepository.findById("sh-2", "BLANKET")).thenReturn(Optional.of(newReq));

        TransactionCanceledException raceEx = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("already moved")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(raceEx);

        Claim result = service.rerouteClaim("clm-dup-rr", "sh-2", "vol-1");
        assertEquals("sh-2", result.getShelterId());
    }

    private ShelterRequest request(
            String shelterId,
            String itemType,
            int needed,
            int fulfilled,
            int inTransit,
            int remainingNeed,
            String status,
            long version) {
        ShelterRequest r = new ShelterRequest();
        r.setShelterId(shelterId);
        r.setItemType(itemType);
        r.setNeeded(needed);
        r.setFulfilled(fulfilled);
        r.setInTransit(inTransit);
        r.setRemainingNeed(remainingNeed);
        r.setStatus(status);
        r.setVersion(version);
        return r;
    }

    private Claim claimed(String claimId, String volunteerId, int qty) {
        Claim claim = new Claim();
        claim.setClaimId(claimId);
        claim.setVolunteerId(volunteerId);
        claim.setCpId("cp-1");
        claim.setShelterId("sh-1");
        claim.setItemType("BLANKET");
        claim.setShelterItemKey("sh-1#BLANKET");
        claim.setQty(qty);
        claim.setStatus(ClaimStatus.CLAIMED);
        claim.setCreatedAt("2026-12-17T08:00:00Z");
        claim.setCreatedAtClaimId("2026-12-17T08:00:00Z#" + claimId);
        claim.setStatusCreatedAtClaimId("CLAIMED#2026-12-17T08:00:00Z#" + claimId);
        claim.setActiveExpiryPk(Claim.computeActiveExpiryPk(claimId, ClaimStatus.CLAIMED));
        claim.setExpiresAt(Instant.now().getEpochSecond() + 1800L);
        return claim;
    }
}
