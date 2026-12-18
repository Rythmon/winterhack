package com.blanketrun.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.events.DynamodbEvent;
import com.amazonaws.services.lambda.runtime.events.StreamsEventResponse;
import com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue;
import com.amazonaws.services.lambda.runtime.events.models.dynamodb.StreamRecord;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.service.ClaimReviewService;
import com.blanketrun.service.ShelterRequestStreamProcessor;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link ShelterRequestStreamLambdaHandler} covering DynamoDB Streams event
 * conversion, partial batch failure mapping, and integration with {@link ShelterRequestStreamProcessor}.
 */
class ShelterRequestStreamLambdaHandlerTest {

    private final ClaimReviewService claimReviewService = mock(ClaimReviewService.class);
    private final ShelterRequestStreamProcessor processor = new ShelterRequestStreamProcessor(claimReviewService);
    private final ShelterRequestStreamLambdaHandler handler = new ShelterRequestStreamLambdaHandler(processor);
    private final Context context = mock(Context.class);

    @Test
    void modifyClosingRequestTriggersReconciliationWithEmptyFailures() {
        Claim flagged = new Claim();
        flagged.setClaimId("clm-1");
        flagged.setStatus(ClaimStatus.NEEDS_REVIEW);
        when(claimReviewService.reconcileRequest("sh-1", "BLANKET", null))
                .thenReturn(List.of(flagged));

        DynamodbEvent event = eventOf(modifyRecord(
                "evt-close", "100001",
                image("sh-1", "BLANKET", "OPEN", 2, 1L),
                image("sh-1", "BLANKET", "CLOSED", 2, 2L)
        ));

        StreamsEventResponse response = handler.handleRequest(event, context);

        assertNotNull(response);
        assertTrue(response.getBatchItemFailures().isEmpty());
        verify(claimReviewService).reconcileRequest("sh-1", "BLANKET", null);
    }

    @Test
    void modifyNegativeRemainingNeedTriggersReconciliation() {
        when(claimReviewService.reconcileRequest("sh-2", "JACKET", null))
                .thenReturn(Collections.emptyList());

        DynamodbEvent event = eventOf(modifyRecord(
                "evt-neg", "100002",
                image("sh-2", "JACKET", "OPEN", 1, 2L),
                image("sh-2", "JACKET", "OPEN", -3, 3L)
        ));

        StreamsEventResponse response = handler.handleRequest(event, context);

        assertTrue(response.getBatchItemFailures().isEmpty());
        verify(claimReviewService).reconcileRequest("sh-2", "JACKET", null);
    }

    @Test
    void insertEventTriggersOnlyWhenClosedOrNegativeRemainingNeed() {
        when(claimReviewService.reconcileRequest("sh-3", "BLANKET", null))
                .thenReturn(Collections.emptyList());

        DynamodbEvent.DynamodbStreamRecord openInsert = new DynamodbEvent.DynamodbStreamRecord();
        openInsert.setEventID("evt-ins-open");
        openInsert.setEventName("INSERT");
        openInsert.setDynamodb(streamRecord("100003", null, image("sh-open", "BLANKET", "OPEN", 5, 1L)));

        DynamodbEvent.DynamodbStreamRecord negInsert = new DynamodbEvent.DynamodbStreamRecord();
        negInsert.setEventID("evt-ins-neg");
        negInsert.setEventName("INSERT");
        negInsert.setDynamodb(streamRecord("100004", null, image("sh-3", "BLANKET", "OPEN", -1, 1L)));

        StreamsEventResponse response = handler.handleRequest(eventOf(openInsert, negInsert), context);

        assertTrue(response.getBatchItemFailures().isEmpty());
        verify(claimReviewService, times(1)).reconcileRequest("sh-3", "BLANKET", null);
        verify(claimReviewService, times(0)).reconcileRequest("sh-open", "BLANKET", null);
    }

    @Test
    void removeEventIsIgnoredSafely() {
        DynamodbEvent.DynamodbStreamRecord remove = new DynamodbEvent.DynamodbStreamRecord();
        remove.setEventID("evt-rem");
        remove.setEventName("REMOVE");
        remove.setDynamodb(streamRecord("100005", image("sh-1", "BLANKET", "OPEN", 2, 1L), null));

        StreamsEventResponse response = handler.handleRequest(eventOf(remove), context);

        assertTrue(response.getBatchItemFailures().isEmpty());
        verifyNoInteractions(claimReviewService);
    }

