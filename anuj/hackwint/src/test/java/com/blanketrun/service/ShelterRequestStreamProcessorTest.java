package com.blanketrun.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.blanketrun.model.Claim;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.service.ShelterRequestStreamProcessor.StreamProcessingResult;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class ShelterRequestStreamProcessorTest {

    private ClaimReviewService claimReviewService;
    private ShelterRequestRepository shelterRequestRepository;
    private ShelterRequestStreamProcessor processor;

    @BeforeEach
    void setUp() {
        claimReviewService = mock(ClaimReviewService.class);
        shelterRequestRepository = mock(ShelterRequestRepository.class);
        processor = new ShelterRequestStreamProcessor(claimReviewService, shelterRequestRepository);
    }

    @Test
    void triggersReviewForClosedRequestUsingAuthoritativeDbState() {
        Map<String, AttributeValue> oldImg = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, 5, 2L);
        Map<String, AttributeValue> newImg = image("sh-1", "BLANKET", ShelterRequest.STATUS_CLOSED, 5, 3L);

        when(shelterRequestRepository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(authReq("sh-1", "BLANKET", ShelterRequest.STATUS_CLOSED, 5, 3L)));
        when(claimReviewService.flagExcessClaimsForReview(
                eq("sh-1"), eq("BLANKET"), eq("CLOSED"), eq(5), eq(3L), isNull()))
                .thenReturn(Arrays.asList(new Claim(), new Claim()));

        StreamProcessingResult result = processor.processRecords(Collections.singletonList(
                new ShelterRequestStreamRecord("evt-1", "seq-1001", "MODIFY", oldImg, newImg)
        ));

        assertEquals(1, result.getProcessedCount());
        assertEquals(1, result.getTriggeredCount());
        assertEquals(2, result.getFlaggedClaimsCount());
        assertTrue(result.getFailedSequenceNumbers().isEmpty());
    }

    @Test
    void triggersWhenRemainingNeedChangesFromMinus2ToMinus5AndMinus5ToMinus2() {
        // -2 -> -5
        Map<String, AttributeValue> oldMinus2 = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -2, 2L);
        Map<String, AttributeValue> newMinus5 = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -5, 3L);

        when(shelterRequestRepository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(authReq("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -5, 3L)))
                .thenReturn(Optional.of(authReq("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -2, 4L)));
        when(claimReviewService.flagExcessClaimsForReview(
                eq("sh-1"), eq("BLANKET"), eq("OPEN"), eq(-5), eq(3L), isNull()))
                .thenReturn(Collections.singletonList(new Claim()));
        when(claimReviewService.flagExcessClaimsForReview(
                eq("sh-1"), eq("BLANKET"), eq("OPEN"), eq(-2), eq(4L), isNull()))
                .thenReturn(Collections.emptyList());

        StreamProcessingResult r1 = processor.processRecords(Collections.singletonList(
                new ShelterRequestStreamRecord("evt-2", "seq-2", "MODIFY", oldMinus2, newMinus5)
        ));
        assertEquals(1, r1.getTriggeredCount());
        assertEquals(1, r1.getFlaggedClaimsCount());

        // -5 -> -2
        Map<String, AttributeValue> newMinus2 = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -2, 4L);
        StreamProcessingResult r2 = processor.processRecords(Collections.singletonList(
                new ShelterRequestStreamRecord("evt-3", "seq-3", "MODIFY", newMinus5, newMinus2)
        ));
        assertEquals(1, r2.getTriggeredCount());
        assertEquals(0, r2.getFlaggedClaimsCount());
    }

    @Test
    void usesAuthoritativeDbVersionWhenStreamImageIsStaleAndSkipsIfDbRecovered() {
        // Stream shows v2 remainingNeed=-4, but DB already moved to v5 remainingNeed=-6
        Map<String, AttributeValue> oldImg = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, 0, 1L);
        Map<String, AttributeValue> staleNewImg = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -4, 2L);

        when(shelterRequestRepository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(authReq("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, -6, 5L)))
                .thenReturn(Optional.of(authReq("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, 3, 6L)));
        when(claimReviewService.flagExcessClaimsForReview(
                eq("sh-1"), eq("BLANKET"), eq("OPEN"), eq(-6), eq(5L), isNull()))
                .thenReturn(Collections.singletonList(new Claim()));

        StreamProcessingResult res1 = processor.processRecords(Collections.singletonList(
                new ShelterRequestStreamRecord("evt-old", "seq-old", "MODIFY", oldImg, staleNewImg)
        ));
        assertEquals(1, res1.getTriggeredCount());
        verify(claimReviewService).flagExcessClaimsForReview(
                eq("sh-1"), eq("BLANKET"), eq("OPEN"), eq(-6), eq(5L), isNull());

        // Duplicate delivery when DB already recovered to remainingNeed = 3 -> skipped safely
        StreamProcessingResult res2 = processor.processRecords(Collections.singletonList(
                new ShelterRequestStreamRecord("evt-dup", "seq-dup", "MODIFY", oldImg, staleNewImg)
        ));
        assertEquals(0, res2.getTriggeredCount());
    }

    @Test
    void ignoresStaleVersionsUnrelatedEditsAndRemoveEvents() {
        Map<String, AttributeValue> oldSameVer = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, 2, 3L);
        Map<String, AttributeValue> newSameVer = image("sh-1", "BLANKET", ShelterRequest.STATUS_CLOSED, 2, 3L);

        Map<String, AttributeValue> oldOpen = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, 10, 1L);
        Map<String, AttributeValue> newOpen = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, 6, 2L);

        Map<String, AttributeValue> oldRemoved = image("sh-1", "BLANKET", ShelterRequest.STATUS_CLOSED, 0, 4L);

        StreamProcessingResult result = processor.processRecords(Arrays.asList(
                new ShelterRequestStreamRecord("evt-stale", "seq-1", "MODIFY", oldSameVer, newSameVer),
                new ShelterRequestStreamRecord("evt-open", "seq-2", "MODIFY", oldOpen, newOpen),
                new ShelterRequestStreamRecord("evt-rem", "seq-3", "REMOVE", oldRemoved, null)
        ));

        assertEquals(3, result.getProcessedCount());
        assertEquals(0, result.getTriggeredCount());
        verify(claimReviewService, never()).flagExcessClaimsForReview(
                anyString(), anyString(), anyString(), anyInt(), anyLong(), any());
    }

    @Test
    void isolatesFailedRecordAndReturnsSequenceNumberNotEventId() {
        Map<String, AttributeValue> old1 = image("sh-1", "BLANKET", ShelterRequest.STATUS_OPEN, 0, 1L);
        Map<String, AttributeValue> new1 = image("sh-1", "BLANKET", ShelterRequest.STATUS_CLOSED, 0, 2L);

        Map<String, AttributeValue> old2 = image("sh-2", "JACKET", ShelterRequest.STATUS_OPEN, 1, 1L);
        Map<String, AttributeValue> new2 = image("sh-2", "JACKET", ShelterRequest.STATUS_OPEN, -3, 2L);

        when(shelterRequestRepository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(authReq("sh-1", "BLANKET", ShelterRequest.STATUS_CLOSED, 0, 2L)));
        when(shelterRequestRepository.findById("sh-2", "JACKET"))
                .thenReturn(Optional.of(authReq("sh-2", "JACKET", ShelterRequest.STATUS_OPEN, -3, 2L)));

        when(claimReviewService.flagExcessClaimsForReview(
                eq("sh-1"), eq("BLANKET"), eq("CLOSED"), eq(0), eq(2L), isNull()))
                .thenThrow(new RuntimeException("transient failure"));
        when(claimReviewService.flagExcessClaimsForReview(
                eq("sh-2"), eq("JACKET"), eq("OPEN"), eq(-3), eq(2L), isNull()))
                .thenReturn(Collections.singletonList(new Claim()));

        StreamProcessingResult result = processor.processRecords(Arrays.asList(
                new ShelterRequestStreamRecord("evt-fail", "496500000000000000001", "MODIFY", old1, new1),
                new ShelterRequestStreamRecord("evt-ok", "496500000000000000002", "MODIFY", old2, new2)
        ));

        assertEquals(2, result.getProcessedCount());
        assertEquals(1, result.getTriggeredCount());
        assertEquals(1, result.getFlaggedClaimsCount());
        assertEquals(
                Collections.singletonList("496500000000000000001"),
                result.getFailedSequenceNumbers()
        );
        verify(claimReviewService, times(2)).flagExcessClaimsForReview(
                anyString(), anyString(), anyString(), anyInt(), anyLong(), isNull());
    }

    private ShelterRequest authReq(
            String shelterId,
            String itemType,
            String status,
            int remainingNeed,
            long version) {
        ShelterRequest r = new ShelterRequest();
        r.setShelterId(shelterId);
        r.setItemType(itemType);
        r.setStatus(status);
        r.setRemainingNeed(remainingNeed);
        r.setVersion(version);
        return r;
    }

    private Map<String, AttributeValue> image(
            String shelterId,
            String itemType,
            String status,
            int remainingNeed,
            long version) {
        Map<String, AttributeValue> img = new HashMap<>();
        img.put("shelterId", AttributeValue.fromS(shelterId));
        img.put("itemType", AttributeValue.fromS(itemType));
        img.put("status", AttributeValue.fromS(status));
        img.put("remainingNeed", AttributeValue.fromN(String.valueOf(remainingNeed)));
        img.put("version", AttributeValue.fromN(String.valueOf(version)));
        return img;
    }
}
