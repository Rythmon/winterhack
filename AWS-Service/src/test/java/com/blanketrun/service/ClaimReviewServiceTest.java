package com.blanketrun.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.RerouteSuggestion;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

class ClaimReviewServiceTest {

    private DynamoDbClient dynamoDbClient;
    private DynamoDbProperties properties;
    private ClaimRepository claimRepository;
    private ShelterRequestRepository shelterRequestRepository;
    private ClaimReviewService reviewService;

    @BeforeEach
    void setUp() {
        dynamoDbClient = mock(DynamoDbClient.class);
        properties = new DynamoDbProperties();
        claimRepository = mock(ClaimRepository.class);
        shelterRequestRepository = mock(ShelterRequestRepository.class);
        reviewService = new ClaimReviewService(
                dynamoDbClient, properties, claimRepository, shelterRequestRepository
        );

        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(any(), any(), any(), anyInt()))
                .thenReturn(Page.create(Collections.emptyList()));
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build());
    }

    @Test
    void negativeRemainingNeedSelectsOldestClaimedFirstByQuantityOnlyUntilExcessCovered() {
        Claim c1 = claim("clm-1", ClaimStatus.CLAIMED, 3);
        Claim c2 = claim("clm-2", ClaimStatus.CLAIMED, 3);
        Claim c3 = claim("clm-3", ClaimStatus.CLAIMED, 4);

        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("CLAIMED#"), isNull(), anyInt()))
                .thenReturn(Page.create(Arrays.asList(c1, c2, c3)));

        RerouteSuggestion suggestion = new RerouteSuggestion();
        suggestion.setShelterId("sh-2");
        suggestion.setShelterName("Aundh");
        suggestion.setDistanceKm(1.8);

        List<Claim> flagged = reviewService.flagExcessClaimsForReview(
                "sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -5, 3L, suggestion
        );

        assertEquals(2, flagged.size());
        assertEquals("clm-1", flagged.get(0).getClaimId());
        assertEquals("clm-2", flagged.get(1).getClaimId());
        assertEquals(ClaimStatus.NEEDS_REVIEW, flagged.get(0).getStatus());
        assertEquals(ClaimStatus.CLAIMED, flagged.get(0).getPreviousStatus());
        assertNull(flagged.get(0).getActiveExpiryPk());
        assertEquals("NEEDS_REVIEW#2026-12-17T08:00:00Z#clm-1", flagged.get(0).getStatusCreatedAtClaimId());

        // 2 lease calls (acquire + release) + 2 claim updates = 4
        verify(dynamoDbClient, times(4)).updateItem(any(UpdateItemRequest.class));
        verify(dynamoDbClient, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
        verify(claimRepository, never()).findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("PICKED_UP#"), any(), anyInt());
    }

    @Test
    void spillsOverToPickedUpOnlyWhenClaimedDoesNotCoverExcess() {
        Claim c1 = claim("clm-1", ClaimStatus.CLAIMED, 2);
        Claim p1 = claim("clm-2", ClaimStatus.PICKED_UP, 4);

        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("CLAIMED#"), isNull(), anyInt()))
                .thenReturn(Page.create(Collections.singletonList(c1)));
        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("PICKED_UP#"), isNull(), anyInt()))
                .thenReturn(Page.create(Collections.singletonList(p1)));

        List<Claim> flagged = reviewService.flagExcessClaimsForReview(
                "sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -5, 2L, null
        );

        assertEquals(2, flagged.size());
        assertEquals(ClaimStatus.CLAIMED, flagged.get(0).getPreviousStatus());
        assertEquals(ClaimStatus.PICKED_UP, flagged.get(1).getPreviousStatus());

        ArgumentCaptor<UpdateItemRequest> captor = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoDbClient, times(4)).updateItem(captor.capture());
        assertTrue(captor.getAllValues().get(2).updateExpression().contains("REMOVE activeExpiryPk"));
    }

    @Test
    void closedRequestFlagsAllClaimedAndPickedUpClaimsAcrossPages() {
        Claim c1 = claim("clm-1", ClaimStatus.CLAIMED, 2);
        Claim c2 = claim("clm-2", ClaimStatus.CLAIMED, 3);
        Claim p1 = claim("clm-3", ClaimStatus.PICKED_UP, 4);
        Map<String, AttributeValue> cursor =
                Collections.singletonMap("claimId", AttributeValue.fromS("clm-1"));

        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("CLAIMED#"), isNull(), anyInt()))
                .thenReturn(Page.create(Collections.singletonList(c1), cursor));
        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("CLAIMED#"), eq(cursor), anyInt()))
                .thenReturn(Page.create(Collections.singletonList(c2)));
        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("PICKED_UP#"), isNull(), anyInt()))
                .thenReturn(Page.create(Collections.singletonList(p1)));

        List<Claim> flagged = reviewService.flagExcessClaimsForReview(
                "sh-1", "BLANKET", ShelterRequest.STATUS_CLOSED, 5, 4L, null
        );

        assertEquals(3, flagged.size());
        verify(dynamoDbClient, times(5)).updateItem(any(UpdateItemRequest.class));
    }

    @Test
    void subtractsExistingNeedsReviewQtySoMinus2ToMinus5AndMinus5ToMinus2IsExact() {
        Claim alreadyNeedsReview = claim("clm-nr", ClaimStatus.NEEDS_REVIEW, 3);
        Claim active1 = claim("clm-a1", ClaimStatus.CLAIMED, 2);
        Claim active2 = claim("clm-a2", ClaimStatus.CLAIMED, 4);

        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("NEEDS_REVIEW#"), isNull(), anyInt()))
                .thenReturn(Page.create(Collections.singletonList(alreadyNeedsReview)));
        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("CLAIMED#"), isNull(), anyInt()))
                .thenReturn(Page.create(Arrays.asList(active1, active2)));

        List<Claim> added = reviewService.flagExcessClaimsForReview(
                "sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -5, 4L, null
        );
        assertEquals(1, added.size());
        assertEquals("clm-a1", added.get(0).getClaimId());

        List<Claim> none = reviewService.flagExcessClaimsForReview(
                "sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -2, 5L, null
        );
        assertTrue(none.isEmpty());
    }

    @Test
    void handlesStaleGsiResultsWithoutOverFlaggingAndBlocksConcurrentInvocationWithLease() {
        // 1. Stale GSI: GSI still returns clm-1 under CLAIMED# even though base table already has NEEDS_REVIEW
        Claim staleC1 = claim("clm-1", ClaimStatus.CLAIMED, 3);
        Claim c2 = claim("clm-2", ClaimStatus.CLAIMED, 3);
        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("CLAIMED#"), isNull(), anyInt()))
                .thenReturn(Page.create(Arrays.asList(staleC1, c2)));

        Claim baseTableC1 = claim("clm-1", ClaimStatus.NEEDS_REVIEW, 3);
        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(baseTableC1));

        // Lease acquire succeeds, clm-1 update fails (already NEEDS_REVIEW), lease release succeeds
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build())
                .thenThrow(ConditionalCheckFailedException.builder().message("already NEEDS_REVIEW").build())
                .thenReturn(UpdateItemResponse.builder().build());

        List<Claim> flagged = reviewService.flagExcessClaimsForReview(
                "sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -3, 4L, null
        );
        // clm-1 was already NEEDS_REVIEW in base table, so excess=3 is already covered -> c2 NOT flagged!
        assertTrue(flagged.isEmpty());
        verify(claimRepository).findById("clm-1");

        // 2. Simultaneous invocation: lease acquire fails -> ConflictException (retryable via Lambda batchItemFailures)
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(ConditionalCheckFailedException.builder().message("lease held").build());

        assertThrows(
                ConflictException.class,
                () -> reviewService.flagExcessClaimsForReview(
                        "sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -3, 4L, null
                )
        );
    }

    @Test
    void skipsClaimMovedToOtherStateAndPreservesRemainingExcessForNextCandidate() {
        Claim c1 = claim("clm-1", ClaimStatus.CLAIMED, 4);
        Claim c2 = claim("clm-2", ClaimStatus.CLAIMED, 4);
        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("CLAIMED#"), isNull(), anyInt()))
                .thenReturn(Page.create(Arrays.asList(c1, c2)));

        // Base table shows c1 was cancelled/delivered (not NEEDS_REVIEW), so c2 must still be flagged
        Claim cancelledC1 = claim("clm-1", ClaimStatus.CANCELLED, 4);
        when(claimRepository.findById("clm-1")).thenReturn(Optional.of(cancelledC1));

        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build())
                .thenThrow(ConditionalCheckFailedException.builder().message("cancelled").build())
                .thenReturn(UpdateItemResponse.builder().build())
                .thenReturn(UpdateItemResponse.builder().build());

        List<Claim> flagged = reviewService.flagExcessClaimsForReview(
                "sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -4, 3L, null
        );

        assertEquals(1, flagged.size());
        assertEquals("clm-2", flagged.get(0).getClaimId());
    }

    @Test
    void reconcileRequestReadsAuthoritativeStateAfterLeaseAndReleasesLeaseInFinally() {
        ShelterRequest postLeaseClosed = new ShelterRequest();
        postLeaseClosed.setShelterId("sh-1");
        postLeaseClosed.setItemType("BLANKET");
        postLeaseClosed.setStatus(ShelterRequest.STATUS_CLOSED);
        postLeaseClosed.setRemainingNeed(5);
        postLeaseClosed.setVersion(5L);

        ShelterRequest postLeaseRecovered = new ShelterRequest();
        postLeaseRecovered.setShelterId("sh-1");
        postLeaseRecovered.setItemType("BLANKET");
        postLeaseRecovered.setStatus(ShelterRequest.STATUS_OPEN);
        postLeaseRecovered.setRemainingNeed(3);
        postLeaseRecovered.setVersion(6L);

        Claim c1 = claim("clm-1", ClaimStatus.CLAIMED, 2);
        when(claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                eq("sh-1#BLANKET"), eq("CLAIMED#"), isNull(), anyInt()))
                .thenReturn(Page.create(Collections.singletonList(c1)));

        when(shelterRequestRepository.findByIdConsistent("sh-1", "BLANKET"))
                .thenReturn(Optional.of(postLeaseClosed))
                .thenReturn(Optional.of(postLeaseRecovered));

        // 1. Post-lease CLOSED state is handled
        List<Claim> closedFlagged = reviewService.reconcileRequest("sh-1", "BLANKET", null);
        assertEquals(1, closedFlagged.size());

        // 2. Post-lease recovered (remainingNeed >= 0) -> no claims updated, lease still released
        List<Claim> recoveredFlagged = reviewService.reconcileRequest("sh-1", "BLANKET", null);
        assertTrue(recoveredFlagged.isEmpty());

        // 3. Exception during reconciliation still releases lease safely in finally
        when(shelterRequestRepository.findByIdConsistent("sh-1", "BLANKET"))
                .thenThrow(new RuntimeException("db error"));
        assertThrows(RuntimeException.class, () -> reviewService.reconcileRequest("sh-1", "BLANKET", null));
        // Lease acquire + release happened for the failed call too
        verify(dynamoDbClient, times(7)).updateItem(any(UpdateItemRequest.class));
    }

    private Claim claim(String claimId, ClaimStatus status, int qty) {
        Claim c = new Claim();
        c.setClaimId(claimId);
        c.setShelterId("sh-1");
        c.setItemType("BLANKET");
        c.setShelterItemKey("sh-1#BLANKET");
        c.setStatus(status);
        c.setQty(qty);
        c.setCreatedAt("2026-12-17T08:00:00Z");
        return c;
    }
}
