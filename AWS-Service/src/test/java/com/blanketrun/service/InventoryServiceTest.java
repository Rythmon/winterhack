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
import com.blanketrun.model.InventoryItem;
import com.blanketrun.model.StockLedgerEntry;
import com.blanketrun.repository.InventoryRepository;
import com.blanketrun.repository.StockLedgerRepository;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

class InventoryServiceTest {

    private DynamoDbClient dynamoDbClient;
    private DynamoDbProperties properties;
    private InventoryRepository inventoryRepository;
    private StockLedgerRepository stockLedgerRepository;
    private InventoryService inventoryService;

    @BeforeEach
    void setUp() {
        dynamoDbClient = mock(DynamoDbClient.class);
        properties = new DynamoDbProperties();
        inventoryRepository = mock(InventoryRepository.class);
        stockLedgerRepository = mock(StockLedgerRepository.class);
        inventoryService = new InventoryService(
                dynamoDbClient, properties, inventoryRepository, stockLedgerRepository
        );
    }

    @Test
    void recordDonationUpdatesAvailableAndTotalDonatedAndAppendsLedgerAtomically() {
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());

        InventoryItem updated = new InventoryItem();
        updated.setCpId("cp-1");
        updated.setItemType("BLANKET");
        updated.setAvailable(15);
        updated.setTotalDonated(15);
        updated.setReserved(0);
        updated.setDelivered(0);
        updated.setVersion(1L);
        when(inventoryRepository.findById("cp-1", "BLANKET")).thenReturn(Optional.of(updated));

        InventoryItem result = inventoryService.recordDonation(
                "cp-1", "BLANKET", 15, "Winter drive", "coord-1", "evt-100"
        );

        assertEquals(15, result.getAvailable());
        assertEquals(15, result.getTotalDonated());

        ArgumentCaptor<TransactWriteItemsRequest> captor =
                ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamoDbClient).transactWriteItems(captor.capture());

        TransactWriteItemsRequest tx = captor.getValue();
        assertEquals(2, tx.transactItems().size());

        TransactWriteItem item0 = tx.transactItems().get(0);
        Update update = item0.update();
        assertNotNull(update);
        assertEquals("BlanketRun_Stock", update.tableName());
        assertEquals("cp-1", update.key().get("cpId").s());
        assertEquals("BLANKET", update.key().get("itemType").s());
        assertTrue(update.updateExpression().contains("if_not_exists(available, :zero) + :qty"));
        assertTrue(update.updateExpression().contains("if_not_exists(totalDonated, :zero) + :qty"));
        assertTrue(update.updateExpression().contains("if_not_exists(reserved, :zero)"));
        assertTrue(update.updateExpression().contains("if_not_exists(delivered, :zero)"));
        assertEquals("15", update.expressionAttributeValues().get(":qty").n());
        // Verify ISO-8601 UTC timestamp
        assertNotNull(Instant.parse(update.expressionAttributeValues().get(":now").s()));

        TransactWriteItem item1 = tx.transactItems().get(1);
        Put put = item1.put();
        assertNotNull(put);
        assertEquals("BlanketRun_StockLedger", put.tableName());
        assertEquals("attribute_not_exists(eventKey)", put.conditionExpression());
        assertEquals("cp-1", put.item().get("cpId").s());
        assertEquals("DONATION#evt-100", put.item().get("eventKey").s());
        assertEquals("evt-100", put.item().get("eventId").s());
        assertEquals("DONATION", put.item().get("eventType").s());
        assertEquals("BLANKET", put.item().get("itemType").s());
        assertEquals("15", put.item().get("qty").n());
        assertEquals("coord-1", put.item().get("actorId").s());
        assertEquals("Winter drive", put.item().get("note").s());
        assertNotNull(Instant.parse(put.item().get("createdAt").s()));
    }

    @Test
    void recordDonationReturnsExistingStockOnMatchingIdempotentRetry() {
        TransactionCanceledException txEx = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build()
                ))
                .message("Transaction cancelled")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(txEx);

        StockLedgerEntry existingLedger = new StockLedgerEntry();
        existingLedger.setCpId("cp-1");
        existingLedger.setEventKey("DONATION#evt-dup");
        existingLedger.setEventType("DONATION");
        existingLedger.setItemType("BLANKET");
        existingLedger.setQty(10);
        existingLedger.setActorId("coord-1");
        existingLedger.setNote("Winter drive");
        when(stockLedgerRepository.findById("cp-1", "DONATION#evt-dup"))
                .thenReturn(Optional.of(existingLedger));

        InventoryItem currentStock = new InventoryItem();
        currentStock.setCpId("cp-1");
        currentStock.setItemType("BLANKET");
        currentStock.setAvailable(10);
        currentStock.setTotalDonated(10);
        when(inventoryRepository.findById("cp-1", "BLANKET")).thenReturn(Optional.of(currentStock));

        InventoryItem result = inventoryService.recordDonation(
                "cp-1", "BLANKET", 10, "Winter drive", "coord-1", "evt-dup"
        );

        assertEquals(10, result.getAvailable());
        assertEquals(10, result.getTotalDonated());
    }

    @Test
    void recordDonationThrowsConflictWhenEventIdReusedWithDifferentQtyOrItemType() {
        TransactionCanceledException txEx = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build()
                ))
                .message("Transaction cancelled")
                .build();
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(txEx);

        StockLedgerEntry existingLedger = new StockLedgerEntry();
        existingLedger.setCpId("cp-1");
        existingLedger.setEventKey("DONATION#evt-dup");
        existingLedger.setEventType("DONATION");
        existingLedger.setItemType("BLANKET");
        existingLedger.setQty(10);
        existingLedger.setActorId("coord-1");
        when(stockLedgerRepository.findById("cp-1", "DONATION#evt-dup"))
                .thenReturn(Optional.of(existingLedger));

        // Different quantity
        assertThrows(
                ConflictException.class,
                () -> inventoryService.recordDonation(
                        "cp-1", "BLANKET", 20, null, "coord-1", "evt-dup"
                )
        );
        // Different itemType
        assertThrows(
                ConflictException.class,
                () -> inventoryService.recordDonation(
                        "cp-1", "JACKET", 10, null, "coord-1", "evt-dup"
                )
        );
    }

    @Test
    void recordDonationRejectsNullZeroAndNegativeQuantities() {
        assertThrows(
                IllegalArgumentException.class,
                () -> inventoryService.recordDonation("cp-1", "BLANKET", null, null, "evt-1")
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> inventoryService.recordDonation("cp-1", "BLANKET", 0, null, "evt-2")
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> inventoryService.recordDonation("cp-1", "BLANKET", -5, null, "evt-3")
        );

        verify(dynamoDbClient, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void recordDonationThrowsConflictOnGenericTransactionFailure() {
        TransactionCanceledException txEx = TransactionCanceledException.builder()
                .cancellationReasons(Arrays.asList(
                        CancellationReason.builder().code("TransactionConflict").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .message("Transaction conflict")
                .build();

        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(txEx);

        assertThrows(
                ConflictException.class,
                () -> inventoryService.recordDonation("cp-1", "BLANKET", 10, null, "evt-retry")
        );
        verify(stockLedgerRepository, never()).findById(any(), any());
    }
}
