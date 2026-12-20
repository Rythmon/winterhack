package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.VolunteerDonationRequest;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.PutItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class VolunteerDonationRequestRepository {

    private final DynamoDbClient dynamoDbClient;
    private final TableNames tableNames;
    private final DynamoDbTable<VolunteerDonationRequest> table;
    private final DynamoDbIndex<VolunteerDonationRequest> volunteerIndex;
    private final DynamoDbIndex<VolunteerDonationRequest> statusIndex;

    public VolunteerDonationRequestRepository(
            DynamoDbClient dynamoDbClient,
            DynamoDbEnhancedClient enhancedClient,
            TableNames tableNames) {
        this.dynamoDbClient = dynamoDbClient;
        this.tableNames = tableNames;
        this.table = enhancedClient.table(tableNames.donationRequests(), TableSchema.fromBean(VolunteerDonationRequest.class));
        this.volunteerIndex = table.index("volunteerId-index");
        this.statusIndex = table.index("status-index");
    }

    public void create(VolunteerDonationRequest req) {
        Expression condition = Expression.builder()
                .expression("attribute_not_exists(requestId)")
                .build();
        table.putItem(PutItemEnhancedRequest.builder(VolunteerDonationRequest.class)
                .item(req)
                .conditionExpression(condition)
                .build());
    }

    public Optional<VolunteerDonationRequest> findById(String requestId) {
        return Optional.ofNullable(table.getItem(Key.builder().partitionValue(requestId).build()));
    }

    public List<VolunteerDonationRequest> findByVolunteerId(String volunteerId) {
        QueryEnhancedRequest req = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.keyEqualTo(Key.builder().partitionValue(volunteerId).build()))
                .scanIndexForward(false)
                .build();
        return volunteerIndex.query(req).stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    public List<VolunteerDonationRequest> findByStatus(String status) {
        QueryEnhancedRequest req = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.keyEqualTo(Key.builder().partitionValue(status).build()))
                .scanIndexForward(false)
                .build();
        return statusIndex.query(req).stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    public VolunteerDonationRequest decide(String requestId, String nextStatus, String actorId, String nowIso) {
        try {
            UpdateItemResponse res = dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(tableNames.donationRequests())
                    .key(Map.of("requestId", AttributeValue.fromS(requestId)))
                    .updateExpression("SET #status = :next, decidedBy = :actor, updatedAt = :now, #v = #v + :one")
                    .conditionExpression("attribute_exists(requestId) AND #status = :pending")
                    .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                    .expressionAttributeValues(Map.of(
                            ":next", AttributeValue.fromS(nextStatus),
                            ":pending", AttributeValue.fromS("PENDING"),
                            ":actor", AttributeValue.fromS(actorId),
                            ":now", AttributeValue.fromS(nowIso),
                            ":one", AttributeValue.fromN("1")))
                    .returnValues(ReturnValue.ALL_NEW)
                    .build());
            return fromAttributes(res.attributes());
        } catch (ConditionalCheckFailedException ex) {
            VolunteerDonationRequest existing = findById(requestId)
                    .orElseThrow(() -> new NotFoundException("Donation request not found: " + requestId, Map.of("id", requestId)));
            throw new ConflictException(
                    "REQUEST_ALREADY_DECIDED",
                    "Donation request has already been decided",
                    Map.of("id", requestId, "status", existing.getStatus()));
        }
    }

    public void recordDonation(String requestId, int qty, String nowIso) {
        if (requestId == null || requestId.isBlank() || qty <= 0) return;

        for (int attempt = 0; attempt < 3; attempt++) {
            Optional<VolunteerDonationRequest> opt = findById(requestId);
            if (opt.isEmpty()) return;
            VolunteerDonationRequest current = opt.get();
            int nextDonated = current.getDonated() + qty;
            String nextStatus = nextDonated >= current.getQuantity() ? "FULFILLED" : current.getStatus();
            try {
                dynamoDbClient.updateItem(UpdateItemRequest.builder()
                        .tableName(tableNames.donationRequests())
                        .key(Map.of("requestId", AttributeValue.fromS(requestId)))
                        .updateExpression("SET donated = :donated, #status = :nextStatus, updatedAt = :now, #v = #v + :one")
                        .conditionExpression("attribute_exists(requestId) AND #v = :expectedVersion")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":donated", AttributeValue.fromN(Integer.toString(nextDonated)),
                                ":nextStatus", AttributeValue.fromS(nextStatus),
                                ":now", AttributeValue.fromS(nowIso),
                                ":one", AttributeValue.fromN("1"),
                                ":expectedVersion", AttributeValue.fromN(Long.toString(current.getVersion()))))
                        .build());
                return;
            } catch (ConditionalCheckFailedException ignored) {
                // Retry with updated version
            }
        }
    }

    private VolunteerDonationRequest fromAttributes(Map<String, AttributeValue> attrs) {
        VolunteerDonationRequest req = new VolunteerDonationRequest();
        if (attrs.containsKey("requestId")) req.setRequestId(attrs.get("requestId").s());
        if (attrs.containsKey("itemType")) req.setItemType(attrs.get("itemType").s());
        if (attrs.containsKey("quantity")) req.setQuantity(Integer.parseInt(attrs.get("quantity").n()));
        if (attrs.containsKey("donated")) req.setDonated(Integer.parseInt(attrs.get("donated").n()));
        if (attrs.containsKey("status")) req.setStatus(attrs.get("status").s());
        if (attrs.containsKey("locality")) req.setLocality(attrs.get("locality").s());
        if (attrs.containsKey("note")) req.setNote(attrs.get("note").s());
        if (attrs.containsKey("createdAt")) req.setCreatedAt(attrs.get("createdAt").s());
        if (attrs.containsKey("updatedAt")) req.setUpdatedAt(attrs.get("updatedAt").s());
        if (attrs.containsKey("volunteerId")) req.setVolunteerId(attrs.get("volunteerId").s());
        if (attrs.containsKey("volunteerName")) req.setVolunteerName(attrs.get("volunteerName").s());
        if (attrs.containsKey("latitude") && attrs.get("latitude").n() != null) {
            req.setLatitude(Double.parseDouble(attrs.get("latitude").n()));
        }
        if (attrs.containsKey("longitude") && attrs.get("longitude").n() != null) {
            req.setLongitude(Double.parseDouble(attrs.get("longitude").n()));
        }
        if (attrs.containsKey("decidedBy")) req.setDecidedBy(attrs.get("decidedBy").s());
        if (attrs.containsKey("version")) req.setVersion(Long.parseLong(attrs.get("version").n()));
        return req;
    }
}
