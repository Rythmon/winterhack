package com.blanketrun.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Repository
public class WorkflowStore {
    public record Row(String pk, String sk, long version, Map<String, Object> data) {}

    private final DynamoDbClient db;
    private final ObjectMapper json;
    private final String table;

    public WorkflowStore(DynamoDbClient db, ObjectMapper json,
                         @Value("${dynamodb.table.workflow:BlanketRun_Workflow}") String table) {
        this.db = db;
        this.json = json;
        this.table = table;
    }

    public static AttributeValue s(String value) { return AttributeValue.fromS(value); }
    public static AttributeValue n(long value) { return AttributeValue.fromN(Long.toString(value)); }
    public String table() { return table; }
    public static String str(Map<String, Object> data, String key) { return String.valueOf(data.getOrDefault(key, "")); }
    public static int integer(Map<String, Object> data, String key) {
        Object value = data.get(key);
        return value instanceof Number number ? number.intValue() : value == null ? 0 : Integer.parseInt(value.toString());
    }

    public Row get(String pk, String sk) {
        Map<String, AttributeValue> item = db.getItem(GetItemRequest.builder().tableName(table)
                .key(Map.of("pk", s(pk), "sk", s(sk))).consistentRead(true).build()).item();
        return item == null || item.isEmpty() ? null : decode(item);
    }

    public List<Row> partition(String pk, String prefix) {
        return query(null, "pk = :pk" + (prefix == null ? "" : " AND begins_with(sk, :prefix)"),
                prefix == null ? Map.of(":pk", s(pk)) : Map.of(":pk", s(pk), ":prefix", s(prefix)), true);
    }

    public List<Row> index(String index, String value) {
        return query(index, index.equals("g1-index") ? "g1pk = :pk" : "g3pk = :pk",
                Map.of(":pk", s(value)), false);
    }

    private List<Row> query(String index, String condition, Map<String, AttributeValue> values, boolean consistent) {
        List<Row> out = new ArrayList<>();
        Map<String, AttributeValue> start = null;
        do {
            QueryRequest.Builder builder = QueryRequest.builder().tableName(table).keyConditionExpression(condition)
                    .expressionAttributeValues(values).consistentRead(consistent);
            if (index != null) builder.indexName(index);
            if (start != null && !start.isEmpty()) builder.exclusiveStartKey(start);
            QueryResponse response = db.query(builder.build());
            response.items().forEach(item -> out.add(decode(item)));
            start = response.lastEvaluatedKey();
        } while (start != null && !start.isEmpty());
        return out;
    }

    public Map<String, AttributeValue> item(String pk, String sk, long version, Map<String, Object> data,
                                             String g1pk, String g1sk, String g3pk, String g3sk) {
        try {
            Map<String, AttributeValue> item = new HashMap<>();
            item.put("pk", s(pk)); item.put("sk", s(sk)); item.put("version", n(version));
            item.put("payload", s(json.writeValueAsString(data)));
            if (g1pk != null) { item.put("g1pk", s(g1pk)); item.put("g1sk", s(g1sk)); }
            if (g3pk != null) { item.put("g3pk", s(g3pk)); item.put("g3sk", s(g3sk)); }
            return item;
        } catch (Exception e) { throw new IllegalArgumentException("Cannot serialize workflow record", e); }
    }

    public TransactWriteItem put(String pk, String sk, long nextVersion, Map<String, Object> data,
                                 String g1pk, String g1sk, String g3pk, String g3sk, Long expectedVersion) {
        Put.Builder builder = Put.builder().tableName(table).item(item(pk, sk, nextVersion, data, g1pk, g1sk, g3pk, g3sk));
        if (expectedVersion == null) builder.conditionExpression("attribute_not_exists(pk)");
        else builder.conditionExpression("#v = :expected").expressionAttributeNames(Map.of("#v", "version"))
                .expressionAttributeValues(Map.of(":expected", n(expectedVersion)));
        return TransactWriteItem.builder().put(builder.build()).build();
    }

    public void transact(List<TransactWriteItem> items) {
        db.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(items).build());
    }

    private Row decode(Map<String, AttributeValue> item) {
        try {
            Map<String, Object> data = json.readValue(item.get("payload").s(), new TypeReference<>() {});
            return new Row(item.get("pk").s(), item.get("sk").s(), Long.parseLong(item.get("version").n()), data);
        } catch (Exception e) { throw new IllegalStateException("Cannot parse workflow record", e); }
    }
}
