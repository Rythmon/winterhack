package com.blanketrun.service;

import com.blanketrun.config.TableNames;
import com.blanketrun.dto.CollectionPointResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.ForbiddenException;
import com.blanketrun.model.Donation;
import com.blanketrun.repository.DonationRepository;
import com.blanketrun.repository.WorkflowStore;
import com.blanketrun.repository.WorkflowStore.Row;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.blanketrun.repository.WorkflowStore.integer;
import static com.blanketrun.repository.WorkflowStore.n;
import static com.blanketrun.repository.WorkflowStore.s;
import static com.blanketrun.repository.WorkflowStore.str;

@Service
public class WorkflowService {
    private static final Logger log = LoggerFactory.getLogger(WorkflowService.class);
    private final WorkflowStore store;
    private final DynamoDbClient db;
    private final TableNames names;
    private final CollectionPointService hubs;
    private final OptimizerService optimizer;
    private final DonationRepository donations;

    public WorkflowService(WorkflowStore store, DynamoDbClient db, TableNames names,
                           CollectionPointService hubs, OptimizerService optimizer, DonationRepository donations) {
        this.store = store; this.db = db; this.names = names; this.hubs = hubs;
        this.optimizer = optimizer; this.donations = donations;
    }

    private static String now() { return Instant.now().toString(); }
    private static ConflictException conflict(String code, String message) {
        return new ConflictException(code, message, Map.of());
    }
    private static Map<String, Object> copy(Row row) { return new HashMap<>(row.data()); }
    private static String needPk(String id) { return "NEED#" + id; }
    private static String runPk(String id) { return "RUN#" + id; }
    private static String shortagePk(String id) { return "SHORTAGE#" + id; }
    private static boolean donorPickup(Map<String, Object> run) { return "DONOR_PICKUP".equals(str(run, "kind")); }
    private static String donorRunId(String donationId) {
        return UUID.nameUUIDFromBytes(("DONOR_PICKUP#" + donationId).getBytes(StandardCharsets.UTF_8)).toString();
    }
    private static String key(String value) { return value.replace("#", "%23"); }

    private Row required(String pk) {
        Row row = store.get(pk, "META");
        if (row == null) throw new IllegalArgumentException("Record not found");
        return row;
    }

    private Map<String, AttributeValue> stock(String hubId, String itemType) {
        return db.getItem(GetItemRequest.builder().tableName(names.stock())
                .key(Map.of("cpId", s(hubId), "itemType", s(itemType))).consistentRead(true).build()).item();
    }
    private static int stockInt(Map<String, AttributeValue> item, String field) {
        return item == null || !item.containsKey(field) ? 0 : Integer.parseInt(item.get(field).n());
    }

    private TransactWriteItem stockCommit(String hubId, String itemType, int quantity, Map<String, AttributeValue> current) {
        int oldCommit = stockInt(current, "openCommitted");
        int version = stockInt(current, "version");
        int next = oldCommit + quantity;
        Update update = Update.builder().tableName(names.stock())
                .key(Map.of("cpId", s(hubId), "itemType", s(itemType)))
                .updateExpression("SET openCommitted = :next, version = :newVersion")
                .conditionExpression("version = :version AND available >= :next")
                .expressionAttributeValues(Map.of(":next", n(next), ":newVersion", n(version + 1), ":version", n(version)))
                .build();
        return TransactWriteItem.builder().update(update).build();
    }

