package com.blanketrun.service;

import com.blanketrun.config.TableNames;
import com.blanketrun.dto.CollectionPointResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.repository.DonationRepository;
import com.blanketrun.repository.WorkflowStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * End-to-end stock-conservation and FCFS verification for {@link WorkflowService}
 * against a strict transactional in-memory fake of {@code BlanketRun_Workflow}
 * and {@code BlanketRun_Stock}.
 */
class WorkflowStockConservationTest {

    private static final String HUB_ID = "cp-sangam";
    private static final String ITEM = "BLANKET";
    private static final int INITIAL_AVAILABLE = 100;

    private TableNames names;
    private InMemoryTables tables;
    private WorkflowStore store;
    private WorkflowService service;

    @BeforeEach
    void setUp() {
        names = new TableNames(
                "BlanketRun_CollectionPoints", "BlanketRun_Stock", "BlanketRun_Shelters",
                "BlanketRun_ShelterRequests", "BlanketRun_Claims", "BlanketRun_StockLedger",
                "BlanketRun_Idempotency", "BlanketRun_Donations", "BlanketRun_DonationRequests",
                "BlanketRun_CommunityRequests", "BlanketRun_CommunityRuns", "BlanketRun_RouteCache"
        );
        tables = new InMemoryTables("BlanketRun_Workflow", names.stock());
        tables.seedStock(HUB_ID, ITEM, INITIAL_AVAILABLE);

        DynamoDbClient db = tables.asDynamoDbClient();
        store = new WorkflowStore(db, new ObjectMapper(), "BlanketRun_Workflow");

        CollectionPointService hubs = mock(CollectionPointService.class);
        when(hubs.getAll()).thenReturn(List.of(new CollectionPointResponse(
                HUB_ID, "Sangam Hub", 25.4358, 81.8463, "Prayagraj", true, Map.of(ITEM, INITIAL_AVAILABLE)
        )));

        OptimizerService optimizer = mock(OptimizerService.class);
        when(optimizer.invokeOptimizer(any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = inv.getArgument(0);
            @SuppressWarnings("unchecked")
            Map<String, Object> need = (Map<String, Object>) payload.get("need");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> candidates = (List<Map<String, Object>>) payload.get("hubs");
            int unallocated = ((Number) need.get("unallocatedQty")).intValue();
            int plannable = candidates.isEmpty() ? 0 : ((Number) candidates.get(0).get("plannableQty")).intValue();
            int qty = Math.min(unallocated, plannable);
            List<Map<String, Object>> legs = qty > 0
                    ? List.of(Map.of("hubId", candidates.get(0).get("hubId"), "qty", qty, "distanceKm", 2.5))
                    : List.of();
            return Map.of("legs", legs, "unmetQty", unallocated - qty);
        });

        service = new WorkflowService(store, db, names, hubs, optimizer, mock(DonationRepository.class));
        tables.onCommit(() -> assertStockConserved(INITIAL_AVAILABLE));
    }

    @Test
    void wholeWorkflowConservesStockAcrossPlanRequestApproveBackoffAndPickup() {
        // 1. Create need (automatically calls replanNeed)
        Map<String, Object> need = service.createNeed("sh-user-1", "need-key-1", Map.of(
                "destinationName", "Triveni Night Shelter",
                "address", "Sangam Marg, Prayagraj",
                "itemType", ITEM,
                "requestedQty", 30,
                "latitude", 25.4400,
                "longitude", 81.8500,
                "urgency", 3
        ));
        String needId = String.valueOf(need.get("needId"));
        assertEquals("PLANNED", need.get("planningStatus"));
        assertEquals(30, ((Number) need.get("activeRunQty")).intValue());
        assertEquals(0, ((Number) need.get("unallocatedQty")).intValue());
        assertHubState(100, 0, 0, 30);

        // 2. Explicit replan is idempotent when unallocatedQty == 0
        service.replanNeed(needId);
        assertHubState(100, 0, 0, 30);

        // 3. Request run by vol-1 (#1) and vol-2 (#2)
        String runId1 = String.valueOf(store.index("g1-index", "RUN#OPEN").get(0).data().get("runId"));
        Map<String, Object> req1 = service.requestRun(runId1, "vol-1");
        Map<String, Object> req2 = service.requestRun(runId1, "vol-2");
        assertHubState(100, 0, 0, 30);

        // 4. FCFS: approving request #2 before #1 must fail with FCFS_ORDER
        ConflictException fcfs = assertThrows(
                ConflictException.class,
                () -> service.decideRun(String.valueOf(req2.get("requestId")), "APPROVE", "mgr-1")
        );
        assertEquals("FCFS_ORDER", fcfs.getCode());
        assertHubState(100, 0, 0, 30);

        // 5. Approve request #1: openCommitted -> reserved (available decreases)
        service.decideRun(String.valueOf(req1.get("requestId")), "APPROVE", "mgr-1");
        assertHubState(70, 30, 0, 0);

        // 6. Back off before pickup (TAKEN): reserved -> available, then auto-replan re-commits
        Map<String, Object> backedOff = service.backoff(runId1, "vol-1");
        assertEquals("CANCELLED", backedOff.get("status"));
        assertHubState(100, 0, 0, 30);

        // 7. Claim & approve the newly replanned run, then pick up
        String runId2 = String.valueOf(store.index("g1-index", "RUN#OPEN").get(0).data().get("runId"));
        assertNotEquals(runId1, runId2);
        Map<String, Object> run2Req = service.requestRun(runId2, "vol-2");
        service.decideRun(String.valueOf(run2Req.get("requestId")), "APPROVE", "mgr-1");
        assertHubState(70, 30, 0, 0);

        Map<String, Object> inTransit = service.pickup(runId2, "vol-2");
        assertEquals("IN_TRANSIT", inTransit.get("status"));
        assertHubState(70, 0, 30, 0);

        // 8. Backoff after pickup is rejected with INVALID_BACKOFF and stock stays conserved
        ConflictException afterPickup = assertThrows(
                ConflictException.class,
                () -> service.backoff(runId2, "vol-2")
        );
        assertEquals("INVALID_BACKOFF", afterPickup.getCode());
        assertHubState(70, 0, 30, 0);
    }