    @Test
    void duplicateAndOutOfOrderEventsAreHandledSafely() {
        when(claimReviewService.reconcileRequest("sh-dup", "BLANKET", null))
                .thenReturn(Collections.emptyList());

        DynamodbEvent.DynamodbStreamRecord newer = modifyRecord(
                "evt-1", "100010",
                image("sh-dup", "BLANKET", "OPEN", 2, 2L),
                image("sh-dup", "BLANKET", "OPEN", -2, 3L)
        );
        DynamodbEvent.DynamodbStreamRecord duplicate = modifyRecord(
                "evt-1", "100010",
                image("sh-dup", "BLANKET", "OPEN", 2, 2L),
                image("sh-dup", "BLANKET", "OPEN", -2, 3L)
        );
        DynamodbEvent.DynamodbStreamRecord staleOutOfOrder = modifyRecord(
                "evt-stale", "100009",
                image("sh-dup", "BLANKET", "OPEN", -1, 4L),
                image("sh-dup", "BLANKET", "OPEN", -2, 3L)
        );

        StreamsEventResponse response = handler.handleRequest(
                eventOf(newer, duplicate, staleOutOfOrder), context
        );

        assertTrue(response.getBatchItemFailures().isEmpty());
        verify(claimReviewService, times(2)).reconcileRequest("sh-dup", "BLANKET", null);
    }

    @Test
    void emptyAndNullEventBatchesReturnEmptyFailures() {
        StreamsEventResponse nullResponse = handler.handleRequest(null, context);
        assertTrue(nullResponse.getBatchItemFailures().isEmpty());

        DynamodbEvent empty = new DynamodbEvent();
        empty.setRecords(Collections.emptyList());
        StreamsEventResponse emptyResponse = handler.handleRequest(empty, context);
        assertTrue(emptyResponse.getBatchItemFailures().isEmpty());
        verifyNoInteractions(claimReviewService);
    }

    @Test
    void convertsAllSupportedAttributeValueTypes() {
        Map<String, AttributeValue> src = new LinkedHashMap<>();
        src.put("str", new AttributeValue().withS("hello"));
        src.put("num", new AttributeValue().withN("42"));
        src.put("boolVal", new AttributeValue().withBOOL(true));
        src.put("nullVal", new AttributeValue().withNULL(true));
        src.put("strSet", new AttributeValue().withSS("A", "B"));
        src.put("numSet", new AttributeValue().withNS("1", "2"));
        src.put("binSet", new AttributeValue().withBS(
                ByteBuffer.wrap("bin".getBytes(StandardCharsets.UTF_8))
        ));
        src.put("listVal", new AttributeValue().withL(
                new AttributeValue().withS("x"),
                new AttributeValue().withN("9")
        ));
        src.put("mapVal", new AttributeValue().withM(Map.of(
                "nested", new AttributeValue().withS("ok")
        )));

        Map<String, software.amazon.awssdk.services.dynamodb.model.AttributeValue> converted =
                ShelterRequestStreamLambdaHandler.convertImage(src);

        assertEquals("hello", converted.get("str").s());
        assertEquals("42", converted.get("num").n());
        assertEquals(Boolean.TRUE, converted.get("boolVal").bool());
        assertEquals(Boolean.TRUE, converted.get("nullVal").nul());
        assertEquals(List.of("A", "B"), converted.get("strSet").ss());
        assertEquals(List.of("1", "2"), converted.get("numSet").ns());
        assertEquals("bin", converted.get("binSet").bs().get(0).asUtf8String());
        assertEquals(2, converted.get("listVal").l().size());
        assertEquals("ok", converted.get("mapVal").m().get("nested").s());
    }

