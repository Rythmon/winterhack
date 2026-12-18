package com.blanketrun.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class DynamoDbModelSchemaTest {

    @Test
    void allSixModelsAndNestedBeanBuildValidTableSchemas() {
        TableSchema<CollectionPoint> cpSchema = TableSchema.fromBean(CollectionPoint.class);
        assertEquals("cpId", cpSchema.tableMetadata().primaryPartitionKey());

        TableSchema<InventoryItem> stockSchema = TableSchema.fromBean(InventoryItem.class);
        assertEquals("cpId", stockSchema.tableMetadata().primaryPartitionKey());
        assertEquals("itemType", stockSchema.tableMetadata().primarySortKey().orElse(null));

        TableSchema<Shelter> shelterSchema = TableSchema.fromBean(Shelter.class);
        assertEquals("shelterId", shelterSchema.tableMetadata().primaryPartitionKey());

        TableSchema<ShelterRequest> reqSchema = TableSchema.fromBean(ShelterRequest.class);
        assertEquals("shelterId", reqSchema.tableMetadata().primaryPartitionKey());
        assertEquals("itemType", reqSchema.tableMetadata().primarySortKey().orElse(null));
        assertEquals(
                "status",
                reqSchema.tableMetadata().indexPartitionKey(ShelterRequest.STATUS_INDEX)
        );
        assertEquals(
                "shelterItemKey",
                reqSchema.tableMetadata().indexSortKey(ShelterRequest.STATUS_INDEX).orElse(null)
        );

        TableSchema<Claim> claimSchema = TableSchema.fromBean(Claim.class);
        assertEquals("claimId", claimSchema.tableMetadata().primaryPartitionKey());
        assertEquals(
                "volunteerId",
                claimSchema.tableMetadata().indexPartitionKey(Claim.VOLUNTEER_ID_INDEX)
        );
        assertEquals(
                "createdAtClaimId",
                claimSchema.tableMetadata().indexSortKey(Claim.VOLUNTEER_ID_INDEX).orElse(null)
        );
        assertEquals(
                "activeExpiryPk",
                claimSchema.tableMetadata().indexPartitionKey(Claim.ACTIVE_EXPIRY_INDEX)
        );
        assertEquals(
                "expiresAt",
                claimSchema.tableMetadata().indexSortKey(Claim.ACTIVE_EXPIRY_INDEX).orElse(null)
        );
        assertEquals(
                "shelterItemKey",
                claimSchema.tableMetadata().indexPartitionKey(Claim.SHELTER_ITEM_INDEX)
        );
        assertEquals(
                "statusCreatedAtClaimId",
                claimSchema.tableMetadata().indexSortKey(Claim.SHELTER_ITEM_INDEX).orElse(null)
        );

        TableSchema<StockLedgerEntry> ledgerSchema = TableSchema.fromBean(StockLedgerEntry.class);
        assertEquals("cpId", ledgerSchema.tableMetadata().primaryPartitionKey());
        assertEquals("eventKey", ledgerSchema.tableMetadata().primarySortKey().orElse(null));
    }

    @Test
    void nestedRerouteSuggestionMapsCorrectlyOnClaim() {
        TableSchema<Claim> claimSchema = TableSchema.fromBean(Claim.class);

        RerouteSuggestion suggestion = new RerouteSuggestion();
        suggestion.setShelterId("sh-2");
        suggestion.setShelterName("Aundh Shelter");
        suggestion.setDistanceKm(2.4);
        suggestion.setUpdatedAt("2026-12-17T08:00:00Z");

        Claim claim = new Claim();
        claim.setClaimId("clm-1234");
        claim.setStatus(ClaimStatus.NEEDS_REVIEW);
        claim.setPreviousStatus(ClaimStatus.CLAIMED);
        claim.setRerouteSuggestion(suggestion);

        Map<String, AttributeValue> itemMap = claimSchema.itemToMap(claim, true);
        assertNotNull(itemMap.get("rerouteSuggestion"));
        Map<String, AttributeValue> nested = itemMap.get("rerouteSuggestion").m();
        assertEquals("sh-2", nested.get("shelterId").s());
        assertEquals("Aundh Shelter", nested.get("shelterName").s());
        assertEquals("2.4", nested.get("distanceKm").n());
        assertEquals("2026-12-17T08:00:00Z", nested.get("updatedAt").s());

        Claim roundTripped = claimSchema.mapToItem(itemMap);
        assertEquals(ClaimStatus.NEEDS_REVIEW, roundTripped.getStatus());
        assertEquals(ClaimStatus.CLAIMED, roundTripped.getPreviousStatus());
        assertNotNull(roundTripped.getRerouteSuggestion());
        assertEquals("sh-2", roundTripped.getRerouteSuggestion().getShelterId());
    }

    @Test
    void claimStatusConvertersMapAllEnumsIncludingNeedsReview() {
        ClaimStatusConverter strictConverter = new ClaimStatusConverter();
        NullableClaimStatusConverter nullableConverter = new NullableClaimStatusConverter();

        for (ClaimStatus status : ClaimStatus.values()) {
            AttributeValue attr = strictConverter.transformFrom(status);
            assertEquals(status.name(), attr.s());
            assertEquals(status, strictConverter.transformTo(attr));
            assertEquals(status, nullableConverter.transformTo(nullableConverter.transformFrom(status)));
        }

        assertThrows(IllegalArgumentException.class, () -> strictConverter.transformFrom(null));
        assertThrows(IllegalArgumentException.class, () -> strictConverter.transformTo(null));
        assertThrows(
                IllegalArgumentException.class,
                () -> strictConverter.transformTo(AttributeValue.fromNul(true))
        );

        assertTrue(Boolean.TRUE.equals(nullableConverter.transformFrom(null).nul()));
        assertNull(nullableConverter.transformTo(AttributeValue.fromNul(true)));
    }

    @Test
    void sparseActiveExpiryPkOnlyPopulatedForClaimedStatus() {
        String claimedShard = Claim.computeActiveExpiryPk("clm-abc123", ClaimStatus.CLAIMED);
        assertNotNull(claimedShard);
        assertTrue(claimedShard.matches("CLAIMED#[0-3]"));

        for (ClaimStatus status : ClaimStatus.values()) {
            if (status != ClaimStatus.CLAIMED) {
                assertNull(
                        Claim.computeActiveExpiryPk("clm-abc123", status),
                        "Expected null activeExpiryPk for " + status
                );
            }
        }
        assertNull(Claim.computeActiveExpiryPk(null, ClaimStatus.CLAIMED));
    }

    @Test
    void indexKeyHelpersFormatDeterministically() {
        assertEquals("sh-1#BLANKET", ShelterRequest.buildShelterItemKey("sh-1", "BLANKET"));
        assertEquals("sh-1#BLANKET", Claim.buildShelterItemKey("sh-1", "BLANKET"));
        assertEquals(
                "2026-12-17T08:00:00Z#clm-1",
                Claim.buildCreatedAtClaimId("2026-12-17T08:00:00Z", "clm-1")
        );
        assertEquals(
                "PICKED_UP#2026-12-17T08:00:00Z#clm-1",
                Claim.buildStatusCreatedAtClaimId(
                        ClaimStatus.PICKED_UP,
                        "2026-12-17T08:00:00Z",
                        "clm-1"
                )
        );
        assertEquals(Collections.emptyMap(), Collections.emptyMap());
    }
}
