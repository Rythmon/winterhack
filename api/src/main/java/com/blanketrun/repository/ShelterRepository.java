package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.Shelter;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;

import java.util.List;
import java.util.Optional;
@Repository
public class ShelterRepository {
    private final DynamoDbTable<Shelter> table;

    public ShelterRepository(DynamoDbEnhancedClient enhancedClient, TableNames tableNames) {
        this.table = enhancedClient.table(
                tableNames.shelters(),
                TableSchema.fromBean(Shelter.class)
        );
    }

    public List<Shelter> findAll(){
        return table.scan().items().stream().toList();
    }

    public Optional<Shelter> findById(String shelterId){
        Key key = Key.builder()
                .partitionValue(shelterId)
                .build();
        return Optional.ofNullable(table.getItem(key));
    }
}
