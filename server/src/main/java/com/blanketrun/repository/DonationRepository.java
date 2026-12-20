package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.Donation;
import com.blanketrun.model.DonationStatus;
import com.blanketrun.model.LedgerEventType;
import com.blanketrun.service.UrgencyPolicyEngine;
import com.blanketrun.util.Timestamps;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.*;
import software.amazon.awssdk.enhanced.dynamodb.model.GetItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.ScanEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.Update;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Repository
public class DonationRepository {

    public static final int IDX_IDEMPOTENCY = 0;
    public static final int IDX_DONATION = 1;
    public static final int IDX_CONFIRM_DONATION = 0;

    private static final long IDEMPOTENCY_TTL_SECONDS = Duration.ofHours(24).toSeconds();

    private final DynamoTxExecutor txExecutor;
    private final StockRepository stockRepository;
    private final TableNames tableNames;
    private final DynamoDbTable<Donation> table;
    private final DynamoDbIndex<Donation> cpIdIndex;
    private final DynamoDbIndex<Donation> donorIdIndex;

    public DonationRepository(
            DynamoTxExecutor txExecutor,
            StockRepository stockRepository,
            DynamoDbEnhancedClient enhancedClient,
            TableNames tableNames) {
        this.txExecutor = txExecutor;
        this.stockRepository = stockRepository;
        this.tableNames = tableNames;
        this.table = enhancedClient.table(tableNames.donations(), TableSchema.fromBean(Donation.class));
        this.cpIdIndex = table.index("cpId-index");
        this.donorIdIndex = table.index("donorId-index");
    }

    public Optional<Donation> findById(String donationId) {
        GetItemEnhancedRequest request = GetItemEnhancedRequest.builder()
                .key(Key.builder().partitionValue(donationId).build())
                .consistentRead(true)
                .build();
        return Optional.ofNullable(table.getItem(request));
    }

