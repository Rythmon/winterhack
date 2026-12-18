package com.blanketrun.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.StockLedgerEntry;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

class ClaimExpirySchedulerTest {

    private static final long NOW = 1800000L;

    private DynamoDbClient dynamoDbClient;
    private DynamoDbProperties properties;
    private ClaimRepository claimRepository;
    private ShelterRequestRepository shelterRequestRepository;
    private StockLedgerRepository stockLedgerRepository;
    private ClaimExpiryScheduler scheduler;

    @BeforeEach
    void setUp() {
        dynamoDbClient = mock(DynamoDbClient.class);
        properties = new DynamoDbProperties();
        properties.getDynamodb().getExpiry().setPageSize(10);
        properties.getDynamodb().getExpiry().setMaxPagesPerShard(5);
        claimRepository = mock(ClaimRepository.class);
        shelterRequestRepository = mock(ShelterRequestRepository.class);
        stockLedgerRepository = mock(StockLedgerRepository.class);
        scheduler = new ClaimExpiryScheduler(
                dynamoDbClient,
                properties,
                claimRepository,
                shelterRequestRepository,
                stockLedgerRepository
        );

        when(claimRepository.findExpiredClaimsPage(any(), anyLong(), any(), anyInt()))
                .thenReturn(Page.create(Collections.emptyList()));
    }

    @Test
    void queriesAllFourShardsAndExpiresValidStaleClaimAtomically() {
        Claim stale = claim("clm-1", NOW - 10, ClaimStatus.CLAIMED);
        ShelterRequest req = openRequest("sh-1", "BLANKET", 10, 2, 4);

        when(claimRepository.findExpiredClaimsPage(eq("CLAIMED#2"), eq(NOW), isNull(), eq(10)))
                .thenReturn(Page.create(Collections.singletonList(stale)));
        when(shelterRequestRepository.findById("sh-1", "BLANKET")).thenReturn(Optional.of(req));
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());

        int count = scheduler.expireStaleClaims(NOW);
        assertEquals(1, count);

        for (int s = 0; s < 4; s++) {
            verify(claimRepository).findExpiredClaimsPage(eq("CLAIMED#" + s), eq(NOW), isNull(), eq(10));
        }

