package com.blanketrun.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.ResourceNotFoundException;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ShelterRequestRepository;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

class ShelterRequestServiceTest {

    private DynamoDbClient dynamoDbClient;
    private DynamoDbProperties properties;
    private ShelterRequestRepository repository;
    private ShelterRequestService service;

    @BeforeEach
    void setUp() {
        dynamoDbClient = mock(DynamoDbClient.class);
        properties = new DynamoDbProperties();
        repository = mock(ShelterRequestRepository.class);
        service = new ShelterRequestService(dynamoDbClient, properties, repository);
    }

    @Test
    void createRequestSetsInitialFieldsIsoTimestampAndCondition() {
        when(dynamoDbClient.putItem(any(PutItemRequest.class)))
                .thenReturn(PutItemResponse.builder().build());

        ShelterRequest created = service.upsertRequest("sh-1", "BLANKET", 20, 0L);

        assertEquals("sh-1", created.getShelterId());
        assertEquals("BLANKET", created.getItemType());
        assertEquals(20, created.getNeeded());
        assertEquals(0, created.getFulfilled());
        assertEquals(0, created.getInTransit());
        assertEquals(20, created.getRemainingNeed());
        assertEquals(20, created.getUnfulfilled());
        assertEquals("OPEN", created.getStatus());
        assertEquals("sh-1#BLANKET", created.getShelterItemKey());
        assertEquals(1L, created.getVersion());
        assertNotNull(Instant.parse(created.getUpdatedAt()));

        ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(dynamoDbClient).putItem(captor.capture());
        PutItemRequest put = captor.getValue();
        assertEquals("BlanketRun_ShelterRequests", put.tableName());
        assertEquals(
                "attribute_not_exists(shelterId) AND attribute_not_exists(itemType)",
                put.conditionExpression()
        );
    }

    @Test
    void updateRequestPreservesInTransitAndKeepsOpenWhenRemainingNeedIsZeroButNotFulfilled() {
        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setNeeded(20);
        existing.setFulfilled(4);
        existing.setInTransit(6);
        existing.setRemainingNeed(10);
        existing.setUnfulfilled(16);
        existing.setStatus(ShelterRequest.STATUS_OPEN);
        existing.setVersion(2L);

        when(repository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.empty());
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build());

        // needed = 10, fulfilled = 4, inTransit = 6 -> remainingNeed = 0, unfulfilled = 6 -> still OPEN!
        ShelterRequest result = service.upsertRequest("sh-1", "BLANKET", 10, 2L);

        assertEquals(0, result.getRemainingNeed());
        assertEquals(6, result.getUnfulfilled());
        assertEquals(6, result.getInTransit());
        assertEquals("OPEN", result.getStatus());
        assertEquals(3L, result.getVersion());

