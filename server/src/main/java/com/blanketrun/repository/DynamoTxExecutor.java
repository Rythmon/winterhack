package com.blanketrun.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.util.concurrent.ThreadLocalRandom;

@Component
public class DynamoTxExecutor {
    private static final Logger log = LoggerFactory.getLogger(DynamoTxExecutor.class);
    private static final int MAX_ATTEMPTS = 3;
    private static final long BASE_BACKOFF_MS = 50L;

    private final DynamoDbClient dynamoDbClient;

    public DynamoTxExecutor(DynamoDbClient dynamoDbClient) {
        this.dynamoDbClient = dynamoDbClient;
    }

    public void execute(TransactWriteItemsRequest request){
        for(int attempt = 1;attempt<=MAX_ATTEMPTS;attempt++){
            try {
                dynamoDbClient.transactWriteItems(request);
                return;
            } catch (TransactionCanceledException ex){
                boolean isConflict=ex.hasCancellationReasons() &&
                        ex.cancellationReasons().stream()
                                .anyMatch(r -> "TransactionConflict".equals(r.code()));

                if (!isConflict || attempt == MAX_ATTEMPTS) {
                    throw ex;
                }

                long delayMs = BASE_BACKOFF_MS * attempt + ThreadLocalRandom.current().nextLong(20, 60);
                log.warn("DynamoDB TransactionConflict on attempt {}/{}; retrying in {}ms",
                        attempt, MAX_ATTEMPTS, delayMs);

                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ex;
                }
            }
        }
    }
}