    public Map<String, Object> createNeed(String actor, String idempotencyKey, Map<String, Object> input) {
        String title = str(input, "destinationName").trim();
        String address = str(input, "address").trim();
        String itemType = str(input, "itemType");
        Object requested = input.get("requestedQty");
        if (!(requested instanceof Number numericQty) || !Double.isFinite(numericQty.doubleValue()) ||
                numericQty.doubleValue() != Math.rint(numericQty.doubleValue()) ||
                numericQty.doubleValue() < 1 || numericQty.doubleValue() > 10000)
            throw new IllegalArgumentException("requestedQty must be a whole number from 1 to 10000");
        int quantity = numericQty.intValue();
        double lat = input.get("latitude") instanceof Number number ? number.doubleValue() : Double.NaN;
        double lng = input.get("longitude") instanceof Number number ? number.doubleValue() : Double.NaN;
        if (title.isEmpty() || address.isEmpty() || quantity < 1 || quantity > 10000 ||
                !List.of("BLANKET", "JACKET_ADULT", "SWEATER_KID", "SHAWL").contains(itemType) ||
                !Double.isFinite(lat) || !Double.isFinite(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180 || (lat == 0 && lng == 0)) {
            throw new IllegalArgumentException("Invalid shelter need details");
        }
        String id = idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString()
                : UUID.nameUUIDFromBytes((actor + "#" + idempotencyKey).getBytes(StandardCharsets.UTF_8)).toString();
        Row existing = store.get(needPk(id), "META");
        if (existing != null) {
            if ("PENDING".equals(str(existing.data(), "planningStatus"))) retryPlan(id);
            return required(needPk(id)).data();
        }
        String time = now();
        Map<String, Object> need = new HashMap<>(input);
        need.put("needId", id); need.put("creatorId", actor); need.put("destinationName", title);
        need.put("address", address); need.put("itemType", itemType);
        need.put("requestedQty", quantity); need.put("activeRunQty", 0); need.put("deliveredQty", 0);
        need.put("unallocatedQty", quantity); need.put("status", "OPEN"); need.put("version", 1);
        need.put("planningStatus", "PENDING");
        need.put("createdAt", time); need.put("updatedAt", time);
        Map<String, Object> shortage = new HashMap<>();
        shortage.put("id", id + "#" + itemType); shortage.put("needId", id);
        shortage.put("itemType", itemType); shortage.put("unmetQty", quantity);
        shortage.put("destinationName", title); shortage.put("locality", address);
        shortage.put("status", "OPEN"); shortage.put("updatedAt", time);
        store.transact(List.of(store.put(needPk(id), "META", 1, need,
                "NEED#OPEN", time + "#" + id, "USER#" + actor, "NEED#" + time + "#" + id, null),
                store.put(shortagePk(id), "META", 1, shortage,
                        "SHORTAGE#OPEN", time + "#" + id, null, null, null)));
        retryPlan(id);
        return required(needPk(id)).data();
    }

    private void retryPlan(String needId) {
        try { replanNeed(needId); }
        catch (Exception e) { log.warn("Need {} saved, but allocation is pending: {}", needId, e.getMessage()); }
    }

    public List<Map<String, Object>> needs(String status) {
        return store.index("g1-index", "NEED#" + (status == null ? "OPEN" : status.toUpperCase())).stream()
                .map(Row::data).toList();
    }

    public List<Map<String, Object>> shortages() {
        return store.index("g1-index", "SHORTAGE#OPEN").stream().map(Row::data).toList();
    }

    public void createDonorPickupRun(String donationId) {
        Donation donation = donations.findById(donationId).orElseThrow(() -> new IllegalArgumentException("Donation not found"));
        if (!"SUBMITTED".equals(donation.getStatus())) return;
        String runId = donorRunId(donationId);
        if (store.get(runPk(runId), "META") != null) return;
        CollectionPointResponse hub = hubs.getById(donation.getCpId());
        Map<String, Object> source = new HashMap<>();
        source.put("id", "DONOR#" + donationId); source.put("name", "Donor pickup"); source.put("kind", "DONOR");
        source.put("address", donation.getNote() == null || donation.getNote().isBlank()
                ? "Ask the donor for the pickup address" : donation.getNote());
        if (donation.getLatitude() != null && donation.getLongitude() != null) {
            source.put("latitude", donation.getLatitude()); source.put("longitude", donation.getLongitude());
        }
        Map<String, Object> destination = new HashMap<>();
        destination.put("id", hub.cpId()); destination.put("name", hub.name()); destination.put("kind", "HUB");
        destination.put("address", hub.address() == null ? "" : hub.address());
        if (hub.lat() != null && hub.lng() != null) {
            destination.put("latitude", hub.lat()); destination.put("longitude", hub.lng());
        }
        String time = now();
        Map<String, Object> run = new HashMap<>();
        run.put("runId", runId); run.put("kind", "DONOR_PICKUP"); run.put("donationId", donationId);
        run.put("donorId", donation.getDonorId()); run.put("hubId", donation.getCpId());
        run.put("itemType", donation.getItemType()); run.put("quantity", donation.getQty());
        run.put("status", "OPEN"); run.put("volunteerId", ""); run.put("nextRequestSeq", 0);
        run.put("collectionPoint", source); run.put("shelter", destination);
        run.put("urgency", 2); run.put("createdAt", time); run.put("updatedAt", time);
        if (donation.getLatitude() != null && donation.getLongitude() != null && hub.lat() != null && hub.lng() != null) {
            run.put("distanceKm", Math.round(distance(donation.getLatitude(), donation.getLongitude(), hub.lat(), hub.lng()) * 100) / 100.0);
        }
        try { store.transact(List.of(store.put(runPk(runId), "META", 1, run,
                "RUN#OPEN", time + "#" + runId, null, null, null))); }
        catch (TransactionCanceledException e) {
            if (store.get(runPk(runId), "META") == null) throw e;
        }
    }

    public void reconcileDonorListings() {
        for (Donation donation : donations.findByStatus("SUBMITTED")) createDonorPickupRun(donation.getDonationId());
    }

    public Map<String, String> donorPickupStates(List<String> donationIds) {
        Map<String, String> states = new HashMap<>();
        for (String donationId : donationIds) {
            Row run = store.get(runPk(donorRunId(donationId)), "META");
            states.put(donationId, run == null ? "OPEN" : str(run.data(), "status"));
        }
        return states;
    }

    public void beforeConfirmDonation(String donationId) {
        Row run = store.get(runPk(donorRunId(donationId)), "META");
        if (run != null && List.of("TAKEN", "IN_TRANSIT", "DELIVERY_REPORTED", "NEEDS_REVIEW")
                .contains(str(run.data(), "status")))
            throw conflict("PICKUP_IN_PROGRESS", "Verify the volunteer's hub delivery before confirming this donation");
    }

    public void afterConfirmDonation(String donationId) {
        Row run = store.get(runPk(donorRunId(donationId)), "META");
        if (run == null || !"OPEN".equals(str(run.data(), "status"))) return;
        Map<String, Object> changed = copy(run);
        changed.put("status", "CANCELLED"); changed.put("updatedAt", now());
        try { store.transact(List.of(store.put(run.pk(), "META", run.version() + 1, changed,
                "RUN#CANCELLED", str(run.data(), "createdAt") + "#" + donorRunId(donationId),
                null, null, run.version()))); }
        catch (TransactionCanceledException e) { log.warn("Donation {} confirmed while pickup run changed", donationId); }
    }

    public void validateShortage(String shortageId, String itemType) {
        if (shortageId == null || shortageId.isBlank()) return;
        int separator = shortageId.lastIndexOf('#');
        if (separator < 1) throw new IllegalArgumentException("Invalid shortage ID");
        Row shortage = store.get(shortagePk(shortageId.substring(0, separator)), "META");
        if (shortage == null || !shortageId.equals(str(shortage.data(), "id")) ||
                !"OPEN".equals(str(shortage.data(), "status")))
            throw conflict("SHORTAGE_CLOSED", "This shortage is no longer open");
        if (!itemType.equals(str(shortage.data(), "itemType")))
            throw conflict("SHORTAGE_ITEM_MISMATCH", "Donation item does not match the selected shortage");
    }

    public void replanOpenNeeds() {
        for (Map<String, Object> need : needs("OPEN")) replanNeed(str(need, "needId"));
    }

    @SuppressWarnings("unchecked")
    public void replanNeed(String needId) {
        Row row = required(needPk(needId));
        Map<String, Object> need = row.data();
        if (!"OPEN".equals(str(need, "status"))) return;
        int unallocated = integer(need, "unallocatedQty");
        if (unallocated == 0) return;
        String itemType = str(need, "itemType");
        List<Map<String, Object>> candidates = new ArrayList<>();
        Map<String, CollectionPointResponse> byId = new HashMap<>();
        for (CollectionPointResponse hub : hubs.getAll()) {
            if (!Boolean.TRUE.equals(hub.active()) || hub.lat() == null || hub.lng() == null) continue;
            Map<String, AttributeValue> current = stock(hub.cpId(), itemType);
            int available = stockInt(current, "available");
            int committed = stockInt(current, "openCommitted");
            if (available <= committed) continue;
            byId.put(hub.cpId(), hub);
            candidates.add(Map.of("hubId", hub.cpId(), "latitude", hub.lat(), "longitude", hub.lng(),
                    "plannableQty", available - committed, "active", true));
        }
        Map<String, Object> result = optimizer.invokeOptimizer(Map.of("action", "ALLOCATE_COMMUNITY",
                "need", Map.of("needId", needId, "itemType", itemType, "unallocatedQty", unallocated,
                        "latitude", need.get("latitude"), "longitude", need.get("longitude")), "hubs", candidates));
        List<Map<String, Object>> legs = (List<Map<String, Object>>) result.getOrDefault("legs", List.of());
        int unmet = ((Number) result.getOrDefault("unmetQty", unallocated)).intValue();
        int total = legs.stream().mapToInt(leg -> integer(leg, "qty")).sum();
        if (total + unmet != unallocated || unmet < 0 || legs.size() * 2 + 3 > 100)
            throw new IllegalStateException("Optimizer returned an invalid or oversized plan");
        String time = now();
        String planId = UUID.nameUUIDFromBytes((needId + "#" + row.version() + "#" + total + "#" + unmet)
                .getBytes(StandardCharsets.UTF_8)).toString();
        List<TransactWriteItem> tx = new ArrayList<>();
        Map<String, Object> changed = copy(row);
        changed.put("activeRunQty", integer(need, "activeRunQty") + total);
        changed.put("unallocatedQty", unmet); changed.put("updatedAt", time);
        changed.put("planningStatus", "PLANNED");
        changed.put("version", row.version() + 1);
        tx.add(store.put(needPk(needId), "META", row.version() + 1, changed,
                "NEED#OPEN", str(need, "createdAt") + "#" + needId,
                "USER#" + str(need, "creatorId"), "NEED#" + str(need, "createdAt") + "#" + needId, row.version()));

        for (Map<String, Object> leg : legs) {
            String hubId = str(leg, "hubId");
            CollectionPointResponse hub = byId.get(hubId);
            int qty = integer(leg, "qty");
            if (hub == null || qty < 1) throw new IllegalStateException("Optimizer selected invalid hub stock");
            Map<String, AttributeValue> current = stock(hubId, itemType);
            tx.add(stockCommit(hubId, itemType, qty, current));
            String runId = UUID.nameUUIDFromBytes((planId + "#" + hubId + "#" + itemType)
                    .getBytes(StandardCharsets.UTF_8)).toString();
            Map<String, Object> run = new HashMap<>();
            run.put("runId", runId); run.put("planId", planId); run.put("needId", needId);
            run.put("hubId", hubId); run.put("itemType", itemType); run.put("quantity", qty);
            run.put("status", "OPEN"); run.put("createdAt", time); run.put("updatedAt", time);
            run.put("urgency", need.getOrDefault("urgency", 3)); run.put("distanceKm", leg.get("distanceKm"));
            run.put("volunteerId", ""); run.put("nextRequestSeq", 0);
            run.put("collectionPoint", Map.of("id", hubId, "name", hub.name(), "address", hub.address() == null ? "" : hub.address(),
                    "latitude", hub.lat(), "longitude", hub.lng()));
            run.put("shelter", Map.of("id", needId, "name", str(need, "destinationName"),
                    "address", str(need, "address"), "latitude", need.get("latitude"), "longitude", need.get("longitude")));
            tx.add(store.put(runPk(runId), "META", 1, run, "RUN#OPEN", time + "#" + runId, null, null, null));
        }

        String shortageId = needId + "#" + itemType;
        Row oldShortage = store.get(shortagePk(needId), "META");
        Map<String, Object> shortage = new HashMap<>();
        shortage.put("id", shortageId); shortage.put("needId", needId); shortage.put("itemType", itemType);
        shortage.put("unmetQty", unmet); shortage.put("destinationName", need.get("destinationName"));
        shortage.put("locality", need.get("address")); shortage.put("updatedAt", time);
        shortage.put("status", unmet > 0 ? "OPEN" : "CLOSED");
        tx.add(store.put(shortagePk(needId), "META", oldShortage == null ? 1 : oldShortage.version() + 1,
                shortage, "SHORTAGE#" + (unmet > 0 ? "OPEN" : "CLOSED"), time + "#" + needId,
                null, null, oldShortage == null ? null : oldShortage.version()));
        try { store.transact(tx); }
        catch (TransactionCanceledException e) { throw conflict("REPLAN_CONFLICT", "Need or hub stock changed; retry optimization"); }
    }

    public List<Map<String, Object>> nearby(String actor, Double lat, Double lng, Double radiusKm) {
        reconcileDonorListings();
        return store.index("g1-index", "RUN#OPEN").stream().map(row -> {
            Map<String, Object> run = new HashMap<>(row.data());
            run.put("requestStatus", store.get(runPk(str(run, "runId")), "VOL#" + actor) == null ? null : "REQUESTED");
            return run;
        }).filter(run -> {
            if (donorPickup(run) && donations.findById(str(run, "donationId"))
                    .map(donation -> !"SUBMITTED".equals(donation.getStatus())).orElse(true)) return false;
            if (lat == null || lng == null || radiusKm == null) return true;
            Map<String, Object> hub = (Map<String, Object>) run.get("collectionPoint");
            if (hub == null || !(hub.get("latitude") instanceof Number) || !(hub.get("longitude") instanceof Number)) return true;
            return distance(lat, lng, ((Number) hub.get("latitude")).doubleValue(),
                    ((Number) hub.get("longitude")).doubleValue()) <= radiusKm;
        }).toList();
    }

    private static double distance(double lat1, double lon1, double lat2, double lon2) {
        double a = Math.sin(Math.toRadians(lat2 - lat1) / 2);
        double b = Math.sin(Math.toRadians(lon2 - lon1) / 2);
        double h = a * a + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * b * b;
        return 6371 * 2 * Math.asin(Math.min(1, Math.sqrt(h)));
    }

    public List<Map<String, Object>> publicRuns() {
        return publicRuns(null);
    }

    public List<Map<String, Object>> publicRuns(String status) {
        List<String> statuses;
        if (status == null || status.isBlank()) statuses = List.of("TAKEN", "IN_TRANSIT");
        else {
            statuses = java.util.Arrays.stream(status.toUpperCase().split(","))
                    .map(String::trim).toList();
            if (statuses.stream().anyMatch(value -> !List.of("TAKEN", "IN_TRANSIT", "DELIVERED").contains(value))) {
                throw new IllegalArgumentException("Invalid public run status");
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (String value : statuses) {
            out.addAll(store.index("g1-index", "RUN#" + value).stream().map(Row::data).toList());
        }
        return out;
    }

    public Map<String, Object> requestRun(String runId, String actor) {
        Row run = required(runPk(runId));
        if (!"OPEN".equals(str(run.data(), "status"))) throw conflict("RUN_TAKEN", "This run is no longer open");
        if (donorPickup(run.data()) && donations.findById(str(run.data(), "donationId"))
                .map(donation -> !"SUBMITTED".equals(donation.getStatus())).orElse(true))
            throw conflict("DONATION_RECEIVED", "This donation is already at the hub");
        if (store.get(runPk(runId), "VOL#" + actor) != null) throw conflict("ALREADY_REQUESTED", "You already requested this run");
        int sequence = integer(run.data(), "nextRequestSeq") + 1;
        String time = now();
        String requestId = runId + "~" + sequence;
        Map<String, Object> request = new HashMap<>(run.data());
        request.put("requestId", requestId); request.put("runId", runId);
        request.put("volunteerId", actor); request.put("sequence", sequence);
        request.put("status", "PENDING"); request.put("createdAt", time);
        Map<String, Object> changed = copy(run); changed.put("nextRequestSeq", sequence); changed.put("updatedAt", time);
        try {
            store.transact(List.of(
                    store.put(runPk(runId), "META", run.version() + 1, changed,
                            "RUN#OPEN", str(run.data(), "createdAt") + "#" + runId, null, null, run.version()),
                    store.put(runPk(runId), String.format("REQ#%010d", sequence), 1, request,
                            "REQUEST#PENDING", time + "#" + requestId, "USER#" + actor,
                            "REQUEST#" + time + "#" + requestId, null),
                    store.put(runPk(runId), "VOL#" + actor, 1, Map.of("requestId", requestId),
                            null, null, null, null, null)));
        } catch (TransactionCanceledException e) { throw conflict("REQUEST_RACE", "Run request changed; try again"); }
        return request;
    }

    public List<Map<String, Object>> requestInbox() {
        return runRequests("PENDING");
    }

    public List<Map<String, Object>> runRequests(String status) {
        String normalized = status == null || status.isBlank() ? "PENDING" : status.trim().toUpperCase();
        if (!List.of("PENDING", "APPROVED").contains(normalized)) {
            throw new IllegalArgumentException("Invalid run request status");
        }
        if ("APPROVED".equals(normalized)) {
            return store.index("g1-index", "REQUEST#APPROVED").stream()
                    .map(Row::data)
                    .sorted(Comparator.comparing(value -> str(value, "decidedAt")))
                    .toList();
        }
        return store.index("g1-index", "REQUEST#PENDING").stream()
                .filter(row -> {
                    Row run = store.get(row.pk(), "META");
                    return run != null && "OPEN".equals(str(run.data(), "status"));
                }).map(row -> {
                    Map<String, Object> value = new HashMap<>(row.data());
                    value.put("run", required(row.pk()).data());
                    return value;
                }).sorted(Comparator.comparing(value -> str(value, "createdAt"))).toList();
    }

    public List<Map<String, Object>> myRuns(String actor) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Row row : store.index("g3-index", "USER#" + actor)) {
            if (row.sk().equals("META") && row.pk().startsWith("RUN#")) out.add(row.data());
            if (row.sk().startsWith("REQ#") && row.pk().startsWith("RUN#") &&
                    "PENDING".equals(str(row.data(), "status"))) {
                Row run = store.get(row.pk(), "META");
                if (run != null && "OPEN".equals(str(run.data(), "status"))) {
                    Map<String, Object> pending = new HashMap<>(run.data());
                    pending.put("status", "PENDING"); out.add(pending);
                }
            }
        }
        return out;
    }

    public Map<String, Object> decideRun(String requestId, String decision, String manager) {
        int split = requestId.lastIndexOf('~');
        if (split < 1) throw new IllegalArgumentException("Invalid request ID");
        String runId = requestId.substring(0, split);
        int sequence = Integer.parseInt(requestId.substring(split + 1));
        String reqSk = String.format("REQ#%010d", sequence);
        Row request = store.get(runPk(runId), reqSk);
        Row run = required(runPk(runId));
        if (request == null || !"PENDING".equals(str(request.data(), "status")) ||
                !"OPEN".equals(str(run.data(), "status"))) throw conflict("REQUEST_CLOSED", "Run request is no longer pending");
        String time = now();
        if ("APPROVE".equals(decision)) {
            if (donorPickup(run.data()) && donations.findById(str(run.data(), "donationId"))
                    .map(donation -> !"SUBMITTED".equals(donation.getStatus())).orElse(true))
                throw conflict("DONATION_RECEIVED", "This donation is already at the hub");
            int first = store.partition(runPk(runId), "REQ#").stream()
                    .filter(row -> "PENDING".equals(str(row.data(), "status")))
                    .mapToInt(row -> integer(row.data(), "sequence")).min().orElse(Integer.MAX_VALUE);
            if (first != sequence) throw conflict("FCFS_ORDER", "An earlier volunteer request must be decided first");
        } else if (!"DECLINE".equals(decision)) throw new IllegalArgumentException("Invalid decision");
        Map<String, Object> changedRequest = copy(request);
        changedRequest.put("status", "APPROVE".equals(decision) ? "APPROVED" : "DECLINED");
        changedRequest.put("decidedAt", time); changedRequest.put("managerId", manager);
        List<TransactWriteItem> tx = new ArrayList<>();
        tx.add(store.put(runPk(runId), reqSk, request.version() + 1, changedRequest,
                "REQUEST#" + str(changedRequest, "status"), str(request.data(), "createdAt") + "#" + requestId,
                "USER#" + str(request.data(), "volunteerId"), "REQUEST#" + str(request.data(), "createdAt") + "#" + requestId,
                request.version()));
        if ("APPROVE".equals(decision)) {
            if (!donorPickup(run.data())) {
                String hubId = str(run.data(), "hubId"), itemType = str(run.data(), "itemType");
                int qty = integer(run.data(), "quantity");
                Map<String, AttributeValue> current = stock(hubId, itemType);
                int version = stockInt(current, "version");
                Update stockUpdate = Update.builder().tableName(names.stock())
                        .key(Map.of("cpId", s(hubId), "itemType", s(itemType)))
                        .updateExpression("SET available = available - :q, reserved = if_not_exists(reserved, :zero) + :q, openCommitted = openCommitted - :q, version = :next")
                        .conditionExpression("version = :version AND available >= :q AND openCommitted >= :q")
                        .expressionAttributeValues(Map.of(":q", n(qty), ":zero", n(0), ":version", n(version), ":next", n(version + 1)))
                        .build();
                tx.add(TransactWriteItem.builder().update(stockUpdate).build());
            }
            Map<String, Object> changedRun = copy(run);
            changedRun.put("status", "TAKEN"); changedRun.put("volunteerId", str(request.data(), "volunteerId"));
            changedRun.put("updatedAt", time); changedRun.put("approvedAt", time);
            tx.add(store.put(runPk(runId), "META", run.version() + 1, changedRun,
                    "RUN#TAKEN", str(run.data(), "createdAt") + "#" + runId,
                    "USER#" + str(request.data(), "volunteerId"), "RUN#" + str(run.data(), "createdAt") + "#" + runId,
                    run.version()));
        } else {
            Map<String, Object> changedRun = copy(run); changedRun.put("updatedAt", time);
            tx.add(store.put(runPk(runId), "META", run.version() + 1, changedRun,
                    "RUN#OPEN", str(run.data(), "createdAt") + "#" + runId, null, null, run.version()));
            tx.add(TransactWriteItem.builder().delete(Delete.builder().tableName(store.table())
                    .key(Map.of("pk", s(runPk(runId)), "sk", s("VOL#" + str(request.data(), "volunteerId"))))
                    .conditionExpression("attribute_exists(pk)").build()).build());
        }
        try { store.transact(tx); }
        catch (TransactionCanceledException e) { throw conflict("DECISION_RACE", "Run or stock changed; refresh and try again"); }
        return changedRequest;
    }

    public Map<String, Object> pickup(String runId, String actor) {
        Row run = required(runPk(runId));
        if (!actor.equals(str(run.data(), "volunteerId"))) throw new ForbiddenException("Only the assigned volunteer can pick up");
        if (!"TAKEN".equals(str(run.data(), "status"))) throw conflict("INVALID_STATUS", "Run is not ready for pickup");
        int qty = integer(run.data(), "quantity");
        String hubId = str(run.data(), "hubId"), itemType = str(run.data(), "itemType");
        int version = stockInt(stock(hubId, itemType), "version");
        Map<String, Object> changed = copy(run); changed.put("status", "IN_TRANSIT"); changed.put("updatedAt", now());
        if (donorPickup(run.data())) {
            try { store.transact(List.of(store.put(runPk(runId), "META", run.version() + 1, changed,
                    "RUN#IN_TRANSIT", str(run.data(), "createdAt") + "#" + runId,
                    "USER#" + actor, "RUN#" + str(run.data(), "createdAt") + "#" + runId, run.version()))); }
            catch (TransactionCanceledException e) { throw conflict("PICKUP_RACE", "Run changed"); }
            return changed;
        }
        Update stockUpdate = Update.builder().tableName(names.stock())
                .key(Map.of("cpId", s(hubId), "itemType", s(itemType)))
                .updateExpression("SET reserved = reserved - :q, inTransit = if_not_exists(inTransit, :zero) + :q, version = :next")
                .conditionExpression("version = :version AND reserved >= :q")
                .expressionAttributeValues(Map.of(":q", n(qty), ":zero", n(0), ":version", n(version), ":next", n(version + 1))).build();
        try { store.transact(List.of(store.put(runPk(runId), "META", run.version() + 1, changed,
                "RUN#IN_TRANSIT", str(run.data(), "createdAt") + "#" + runId,
                "USER#" + actor, "RUN#" + str(run.data(), "createdAt") + "#" + runId, run.version()),
                TransactWriteItem.builder().update(stockUpdate).build())); }
        catch (TransactionCanceledException e) { throw conflict("PICKUP_RACE", "Run or stock changed"); }
        return changed;
    }

    public Map<String, Object> backoff(String runId, String actor) {
        Row run = required(runPk(runId));
        String status = str(run.data(), "status");
        if ("OPEN".equals(status)) {
            Row guard = store.get(runPk(runId), "VOL#" + actor);
            if (guard == null) throw conflict("NO_REQUEST", "No active request to withdraw");
            String requestId = str(guard.data(), "requestId");
            int sequence = Integer.parseInt(requestId.substring(requestId.lastIndexOf('~') + 1));
            String sk = String.format("REQ#%010d", sequence);
            Row request = store.get(runPk(runId), sk);
            if (request == null || !"PENDING".equals(str(request.data(), "status"))) throw conflict("REQUEST_CLOSED", "Request is already closed");
            Map<String, Object> changed = copy(request); changed.put("status", "WITHDRAWN");
            store.transact(List.of(store.put(runPk(runId), sk, request.version() + 1, changed,
                    "REQUEST#WITHDRAWN", str(request.data(), "createdAt") + "#" + requestId,
                    "USER#" + actor, "REQUEST#" + str(request.data(), "createdAt") + "#" + requestId,
                    request.version()), TransactWriteItem.builder().delete(Delete.builder()
                    .tableName(store.table()).key(Map.of("pk", s(runPk(runId)), "sk", s("VOL#" + actor)))
                    .conditionExpression("#v = :expected")
                    .expressionAttributeNames(Map.of("#v", "version"))
                    .expressionAttributeValues(Map.of(":expected", n(guard.version()))).build()).build()));
            return changed;
        }
        if (!"TAKEN".equals(status) || !actor.equals(str(run.data(), "volunteerId")))
            throw conflict("INVALID_BACKOFF", "This run cannot be backed off after pickup");
        if (donorPickup(run.data())) {
            Map<String, Object> changed = copy(run);
            changed.put("status", "OPEN"); changed.put("volunteerId", ""); changed.put("updatedAt", now());
            try { store.transact(List.of(store.put(runPk(runId), "META", run.version() + 1, changed,
                    "RUN#OPEN", str(run.data(), "createdAt") + "#" + runId, null, null, run.version()))); }
            catch (TransactionCanceledException e) { throw conflict("BACKOFF_RACE", "Run changed"); }
            return changed;
        }
        String hubId = str(run.data(), "hubId"), itemType = str(run.data(), "itemType"), needId = str(run.data(), "needId");
        int qty = integer(run.data(), "quantity"), version = stockInt(stock(hubId, itemType), "version");
        Row need = required(needPk(needId));
        Map<String, Object> changedRun = copy(run); changedRun.put("status", "CANCELLED"); changedRun.put("updatedAt", now());
        Map<String, Object> changedNeed = copy(need);
        changedNeed.put("activeRunQty", integer(need.data(), "activeRunQty") - qty);
        changedNeed.put("unallocatedQty", integer(need.data(), "unallocatedQty") + qty);
        Update stockUpdate = Update.builder().tableName(names.stock())
                .key(Map.of("cpId", s(hubId), "itemType", s(itemType)))
                .updateExpression("SET available = available + :q, reserved = reserved - :q, version = :next")
                .conditionExpression("version = :version AND reserved >= :q")
                .expressionAttributeValues(Map.of(":q", n(qty), ":version", n(version), ":next", n(version + 1))).build();
        try { store.transact(List.of(
                store.put(runPk(runId), "META", run.version() + 1, changedRun,
                        "RUN#CANCELLED", str(run.data(), "createdAt") + "#" + runId,
                        "USER#" + actor, "RUN#" + str(run.data(), "createdAt") + "#" + runId, run.version()),
                store.put(needPk(needId), "META", need.version() + 1, changedNeed,
                        "NEED#OPEN", str(need.data(), "createdAt") + "#" + needId,
                        "USER#" + str(need.data(), "creatorId"), "NEED#" + str(need.data(), "createdAt") + "#" + needId,
                        need.version()), TransactWriteItem.builder().update(stockUpdate).build())); }
        catch (TransactionCanceledException e) { throw conflict("BACKOFF_RACE", "Run changed; refresh and try again"); }
        replanNeed(needId);
        return changedRun;
    }
}
