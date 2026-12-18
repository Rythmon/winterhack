package com.blanketrun.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.InventoryItem;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.StockLedgerEntry;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.pagination.sync.SdkIterable;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.enhanced.dynamodb.model.PageIterable;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class RepositoryUnitTest {

    private DynamoDbEnhancedClient enhancedClient;
    private DynamoDbProperties properties;

    @BeforeEach
    void setUp() {
        enhancedClient = mock(DynamoDbEnhancedClient.class);
        properties = new DynamoDbProperties();
    }

    @Test
    @SuppressWarnings("unchecked")
    void propertiesUseNewBlanketRunTableNames() {
        DynamoDbTable<CollectionPoint> cpTable = mock(DynamoDbTable.class);
        DynamoDbTable<Shelter> shelterTable = mock(DynamoDbTable.class);
        when(enhancedClient.table(eq("BlanketRun_CollectionPoints"), any(TableSchema.class)))
                .thenReturn(cpTable);
        when(enhancedClient.table(eq("BlanketRun_Shelters"), any(TableSchema.class)))
                .thenReturn(shelterTable);

        new CollectionPointRepository(enhancedClient, properties);
        new ShelterRepository(enhancedClient, properties);

        verify(enhancedClient).table(eq("BlanketRun_CollectionPoints"), any(TableSchema.class));
        verify(enhancedClient).table(eq("BlanketRun_Shelters"), any(TableSchema.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void inventoryRepositoryLooksUpCompositeKeyAndPaginatesByCpId() {
        DynamoDbTable<InventoryItem> table = mock(DynamoDbTable.class);
        when(enhancedClient.table(eq("BlanketRun_Stock"), any(TableSchema.class)))
                .thenReturn(table);

        InventoryItem expected = new InventoryItem();
        expected.setCpId("cp-1");
        expected.setItemType("BLANKET");
        expected.setAvailable(10);
        expected.setTotalDonated(10);
        when(table.getItem(any(Key.class))).thenReturn(expected);

        InventoryItem second = new InventoryItem();
        second.setCpId("cp-1");
        second.setItemType("JACKET");
        second.setAvailable(5);

        PageIterable<InventoryItem> pages = PageIterable.create(
                () -> Arrays.asList(
                        Page.create(Collections.singletonList(expected)),
                        Page.create(Collections.singletonList(second))
                ).iterator()
        );
        when(table.query(any(QueryConditional.class))).thenReturn(pages);

        InventoryRepository repo = new InventoryRepository(enhancedClient, properties);

        Optional<InventoryItem> found = repo.findById("cp-1", "BLANKET");
        assertTrue(found.isPresent());
        assertEquals(10, found.get().getAvailable());

        ArgumentCaptor<Key> keyCaptor = ArgumentCaptor.forClass(Key.class);
        verify(table).getItem(keyCaptor.capture());
        assertEquals("cp-1", keyCaptor.getValue().partitionKeyValue().s());
        assertEquals("BLANKET", keyCaptor.getValue().sortKeyValue().orElseThrow().s());

        List<InventoryItem> allCpItems = repo.findByCpId("cp-1");
        assertEquals(2, allCpItems.size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shelterRequestRepositoryQueriesByCompositeKeyAndStatusIndex() {
        DynamoDbTable<ShelterRequest> table = mock(DynamoDbTable.class);
        DynamoDbIndex<ShelterRequest> statusIndex = mock(DynamoDbIndex.class);
        when(enhancedClient.table(eq("BlanketRun_ShelterRequests"), any(TableSchema.class)))
                .thenReturn(table);
        when(table.index(ShelterRequest.STATUS_INDEX)).thenReturn(statusIndex);

        ShelterRequest req = new ShelterRequest();
        req.setShelterId("sh-1");
        req.setItemType("BLANKET");
        req.setRemainingNeed(15);
        req.setStatus(ShelterRequest.STATUS_OPEN);
        when(table.getItem(any(Key.class))).thenReturn(req);

        SdkIterable<Page<ShelterRequest>> statusPages =
                () -> Collections.singletonList(Page.create(Collections.singletonList(req))).iterator();
        when(statusIndex.query(any(QueryEnhancedRequest.class))).thenReturn(statusPages);

        ShelterRequestRepository repo = new ShelterRequestRepository(enhancedClient, properties);
        Optional<ShelterRequest> found = repo.findById("sh-1", "BLANKET");

        assertTrue(found.isPresent());
        assertEquals(15, found.get().getRemainingNeed());

        ArgumentCaptor<Key> keyCaptor = ArgumentCaptor.forClass(Key.class);
        verify(table).getItem(keyCaptor.capture());
        assertEquals("sh-1", keyCaptor.getValue().partitionKeyValue().s());
        assertEquals("BLANKET", keyCaptor.getValue().sortKeyValue().orElseThrow().s());

        List<ShelterRequest> openRequests = repo.findByStatus(ShelterRequest.STATUS_OPEN);
        assertEquals(1, openRequests.size());
        verify(statusIndex).query(any(QueryEnhancedRequest.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void claimRepositoryQueriesVolunteerIndexAndShelterItemIndex() {
        DynamoDbTable<Claim> table = mock(DynamoDbTable.class);
        DynamoDbIndex<Claim> volunteerIndex = mock(DynamoDbIndex.class);
        DynamoDbIndex<Claim> expiryIndex = mock(DynamoDbIndex.class);
        DynamoDbIndex<Claim> shelterItemIndex = mock(DynamoDbIndex.class);

        when(enhancedClient.table(eq("BlanketRun_Claims"), any(TableSchema.class)))
                .thenReturn(table);
        when(table.index(Claim.VOLUNTEER_ID_INDEX)).thenReturn(volunteerIndex);
        when(table.index(Claim.ACTIVE_EXPIRY_INDEX)).thenReturn(expiryIndex);
        when(table.index(Claim.SHELTER_ITEM_INDEX)).thenReturn(shelterItemIndex);

        Claim c1 = new Claim();
        c1.setClaimId("clm-2");
        c1.setStatus(ClaimStatus.CLAIMED);

        Claim c2 = new Claim();
        c2.setClaimId("clm-1");
        c2.setStatus(ClaimStatus.DELIVERED);

        SdkIterable<Page<Claim>> pages = () -> Arrays.asList(
                Page.create(Collections.singletonList(c1)),
                Page.create(Collections.singletonList(c2))
        ).iterator();
        when(volunteerIndex.query(any(QueryEnhancedRequest.class))).thenReturn(pages);

        SdkIterable<Page<Claim>> shelterPages =
                () -> Collections.singletonList(Page.create(Collections.singletonList(c1))).iterator();
        when(shelterItemIndex.query(any(QueryConditional.class))).thenReturn(shelterPages);

        ClaimRepository repo = new ClaimRepository(enhancedClient, properties);
        List<Claim> claims = repo.findByVolunteerId("vol-1");

        assertEquals(2, claims.size());
        assertEquals("clm-2", claims.get(0).getClaimId());
        assertEquals("clm-1", claims.get(1).getClaimId());

        ArgumentCaptor<QueryEnhancedRequest> reqCaptor =
                ArgumentCaptor.forClass(QueryEnhancedRequest.class);
        verify(volunteerIndex).query(reqCaptor.capture());
        assertEquals(Boolean.FALSE, reqCaptor.getValue().scanIndexForward());

        List<Claim> activeForShelterItem =
                repo.findByShelterItemKeyAndStatusPrefix("sh-1#BLANKET", "CLAIMED#");
        assertEquals(1, activeForShelterItem.size());
        verify(shelterItemIndex).query(any(QueryConditional.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void claimRepositoryQueriesExpiryShardWithPaginationAndLimit() {
        DynamoDbTable<Claim> table = mock(DynamoDbTable.class);
        DynamoDbIndex<Claim> volunteerIndex = mock(DynamoDbIndex.class);
        DynamoDbIndex<Claim> expiryIndex = mock(DynamoDbIndex.class);
        DynamoDbIndex<Claim> shelterItemIndex = mock(DynamoDbIndex.class);

        when(enhancedClient.table(eq("BlanketRun_Claims"), any(TableSchema.class)))
                .thenReturn(table);
        when(table.index(Claim.VOLUNTEER_ID_INDEX)).thenReturn(volunteerIndex);
        when(table.index(Claim.ACTIVE_EXPIRY_INDEX)).thenReturn(expiryIndex);
        when(table.index(Claim.SHELTER_ITEM_INDEX)).thenReturn(shelterItemIndex);

        Claim expired = new Claim();
        expired.setClaimId("clm-exp");
        Map<String, AttributeValue> lastKey = Collections.singletonMap(
                "claimId", AttributeValue.fromS("clm-exp")
        );
        Page<Claim> page = Page.create(Collections.singletonList(expired), lastKey);
        SdkIterable<Page<Claim>> pages = () -> Collections.singletonList(page).iterator();
        when(expiryIndex.query(any(QueryEnhancedRequest.class))).thenReturn(pages);

        ClaimRepository repo = new ClaimRepository(enhancedClient, properties);
        Map<String, AttributeValue> startKey = Collections.singletonMap(
                "claimId", AttributeValue.fromS("clm-prev")
        );

        Page<Claim> result = repo.findExpiredClaimsPage("CLAIMED#2", 1800000L, startKey, 25);

        assertEquals(1, result.items().size());
        assertNotNull(result.lastEvaluatedKey());
        assertEquals("clm-exp", result.lastEvaluatedKey().get("claimId").s());

        ArgumentCaptor<QueryEnhancedRequest> reqCaptor =
                ArgumentCaptor.forClass(QueryEnhancedRequest.class);
        verify(expiryIndex).query(reqCaptor.capture());
        assertEquals(25, reqCaptor.getValue().limit());
        assertEquals(startKey, reqCaptor.getValue().exclusiveStartKey());
    }

    @Test
    @SuppressWarnings("unchecked")
    void stockLedgerRepositoryQueriesByCpIdAndEventKey() {
        DynamoDbTable<StockLedgerEntry> table = mock(DynamoDbTable.class);
        when(enhancedClient.table(eq("BlanketRun_StockLedger"), any(TableSchema.class)))
                .thenReturn(table);

        StockLedgerEntry e1 = new StockLedgerEntry();
        e1.setCpId("cp-1");
        e1.setEventKey("DONATION#evt-2");
        e1.setEventType("DONATION");
        e1.setQty(10);
        e1.setActorId("coord-1");
        when(table.getItem(any(Key.class))).thenReturn(e1);

        PageIterable<StockLedgerEntry> pages = PageIterable.create(
                () -> Collections.singletonList(Page.create(Collections.singletonList(e1))).iterator()
        );
        when(table.query(any(QueryEnhancedRequest.class))).thenReturn(pages);

        StockLedgerRepository repo = new StockLedgerRepository(enhancedClient, properties);

        Optional<StockLedgerEntry> found = repo.findById("cp-1", "DONATION#evt-2");
        assertTrue(found.isPresent());
        assertEquals(10, found.get().getQty());

        List<StockLedgerEntry> entries = repo.findByCpId("cp-1");
        assertEquals(1, entries.size());
        assertEquals("DONATION", entries.get(0).getEventType());

        ArgumentCaptor<QueryEnhancedRequest> reqCaptor =
                ArgumentCaptor.forClass(QueryEnhancedRequest.class);
        verify(table).query(reqCaptor.capture());
        assertEquals(Boolean.FALSE, reqCaptor.getValue().scanIndexForward());
    }
}