    @Test
    void fcfsAllowsRequestTwoAfterRequestOneIsDeclined() {
        service.createNeed("sh-user-1", "need-fcfs", Map.of(
                "destinationName", "Civil Lines Shelter",
                "address", "Civil Lines, Prayagraj",
                "itemType", ITEM,
                "requestedQty", 25,
                "latitude", 25.4500,
                "longitude", 81.8350
        ));
        String runId = String.valueOf(store.index("g1-index", "RUN#OPEN").get(0).data().get("runId"));
        Map<String, Object> req1 = service.requestRun(runId, "vol-1");
        Map<String, Object> req2 = service.requestRun(runId, "vol-2");

        ConflictException fcfs = assertThrows(
                ConflictException.class,
                () -> service.decideRun(String.valueOf(req2.get("requestId")), "APPROVE", "mgr-1")
        );
        assertEquals("FCFS_ORDER", fcfs.getCode());
        assertHubState(100, 0, 0, 25);

        service.decideRun(String.valueOf(req1.get("requestId")), "DECLINE", "mgr-1");
        assertHubState(100, 0, 0, 25);

        Map<String, Object> approved = service.decideRun(String.valueOf(req2.get("requestId")), "APPROVE", "mgr-1");
        assertEquals("APPROVED", approved.get("status"));
        assertHubState(75, 25, 0, 0);
    }

    @Test
    void multiNeedCommitNeverExceedsAvailableStock() {
        tables.seedStock(HUB_ID, ITEM, 40);
        tables.onCommit(() -> assertStockConserved(40));

        Map<String, Object> first = service.createNeed("sh-1", "k1", Map.of(
                "destinationName", "Shelter A", "address", "Addr A",
                "itemType", ITEM, "requestedQty", 25, "latitude", 25.44, "longitude", 81.85
        ));
        assertEquals(25, ((Number) first.get("activeRunQty")).intValue());
        assertHubState(40, 0, 0, 25);

        Map<String, Object> second = service.createNeed("sh-2", "k2", Map.of(
                "destinationName", "Shelter B", "address", "Addr B",
                "itemType", ITEM, "requestedQty", 30, "latitude", 25.445, "longitude", 81.855
        ));
        assertEquals(15, ((Number) second.get("activeRunQty")).intValue());
        assertEquals(15, ((Number) second.get("unallocatedQty")).intValue());
        assertHubState(40, 0, 0, 40);
    }

    private void assertStockConserved(int expectedTotal) {
        int available = tables.stockField(HUB_ID, ITEM, "available");
        int reserved = tables.stockField(HUB_ID, ITEM, "reserved");
        int inTransit = tables.stockField(HUB_ID, ITEM, "inTransit");
        int openCommitted = tables.stockField(HUB_ID, ITEM, "openCommitted");
        assertTrue(available >= 0 && reserved >= 0 && inTransit >= 0 && openCommitted >= 0,
                "Negative stock bucket detected");
        assertEquals(expectedTotal, available + reserved + inTransit,
                "available + reserved + inTransit must remain conserved");
        assertTrue(openCommitted <= available,
                "openCommitted (" + openCommitted + ") must be <= available (" + available + ")");
    }

