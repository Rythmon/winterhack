package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.Donation;
import com.blanketrun.model.DonationStatus;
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
        String nowIso = Timestamps.format(now);

        Update updateDonation = Update.builder()
                .tableName(tableNames.donations())
                .key(Map.of("donationId", s(donation.getDonationId())))
                .updateExpression("SET #status = :received, confirmedAt = :now, confirmedBy = :actor")
                .conditionExpression("attribute_exists(donationId) AND #status = :submitted")
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(Map.of(
                        ":submitted", s(DonationStatus.SUBMITTED.name()),
                        ":received", s(DonationStatus.RECEIVED.name()),
                        ":now", s(nowIso),
                        ":actor", s(confirmedBy)
                ))
                .build();

        TransactWriteItem stockUpdate = stockRepository.buildDonationStockUpdate(
                donation.getCpId(), donation.getItemType(), donation.getQty(), nowIso);

        TransactWriteItem ledgerPut = stockRepository.buildDonationLedgerPut(
                donation.getCpId(),
                donation.getItemType(),
                donation.getQty(),
                confirmedBy,
                donation.getDonationId(),
                donation.getNote(),
                now);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(
                        TransactWriteItem.builder().update(updateDonation).build(), // index 0
                        stockUpdate,                                                // index 1
                        ledgerPut                                                   // index 2
                )
                .build());
    }

    private static AttributeValue s(String val) {
        return AttributeValue.fromS(val);
    }

    private static AttributeValue n(long val) {
        return AttributeValue.fromN(String.valueOf(val));
    }
}
