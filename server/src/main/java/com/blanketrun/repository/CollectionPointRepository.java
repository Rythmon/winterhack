package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.CollectionPoint;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;

import java.util.List;
import java.util.Optional;

@Repository
public class CollectionPointRepository {
    private final DynamoDbTable<CollectionPoint> table;

    public CollectionPointRepository(DynamoDbEnhancedClient enhancedClient, TableNames tableNames) {
        this.table = enhancedClient.table(
                tableNames.collectionPoints(),
                TableSchema.fromBean(CollectionPoint.class)
        );
    }

    public List<CollectionPoint> findAll(){
        return table.scan().items().stream().toList();
    }

    public Optional<CollectionPoint> findById(String cpId) {
        Key key = Key.builder()
                .partitionValue(cpId)
                .build();
        return Optional.ofNullable(table.getItem(key));
    }

}