    public List<Donation> findByCpId(String cpId) {
        QueryEnhancedRequest req = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.keyEqualTo(Key.builder().partitionValue(cpId).build()))
                .scanIndexForward(false)
                .build();
        return cpIdIndex.query(req).stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    public List<Donation> findByDonorId(String donorId) {
        QueryEnhancedRequest req = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.keyEqualTo(Key.builder().partitionValue(donorId).build()))
                .scanIndexForward(false)
                .build();
        return donorIdIndex.query(req).stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    public List<Donation> findAll() {
        return table.scan().items().stream()
                .sorted(Comparator.comparing(Donation::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public List<Donation> findByStatus(String status) {
        Expression filter = Expression.builder()
                .expression("#status = :status")
                .putExpressionName("#status", "status")
                .putExpressionValue(":status", s(status))
                .build();

        ScanEnhancedRequest req = ScanEnhancedRequest.builder()
                .filterExpression(filter)
                .build();

        return table.scan(req).items().stream()
                .sorted(Comparator.comparing(Donation::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }
    public void submitDonation(Donation donation, String scopedKey, String requestHash, Instant now) {
        String nowIso = Timestamps.format(now);
        long nowEpoch = now.getEpochSecond();
        long ttlEpoch = nowEpoch + IDEMPOTENCY_TTL_SECONDS;

        Put putIdempotency = Put.builder()
                .tableName(tableNames.idempotency())
                .item(Map.of(
                        "scopedKey", s(scopedKey),
                        "requestHash", s(requestHash),
                        "donationId", s(donation.getDonationId()),
                        "ttl", n(ttlEpoch),
                        "createdAt", s(nowIso)
                ))
                .conditionExpression("attribute_not_exists(#ttl) OR #ttl < :now")
                .expressionAttributeNames(Map.of("#ttl", "ttl"))
                .expressionAttributeValues(Map.of(":now", n(nowEpoch)))
                .build();

        Map<String, AttributeValue> donationItem = new HashMap<>();
        donationItem.put("donationId", s(donation.getDonationId()));
        donationItem.put("cpId", s(donation.getCpId()));
        donationItem.put("itemType", s(donation.getItemType()));
        donationItem.put("qty", n(donation.getQty()));
        donationItem.put("status", s(DonationStatus.SUBMITTED.name()));
        donationItem.put("donorId", s(donation.getDonorId()));
        donationItem.put("autoCaptureHolds", AttributeValue.fromBool(Boolean.TRUE.equals(donation.getAutoCaptureHolds())));
        donationItem.put("createdAt", s(nowIso));
        if (donation.getRequestId() != null) {
            donationItem.put("requestId", s(donation.getRequestId()));
        }
        if (donation.getShortageId() != null) {
            donationItem.put("shortageId", s(donation.getShortageId()));
        }
        if (donation.getNote() != null && !donation.getNote().isBlank()) {
            donationItem.put("note", s(donation.getNote()));
        }
        if (donation.getLatitude() != null) donationItem.put("latitude", AttributeValue.fromN(donation.getLatitude().toString()));
        if (donation.getLongitude() != null) donationItem.put("longitude", AttributeValue.fromN(donation.getLongitude().toString()));

        Put putDonation = Put.builder()
                .tableName(tableNames.donations())
                .item(donationItem)
                .conditionExpression("attribute_not_exists(donationId)")
                .build();

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(
                        TransactWriteItem.builder().put(putIdempotency).build(), // index 0
                        TransactWriteItem.builder().put(putDonation).build()     // index 1
                )
                .build());
    }


    public void confirmDonation(Donation donation, String confirmedBy, Instant now) {
        confirmDonationWithAutoCapture(
                donation,
                confirmedBy,
                now,
                new UrgencyPolicyEngine.AutoCapturePlan(false, 0, donation.getQty(), List.of()));
    }

    public void confirmDonationWithAutoCapture(
            Donation donation,
            String confirmedBy,
            Instant now,
            UrgencyPolicyEngine.AutoCapturePlan capturePlan) {
        String nowIso = Timestamps.format(now);
        int capturedTotal = capturePlan.capturedTotal();
        int routedToAvailable = capturePlan.routedToAvailable();

        Update updateDonation = Update.builder()
                .tableName(tableNames.donations())
                .key(Map.of("donationId", s(donation.getDonationId())))
                .updateExpression("SET #status = :received, confirmedAt = :now, confirmedBy = :actor, capturedQty = :captured, routedToAvailable = :routed")
                .conditionExpression("attribute_exists(donationId) AND #status = :submitted")
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(Map.of(
                        ":submitted", s(DonationStatus.SUBMITTED.name()),
                        ":received", s(DonationStatus.RECEIVED.name()),
                        ":now", s(nowIso),
                        ":actor", s(confirmedBy),
                        ":captured", n(capturedTotal),
                        ":routed", n(routedToAvailable)
                ))
                .build();

        TransactWriteItem stockUpdate = capturedTotal > 0
                ? TransactWriteItem.builder().update(Update.builder()
                        .tableName(tableNames.stock())
                        .key(Map.of(
                                "cpId", s(donation.getCpId()),
                                "itemType", s(donation.getItemType())))
                        .updateExpression(
                                "SET delivered = if_not_exists(delivered, :zero), " +
                                        "version = if_not_exists(version, :zero) + :one, " +
                                        "updatedAt = :now " +
                                        "ADD available :availDelta, reserved :resDelta, totalDonated :totalDelta")
                        .expressionAttributeValues(Map.of(
                                ":availDelta", n(routedToAvailable),
                                ":resDelta", n(capturedTotal),
                                ":totalDelta", n(donation.getQty()),
                                ":zero", n(0),
                                ":one", n(1),
                                ":now", s(nowIso)))
                        .build()).build()
                : stockRepository.buildDonationStockUpdate(
                        donation.getCpId(), donation.getItemType(), donation.getQty(), nowIso);

        TransactWriteItem ledgerPut = stockRepository.buildDonationLedgerPut(
                donation.getCpId(),
                donation.getItemType(),
                donation.getQty(),
                confirmedBy,
                donation.getDonationId(),
                donation.getNote(),
                now);

        List<TransactWriteItem> txItems = new ArrayList<>();
        txItems.add(TransactWriteItem.builder().update(updateDonation).build()); // index 0
        txItems.add(stockUpdate);                                                // index 1
        txItems.add(ledgerPut);                                                  // index 2

        // Limit to 30 auto-capture entries so total tx items stay <= 93 (under DynamoDB's 100-item limit).
        for (UrgencyPolicyEngine.PlannedCapture capture : capturePlan.captures().stream().limit(30).toList()) {
            String holdClaimId = "hold-" + UUID.randomUUID();
            Map<String, AttributeValue> holdItem = new HashMap<>();
            holdItem.put("claimId", s(holdClaimId));
            holdItem.put("cpId", s(donation.getCpId()));
            holdItem.put("itemType", s(capture.itemType()));
            holdItem.put("shelterId", s(capture.shelterId()));
            holdItem.put("shelterItemKey", s(capture.shelterId() + "#" + capture.itemType()));
            holdItem.put("qty", n(capture.captureQty()));
            holdItem.put("status", s(ClaimStatus.HOLD.name()));
            holdItem.put("activeExpiryPk", s("ACTIVE"));
            holdItem.put("partialNotifySent", AttributeValue.fromBool(false));
            holdItem.put("requestVersion", n(0));
            holdItem.put("version", n(1));
            holdItem.put("createdAt", s(nowIso));
            holdItem.put("updatedAt", s(nowIso));
            holdItem.put("expiresAt", n(capture.holdExpiresAtEpoch()));
            holdItem.put("createdAtClaimId", s(nowIso + "#" + holdClaimId));
            holdItem.put("statusCreatedAtClaimId", s(ClaimStatus.HOLD.name() + "#" + nowIso + "#" + holdClaimId));

            txItems.add(TransactWriteItem.builder().put(Put.builder()
                    .tableName(tableNames.claims())
                    .conditionExpression("attribute_not_exists(claimId)")
                    .item(holdItem)
                    .build()).build());

            txItems.add(TransactWriteItem.builder().update(Update.builder()
                    .tableName(tableNames.shelterRequests())
                    .key(Map.of(
                            "shelterId", s(capture.shelterId()),
                            "itemType", s(capture.itemType())))
                    .updateExpression("SET inTransit = inTransit + :qty, remainingNeed = remainingNeed - :qty, updatedAt = :now, #v = if_not_exists(#v, :zero) + :one")
                    .conditionExpression("attribute_exists(shelterId) AND #status = :open AND remainingNeed >= :qty")
                    .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                    .expressionAttributeValues(Map.of(
                            ":open", s("OPEN"),
                            ":qty", n(capture.captureQty()),
                            ":now", s(nowIso),
                            ":zero", n(0),
                            ":one", n(1)))
                    .build()).build());

            txItems.add(StockLedgerItems.putItem(
                    tableNames.stockLedger(),
                    donation.getCpId(),
                    capture.itemType(),
                    LedgerEventType.CLAIMED,
                    capture.captureQty(),
                    confirmedBy,
                    holdClaimId,
                    "AUTO_CAPTURE_HOLD",
                    now));
        }

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(txItems)
                .build());
    }

    private static AttributeValue s(String val) {
        return AttributeValue.fromS(val);
    }

    private static AttributeValue n(long val) {
        return AttributeValue.fromN(String.valueOf(val));
    }
}