    private void assertHubState(int available, int reserved, int inTransit, int openCommitted) {
        assertEquals(available, tables.stockField(HUB_ID, ITEM, "available"), "available");
        assertEquals(reserved, tables.stockField(HUB_ID, ITEM, "reserved"), "reserved");
        assertEquals(inTransit, tables.stockField(HUB_ID, ITEM, "inTransit"), "inTransit");
        assertEquals(openCommitted, tables.stockField(HUB_ID, ITEM, "openCommitted"), "openCommitted");
        assertStockConserved(available + reserved + inTransit);
    }

    /** Minimal transactional fake covering the DynamoDB operations used by WorkflowStore/WorkflowService. */
    private static final class InMemoryTables {
        private final String workflowTable;
        private final String stockTable;
        private final Map<String, Map<String, AttributeValue>> workflow = new LinkedHashMap<>();
        private final Map<String, Map<String, AttributeValue>> stock = new LinkedHashMap<>();
        private Runnable afterCommit = () -> {};

        InMemoryTables(String workflowTable, String stockTable) {
            this.workflowTable = workflowTable;
            this.stockTable = stockTable;
        }

        void onCommit(Runnable hook) {
            this.afterCommit = hook;
        }

        void seedStock(String hubId, String itemType, int available) {
            Map<String, AttributeValue> row = new HashMap<>();
            row.put("cpId", AttributeValue.fromS(hubId));
            row.put("itemType", AttributeValue.fromS(itemType));
            row.put("available", AttributeValue.fromN(Integer.toString(available)));
            row.put("reserved", AttributeValue.fromN("0"));
            row.put("inTransit", AttributeValue.fromN("0"));
            row.put("openCommitted", AttributeValue.fromN("0"));
            row.put("version", AttributeValue.fromN("1"));
            stock.put(hubId + "#" + itemType, row);
        }

        int stockField(String hubId, String itemType, String field) {
            Map<String, AttributeValue> row = stock.get(hubId + "#" + itemType);
            return row == null || !row.containsKey(field) ? 0 : Integer.parseInt(row.get(field).n());
        }

        DynamoDbClient asDynamoDbClient() {
            DynamoDbClient db = mock(DynamoDbClient.class);
            when(db.getItem(any(GetItemRequest.class))).thenAnswer(inv -> getItem(inv.getArgument(0)));
            when(db.query(any(QueryRequest.class))).thenAnswer(inv -> query(inv.getArgument(0)));
            when(db.transactWriteItems(any(TransactWriteItemsRequest.class))).thenAnswer(inv -> transact(inv.getArgument(0)));
            return db;
        }

        private GetItemResponse getItem(GetItemRequest req) {
            Map<String, AttributeValue> item = table(req.tableName()).get(rowKey(req.tableName(), req.key()));
            return GetItemResponse.builder().item(item == null ? Map.of() : new HashMap<>(item)).build();
        }

        private QueryResponse query(QueryRequest req) {
            String index = req.indexName();
            String expr = req.keyConditionExpression();
            Map<String, AttributeValue> vals = req.expressionAttributeValues();
            List<Map<String, AttributeValue>> items = new ArrayList<>();
            for (Map<String, AttributeValue> row : workflow.values()) {
                if ("g1-index".equals(index)) {
                    if (matches(row, "g1pk", vals.get(":pk"))) items.add(new HashMap<>(row));
                } else if ("g3-index".equals(index)) {
                    if (matches(row, "g3pk", vals.get(":pk"))) items.add(new HashMap<>(row));
                } else if (matches(row, "pk", vals.get(":pk"))) {
                    if (!expr.contains("begins_with") || row.get("sk").s().startsWith(vals.get(":prefix").s())) {
                        items.add(new HashMap<>(row));
                    }
                }
            }
            return QueryResponse.builder().items(items).build();
        }

        private TransactWriteItemsResponse transact(TransactWriteItemsRequest req) {
            List<Runnable> mutations = new ArrayList<>();
            for (TransactWriteItem tx : req.transactItems()) {
                if (tx.put() != null) {
                    mutations.add(preparePut(tx.put()));
                } else if (tx.delete() != null) {
                    mutations.add(prepareDelete(tx.delete()));
                } else if (tx.update() != null) {
                    mutations.add(prepareStockUpdate(tx.update()));
                }
            }
            mutations.forEach(Runnable::run);
            afterCommit.run();
            return TransactWriteItemsResponse.builder().build();
        }