        ArgumentCaptor<UpdateItemRequest> captor = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoDbClient).updateItem(captor.capture());
        UpdateItemRequest req = captor.getValue();
        assertEquals("BlanketRun_ShelterRequests", req.tableName());
        assertEquals(
                "version = :expectedVersion AND fulfilled = :expectedFulfilled "
                        + "AND inTransit = :expectedInTransit",
                req.conditionExpression()
        );
        assertEquals("OPEN", req.expressionAttributeValues().get(":status").s());
        assertEquals("0", req.expressionAttributeValues().get(":remainingNeed").n());
        assertEquals("6", req.expressionAttributeValues().get(":unfulfilled").n());
    }

    @Test
    void updateRequestAllowsNegativeRemainingNeedWhenNeededLoweredMidRoute() {
        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setNeeded(20);
        existing.setFulfilled(4);
        existing.setInTransit(10);
        existing.setStatus(ShelterRequest.STATUS_OPEN);
        existing.setVersion(2L);

        when(repository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.empty());
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build());

        // needed = 8 >= fulfilled (4), but 8 - 4 - 10 = -6 remainingNeed
        ShelterRequest result = service.upsertRequest("sh-1", "BLANKET", 8, 2L);

        assertEquals(-6, result.getRemainingNeed());
        assertEquals(4, result.getUnfulfilled());
        assertEquals("OPEN", result.getStatus());
    }

    @Test
    void updateRequestMarksFulfilledOnlyWhenFulfilledMeetsNeeded() {
        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setNeeded(15);
        existing.setFulfilled(10);
        existing.setInTransit(0);
        existing.setStatus(ShelterRequest.STATUS_OPEN);
        existing.setVersion(3L);

        when(repository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.empty());
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build());

        ShelterRequest result = service.upsertRequest("sh-1", "BLANKET", 10, 3L);

        assertEquals(0, result.getRemainingNeed());
        assertEquals(0, result.getUnfulfilled());
        assertEquals("FULFILLED", result.getStatus());
    }

    @Test
    void updateRequestPreservesClosedStatusWithoutSilentlyReopening() {
        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setNeeded(10);
        existing.setFulfilled(2);
        existing.setInTransit(0);
        existing.setStatus(ShelterRequest.STATUS_CLOSED);
        existing.setVersion(4L);

        when(repository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.empty());
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build());

        ShelterRequest result = service.upsertRequest("sh-1", "BLANKET", 25, 4L);

        assertEquals("CLOSED", result.getStatus());
        assertEquals(23, result.getRemainingNeed());
        assertEquals(23, result.getUnfulfilled());
    }

    @Test
    void updateRequestRejectsStaleVersion() {
        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setFulfilled(0);
        existing.setInTransit(0);
        existing.setVersion(4L);
        when(repository.findById("sh-1", "BLANKET")).thenReturn(Optional.of(existing));

        assertThrows(
                ConflictException.class,
                () -> service.upsertRequest("sh-1", "BLANKET", 25, 3L)
        );
        verify(dynamoDbClient, never()).updateItem(any(UpdateItemRequest.class));
    }

    @Test
    void updateRequestRejectsNeededBelowFulfilled() {
        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setFulfilled(8);
        existing.setInTransit(2);
        existing.setVersion(2L);
        when(repository.findById("sh-1", "BLANKET")).thenReturn(Optional.of(existing));

        ConflictException ex = assertThrows(
                ConflictException.class,
                () -> service.upsertRequest("sh-1", "BLANKET", 7, 2L)
        );
        assertTrue(ex.getMessage().contains("fulfilled"));
        verify(dynamoDbClient, never()).updateItem(any(UpdateItemRequest.class));
    }

    @Test
    void updateRequestThrowsConflictWhenDynamoDbConditionalCheckFailsConcurrently() {
        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setFulfilled(2);
        existing.setInTransit(2);
        existing.setVersion(1L);
        when(repository.findById("sh-1", "BLANKET")).thenReturn(Optional.of(existing));
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(ConditionalCheckFailedException.builder().message("stale").build());

        assertThrows(
                ConflictException.class,
                () -> service.upsertRequest("sh-1", "BLANKET", 15, 1L)
        );
    }

    @Test
    void upsertRejectsInvalidInputsAndMissingRequestOnUpdate() {
        assertThrows(
                IllegalArgumentException.class,
                () -> service.upsertRequest("sh-1", "BLANKET", -1, 0L)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> service.upsertRequest("sh-1", "BLANKET", null, 0L)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> service.upsertRequest("sh-1", "BLANKET", 10, -1L)
        );

        when(repository.findById("sh-1", "BLANKET")).thenReturn(Optional.empty());
        assertThrows(
                ResourceNotFoundException.class,
                () -> service.upsertRequest("sh-1", "BLANKET", 10, 1L)
        );
    }

    @Test
    void closeRequestTransitionsToClosedPreservingQuantitiesAndBumpingVersion() {
        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setNeeded(20);
        existing.setFulfilled(4);
        existing.setInTransit(6);
        existing.setRemainingNeed(10);
        existing.setUnfulfilled(16);
        existing.setStatus(ShelterRequest.STATUS_OPEN);
        existing.setVersion(2L);

        when(repository.findById("sh-1", "BLANKET"))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.empty());
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenReturn(UpdateItemResponse.builder().build());

        ShelterRequest closed = service.closeRequest("sh-1", "BLANKET", 2L);

        assertEquals(ShelterRequest.STATUS_CLOSED, closed.getStatus());
        assertEquals(3L, closed.getVersion());
        assertEquals(20, closed.getNeeded());
        assertEquals(4, closed.getFulfilled());
        assertEquals(6, closed.getInTransit());
        assertEquals(10, closed.getRemainingNeed());
        assertNotNull(Instant.parse(closed.getUpdatedAt()));

        ArgumentCaptor<UpdateItemRequest> captor = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoDbClient).updateItem(captor.capture());
        UpdateItemRequest req = captor.getValue();
        assertEquals("BlanketRun_ShelterRequests", req.tableName());
        assertEquals("version = :expectedVersion AND #status <> :closedStatus", req.conditionExpression());
        assertEquals("SET #status = :closedStatus, version = version + :one, updatedAt = :now", req.updateExpression());
    }

    @Test
    void closeRequestRejectsStaleVersionAlreadyClosedInvalidInputsAndConcurrentFailure() {
        assertThrows(
                IllegalArgumentException.class,
                () -> service.closeRequest("sh-1", "BLANKET", 0L)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> service.closeRequest("sh-1", "BLANKET", null)
        );

        when(repository.findById("sh-1", "BLANKET")).thenReturn(Optional.empty());
        assertThrows(
                ResourceNotFoundException.class,
                () -> service.closeRequest("sh-1", "BLANKET", 1L)
        );

        ShelterRequest existing = new ShelterRequest();
        existing.setShelterId("sh-1");
        existing.setItemType("BLANKET");
        existing.setStatus(ShelterRequest.STATUS_OPEN);
        existing.setVersion(4L);
        when(repository.findById("sh-1", "BLANKET")).thenReturn(Optional.of(existing));

        assertThrows(
                ConflictException.class,
                () -> service.closeRequest("sh-1", "BLANKET", 3L)
        );

        existing.setStatus(ShelterRequest.STATUS_CLOSED);
        assertThrows(
                ConflictException.class,
                () -> service.closeRequest("sh-1", "BLANKET", 4L)
        );

        existing.setStatus(ShelterRequest.STATUS_OPEN);
        when(dynamoDbClient.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(ConditionalCheckFailedException.builder().message("race").build());
        assertThrows(
                ConflictException.class,
                () -> service.closeRequest("sh-1", "BLANKET", 4L)
        );
    }
}