        ArgumentCaptor<TransactWriteItemsRequest> captor =
                ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDbClient).transactWriteItems(captor.capture());
        TransactWriteItemsRequest tx = captor.getValue();
        assertEquals(4, tx.transactItems().size());

        Update claimUpdate = tx.transactItems().get(0).update();
        assertEquals("BlanketRun_Claims", claimUpdate.tableName());
        assertEquals("#status = :claimed AND expiresAt <= :nowEpoch", claimUpdate.conditionExpression());
        assertTrue(claimUpdate.updateExpression().contains("REMOVE activeExpiryPk"));
        assertEquals(
                "EXPIRED#2026-12-17T08:00:00Z#clm-1",
                claimUpdate.expressionAttributeValues().get(":statusCreatedAtClaimId").s()
        );

        Update stockUpdate = tx.transactItems().get(1).update();
        assertEquals("BlanketRun_Stock", stockUpdate.tableName());
        assertEquals("reserved >= :qty", stockUpdate.conditionExpression());
        assertTrue(stockUpdate.updateExpression().contains("reserved = reserved - :qty"));
        assertTrue(stockUpdate.updateExpression().contains("available = available + :qty"));

        Update reqUpdate = tx.transactItems().get(2).update();
        assertEquals("BlanketRun_ShelterRequests", reqUpdate.tableName());
        assertTrue(reqUpdate.conditionExpression().contains("inTransit >= :qty"));
        assertTrue(!reqUpdate.updateExpression().contains("version"));

        Put ledgerPut = tx.transactItems().get(3).put();
        assertEquals("BlanketRun_StockLedger", ledgerPut.tableName());
        assertEquals("EXPIRE#clm-1", ledgerPut.item().get("eventKey").s());
        assertEquals("EXPIRE", ledgerPut.item().get("eventType").s());
        assertEquals("SYSTEM", ledgerPut.item().get("actorId").s());
        assertEquals("attribute_not_exists(eventKey)", ledgerPut.conditionExpression());
    }

    @Test
    void excludesNonExpiredAndNonClaimedItems() {
        Claim notYetExpired = claim("clm-future", NOW + 60, ClaimStatus.CLAIMED);
        Claim alreadyPickedUp = claim("clm-picked", NOW - 10, ClaimStatus.PICKED_UP);

        when(claimRepository.findExpiredClaimsPage(eq("CLAIMED#0"), eq(NOW), isNull(), eq(10)))
                .thenReturn(Page.create(Arrays.asList(notYetExpired, alreadyPickedUp)));

        int count = scheduler.expireStaleClaims(NOW);
        assertEquals(0, count);
        verify(dynamoDbClient, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void handlesConcurrencyRacesAndInsufficientQuantitiesSafely() {
        Claim c1 = claim("clm-race", NOW - 5, ClaimStatus.CLAIMED);
        Claim c2 = claim("clm-stock", NOW - 5, ClaimStatus.CLAIMED);
        Claim c3 = claim("clm-req", NOW - 5, ClaimStatus.CLAIMED);

        when(claimRepository.findExpiredClaimsPage(eq("CLAIMED#0"), eq(NOW), isNull(), eq(10)))
                .thenReturn(Page.create(Arrays.asList(c1, c2, c3)));
        when(shelterRequestRepository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(openRequest("sh-1", "BLANKET", 10, 0, 10)));

        // 1: Pickup/Cancel/Other scheduler won (index 0)
        TransactionCanceledException claimRace = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("race")
                .build();
        // 2: Insufficient reserved stock (index 1)
        TransactionCanceledException stockFail = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("stock")
                .build();
        // 3: Insufficient inTransit (index 2)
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
                .thenThrow(claimRace)
                .thenThrow(stockFail)
                .thenThrow(reqFail);

        int count = scheduler.expireStaleClaims(NOW);
        assertEquals(0, count);
        verify(dynamoDbClient, times(3)).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void handlesDuplicateLedgerEntryIdempotently() {
        Claim c1 = claim("clm-dup", NOW - 5, ClaimStatus.CLAIMED);
        when(claimRepository.findExpiredClaimsPage(eq("CLAIMED#1"), eq(NOW), isNull(), eq(10)))
                .thenReturn(Page.create(Collections.singletonList(c1)));
        when(shelterRequestRepository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(openRequest("sh-1", "BLANKET", 10, 0, 5)));

        TransactionCanceledException ledgerDup = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build()
                ))
                .message("dup ledger")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(ledgerDup);

        Claim alreadyExpired = claim("clm-dup", NOW - 5, ClaimStatus.EXPIRED);
        when(claimRepository.findById("clm-dup")).thenReturn(Optional.of(alreadyExpired));
        StockLedgerEntry entry = new StockLedgerEntry();
        entry.setEventKey("EXPIRE#clm-dup");
        entry.setEventType("EXPIRE");
        when(stockLedgerRepository.findById("cp-1", "EXPIRE#clm-dup")).thenReturn(Optional.of(entry));

        int count = scheduler.expireStaleClaims(NOW);
        assertEquals(0, count);
        verify(claimRepository).findById("clm-dup");
        verify(stockLedgerRepository).findById("cp-1", "EXPIRE#clm-dup");
    }

    @Test
    void paginatesAcrossMultiplePagesAndContinuesPastSingleClaimFailure() {
        Claim first = claim("clm-p1", NOW - 20, ClaimStatus.CLAIMED);
        Claim second = claim("clm-p2", NOW - 10, ClaimStatus.CLAIMED);
        Map<String, AttributeValue> cursor = Collections.singletonMap(
                "claimId", AttributeValue.fromS("clm-p1")
        );

        when(claimRepository.findExpiredClaimsPage(eq("CLAIMED#3"), eq(NOW), isNull(), eq(10)))
                .thenReturn(Page.create(Collections.singletonList(first), cursor));
        when(claimRepository.findExpiredClaimsPage(eq("CLAIMED#3"), eq(NOW), eq(cursor), eq(10)))
                .thenReturn(Page.create(Collections.singletonList(second)));

        when(shelterRequestRepository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(openRequest("sh-1", "BLANKET", 10, 0, 10)));

        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(SdkClientException.builder().message("network blip").build())
                .thenReturn(TransactWriteItemsResponse.builder().build());

        int count = scheduler.expireStaleClaims(NOW);
        assertEquals(1, count);
        verify(dynamoDbClient, times(2)).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    private Claim claim(String claimId, long expiresAt, ClaimStatus status) {
        Claim c = new Claim();
        c.setClaimId(claimId);
        c.setCpId("cp-1");
        c.setShelterId("sh-1");
        c.setItemType("BLANKET");
        c.setShelterItemKey("sh-1#BLANKET");
        c.setQty(4);
        c.setStatus(status);
        c.setCreatedAt("2026-12-17T08:00:00Z");
        c.setExpiresAt(expiresAt);
        return c;
    }

    private ShelterRequest openRequest(
            String shelterId,
            String itemType,
            int needed,
            int fulfilled,
            int inTransit) {
        ShelterRequest req = new ShelterRequest();
        req.setShelterId(shelterId);
        req.setItemType(itemType);
        req.setNeeded(needed);
        req.setFulfilled(fulfilled);
        req.setInTransit(inTransit);
        req.setStatus(ShelterRequest.STATUS_OPEN);
        return req;
    }
}
