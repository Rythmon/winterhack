package com.blanketrun.stream;

import com.amazonaws.services.lambda.runtime.events.DynamodbEvent;
import com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue;
import com.amazonaws.services.lambda.runtime.events.models.dynamodb.StreamRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClaimsExpiryStreamHandlerTest {

    @Mock
    private DynamoDbClient dynamoDbClient;

    @Test
    void handleRequest_reconcilesNewlyExpiredClaim() {
        ClaimsExpiryStreamHandler handler = new ClaimsExpiryStreamHandler(
                dynamoDbClient, "BlanketRun_Claims", "BlanketRun_ShelterRequests");

        DynamodbEvent event = eventWith(List.of(
                modifyRecord("HOLD", "EXPIRED", "clm-1", "sh-1", "BLANKET", 12, false)));

        Map<String, Object> result = handler.handleRequest(event, null);

        assertThat(result).containsEntry("seen", 1).containsEntry("reconciled", 1).containsEntry("skipped", 0);
        verify(dynamoDbClient).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void handleRequest_skipsAlreadyReconciledAndNonExpiredRecords() {
        ClaimsExpiryStreamHandler handler = new ClaimsExpiryStreamHandler(
                dynamoDbClient, "BlanketRun_Claims", "BlanketRun_ShelterRequests");

        DynamodbEvent event = eventWith(List.of(
                modifyRecord("CLAIMED", "EXPIRED", "clm-1", "sh-1", "BLANKET", 5, true),
                modifyRecord("CLAIMED", "PICKED_UP", "clm-2", "sh-1", "BLANKET", 5, false)));

        Map<String, Object> result = handler.handleRequest(event, null);

        assertThat(result).containsEntry("seen", 2).containsEntry("reconciled", 0).containsEntry("skipped", 2);
        verifyNoInteractions(dynamoDbClient);
    }

    @Test
    void handleRequest_treatsTransactionCanceledAsAlreadyReconciled() {
        when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(TransactionCanceledException.builder().message("already reconciled").build());

        ClaimsExpiryStreamHandler handler = new ClaimsExpiryStreamHandler(
                dynamoDbClient, "BlanketRun_Claims", "BlanketRun_ShelterRequests");

        DynamodbEvent event = eventWith(List.of(
                modifyRecord("CLAIMED", "EXPIRED", "clm-1", "sh-1", "BLANKET", 8, false)));

        Map<String, Object> result = handler.handleRequest(event, null);

        assertThat(result).containsEntry("reconciled", 0).containsEntry("skipped", 1);
    }

    private static DynamodbEvent eventWith(List<DynamodbEvent.DynamodbStreamRecord> records) {
        DynamodbEvent event = new DynamodbEvent();
        event.setRecords(records);
        return event;
    }

    private static DynamodbEvent.DynamodbStreamRecord modifyRecord(
            String oldStatus, String newStatus, String claimId, String shelterId, String itemType, int qty, boolean reconciled) {
        DynamodbEvent.DynamodbStreamRecord rec = new DynamodbEvent.DynamodbStreamRecord();
        rec.setEventName("MODIFY");
        StreamRecord ddb = new StreamRecord();
        ddb.setOldImage(Map.of("status", new AttributeValue().withS(oldStatus)));
        ddb.setNewImage(Map.of(
                "claimId", new AttributeValue().withS(claimId),
                "shelterId", new AttributeValue().withS(shelterId),
                "itemType", new AttributeValue().withS(itemType),
                "qty", new AttributeValue().withN(Integer.toString(qty)),
                "status", new AttributeValue().withS(newStatus),
                "shelterRequestReconciled", new AttributeValue().withBOOL(reconciled)));
        rec.setDynamodb(ddb);
        return rec;
    }
}