        private Runnable preparePut(Put put) {
            String key = rowKey(put.tableName(), put.item());
            Map<String, AttributeValue> existing = table(put.tableName()).get(key);
            String cond = put.conditionExpression();
            if ("attribute_not_exists(pk)".equals(cond)) {
                if (existing != null) cancel("Put condition failed: already exists " + key);
            } else if ("#v = :expected".equals(cond)) {
                long expected = Long.parseLong(put.expressionAttributeValues().get(":expected").n());
                if (existing == null || num(existing, "version") != expected) {
                    cancel("Put version mismatch on " + key);
                }
            }
            Map<String, AttributeValue> copy = new HashMap<>(put.item());
            return () -> table(put.tableName()).put(key, copy);
        }

        private Runnable prepareDelete(Delete del) {
            String key = rowKey(del.tableName(), del.key());
            Map<String, AttributeValue> existing = table(del.tableName()).get(key);
            String cond = del.conditionExpression();
            if ("attribute_exists(pk)".equals(cond)) {
                if (existing == null) cancel("Delete condition failed: missing " + key);
            } else if ("#v = :expected".equals(cond)) {
                long expected = Long.parseLong(del.expressionAttributeValues().get(":expected").n());
                if (existing == null || num(existing, "version") != expected) {
                    cancel("Delete version mismatch on " + key);
                }
            }
            return () -> table(del.tableName()).remove(key);
        }

        private Runnable prepareStockUpdate(Update upd) {
            String key = rowKey(upd.tableName(), upd.key());
            Map<String, AttributeValue> existing = table(upd.tableName()).get(key);
            if (existing == null) cancel("Missing stock row " + key);
            Map<String, AttributeValue> v = upd.expressionAttributeValues();
            int version = num(existing, "version");
            if (version != Integer.parseInt(v.get(":version").n())) cancel("Stock version mismatch");

            int available = num(existing, "available");
            int reserved = num(existing, "reserved");
            int inTransit = num(existing, "inTransit");
            int openCommitted = num(existing, "openCommitted");
            int nextVersion = v.containsKey(":newVersion")
                    ? Integer.parseInt(v.get(":newVersion").n())
                    : Integer.parseInt(v.get(":next").n());

            String expr = upd.updateExpression();
            int nextAvail = available, nextRes = reserved, nextTransit = inTransit, nextCommit = openCommitted;
            if (expr.equals("SET openCommitted = :next, version = :newVersion")) {
                int next = Integer.parseInt(v.get(":next").n());
                if (available < next) cancel("available < next openCommitted");
                nextCommit = next;
            } else if (expr.contains("openCommitted = openCommitted - :q")) {
                int q = Integer.parseInt(v.get(":q").n());
                if (available < q || openCommitted < q) cancel("available/openCommitted < q");
                nextAvail -= q; nextRes += q; nextCommit -= q;
            } else if (expr.contains("inTransit = if_not_exists(inTransit, :zero) + :q")) {
                int q = Integer.parseInt(v.get(":q").n());
                if (reserved < q) cancel("reserved < q");
                nextRes -= q; nextTransit += q;
            } else if (expr.contains("available = available + :q, reserved = reserved - :q")) {
                int q = Integer.parseInt(v.get(":q").n());
                if (reserved < q) cancel("reserved < q");
                nextAvail += q; nextRes -= q;
            } else {
                throw new UnsupportedOperationException("Unsupported update expression: " + expr);
            }

            Map<String, AttributeValue> updated = new HashMap<>(existing);
            updated.put("available", AttributeValue.fromN(Integer.toString(nextAvail)));
            updated.put("reserved", AttributeValue.fromN(Integer.toString(nextRes)));
            updated.put("inTransit", AttributeValue.fromN(Integer.toString(nextTransit)));
            updated.put("openCommitted", AttributeValue.fromN(Integer.toString(nextCommit)));
            updated.put("version", AttributeValue.fromN(Integer.toString(nextVersion)));
            return () -> stock.put(key, updated);
        }

        private Map<String, Map<String, AttributeValue>> table(String name) {
            if (workflowTable.equals(name)) return workflow;
            if (stockTable.equals(name)) return stock;
            throw new IllegalArgumentException("Unexpected table: " + name);
        }

        private String rowKey(String tableName, Map<String, AttributeValue> attrs) {
            return workflowTable.equals(tableName)
                    ? attrs.get("pk").s() + "|" + attrs.get("sk").s()
                    : attrs.get("cpId").s() + "#" + attrs.get("itemType").s();
        }

        private static boolean matches(Map<String, AttributeValue> row, String attr, AttributeValue expected) {
            AttributeValue actual = row.get(attr);
            return actual != null && expected != null && expected.s().equals(actual.s());
        }

        private static int num(Map<String, AttributeValue> row, String field) {
            AttributeValue value = row.get(field);
            return value == null ? 0 : Integer.parseInt(value.n());
        }

        private static void cancel(String message) {
            throw TransactionCanceledException.builder().message(message).build();
        }
    }
}