    @Test
    void malformedRecordsAreReportedInBatchItemFailuresNotSilentlyDropped() {
        DynamodbEvent.DynamodbStreamRecord missingDynamodb = new DynamodbEvent.DynamodbStreamRecord();
        missingDynamodb.setEventID("evt-bad-1");
        missingDynamodb.setEventName("MODIFY");

        DynamodbEvent.DynamodbStreamRecord emptyAttr = modifyRecord(
                "evt-bad-2", "seq-bad-2",
                Map.of("bad", new AttributeValue()),
                image("sh-1", "BLANKET", "CLOSED", 0, 2L)
        );

        StreamsEventResponse response = handler.handleRequest(eventOf(missingDynamodb, emptyAttr), context);

        assertEquals(2, response.getBatchItemFailures().size());
        assertEquals("evt-bad-1", response.getBatchItemFailures().get(0).getItemIdentifier());
        assertEquals("seq-bad-2", response.getBatchItemFailures().get(1).getItemIdentifier());
        verifyNoInteractions(claimReviewService);
    }

    @Test
    void partialBatchFailureReturnsOnlyFailedSequenceNumber() {
        when(claimReviewService.reconcileRequest("sh-ok-1", "BLANKET", null))
                .thenReturn(Collections.emptyList());
        when(claimReviewService.reconcileRequest(eq("sh-fail"), eq("BLANKET"), isNull()))
                .thenThrow(new RuntimeException("Transient DynamoDB error"));
        when(claimReviewService.reconcileRequest("sh-ok-2", "JACKET", null))
                .thenReturn(Collections.emptyList());

        DynamodbEvent event = eventOf(
                modifyRecord("evt-ok-1", "seq-100",
                        image("sh-ok-1", "BLANKET", "OPEN", 1, 1L),
                        image("sh-ok-1", "BLANKET", "CLOSED", 1, 2L)),
                modifyRecord("evt-fail", "seq-200",
                        image("sh-fail", "BLANKET", "OPEN", 1, 1L),
                        image("sh-fail", "BLANKET", "OPEN", -2, 2L)),
                modifyRecord("evt-ok-2", "seq-300",
                        image("sh-ok-2", "JACKET", "OPEN", 1, 1L),
                        image("sh-ok-2", "JACKET", "CLOSED", 1, 2L))
        );

        StreamsEventResponse response = handler.handleRequest(event, context);

        assertEquals(1, response.getBatchItemFailures().size());
        assertEquals("seq-200", response.getBatchItemFailures().get(0).getItemIdentifier());
        verify(claimReviewService).reconcileRequest("sh-ok-1", "BLANKET", null);
        verify(claimReviewService).reconcileRequest("sh-fail", "BLANKET", null);
        verify(claimReviewService).reconcileRequest("sh-ok-2", "JACKET", null);
    }

    private static DynamodbEvent eventOf(DynamodbEvent.DynamodbStreamRecord... records) {
        DynamodbEvent event = new DynamodbEvent();
        event.setRecords(List.of(records));
        return event;
    }

    private static DynamodbEvent.DynamodbStreamRecord modifyRecord(
            String eventId,
            String sequenceNumber,
            Map<String, AttributeValue> oldImage,
            Map<String, AttributeValue> newImage) {
        DynamodbEvent.DynamodbStreamRecord record = new DynamodbEvent.DynamodbStreamRecord();
        record.setEventID(eventId);
        record.setEventName("MODIFY");
        record.setDynamodb(streamRecord(sequenceNumber, oldImage, newImage));
        return record;
    }

    private static StreamRecord streamRecord(
            String sequenceNumber,
            Map<String, AttributeValue> oldImage,
            Map<String, AttributeValue> newImage) {
        StreamRecord sr = new StreamRecord();
        sr.setSequenceNumber(sequenceNumber);
        sr.setOldImage(oldImage);
        sr.setNewImage(newImage);
        return sr;
    }

    private static Map<String, AttributeValue> image(
            String shelterId, String itemType, String status, int remainingNeed, long version) {
        Map<String, AttributeValue> map = new LinkedHashMap<>();
        map.put("shelterId", new AttributeValue().withS(shelterId));
        map.put("itemType", new AttributeValue().withS(itemType));
        map.put("status", new AttributeValue().withS(status));
        map.put("remainingNeed", new AttributeValue().withN(Integer.toString(remainingNeed)));
        map.put("version", new AttributeValue().withN(Long.toString(version)));
        return map;
    }
}
