package com.blanketrun.service;

import com.blanketrun.config.TableNames;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.ForbiddenException;
import com.blanketrun.repository.WorkflowStore;
import com.blanketrun.repository.WorkflowStore.Row;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminAddUserToGroupRequest;
import software.amazon.awssdk.services.cognitoidentityprovider.model.AdminRemoveUserFromGroupRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.blanketrun.repository.WorkflowStore.integer;
import static com.blanketrun.repository.WorkflowStore.n;
import static com.blanketrun.repository.WorkflowStore.s;
import static com.blanketrun.repository.WorkflowStore.str;

@Service
public class WorkflowExtrasService {
    private static final Logger log = LoggerFactory.getLogger(WorkflowExtrasService.class);
    private final WorkflowStore store;
    private final DynamoDbClient db;
    private final TableNames names;
    private final WorkflowService workflow;
    private final StockService stockService;
    private final String userPoolId;
    private final String region;
    private final boolean localMode;
    private volatile CognitoIdentityProviderClient cognito;

    public WorkflowExtrasService(WorkflowStore store, DynamoDbClient db, TableNames names,
                                 WorkflowService workflow, StockService stockService,
                                 @Value("${cognito.user-pool-id:}") String userPoolId,
                                 @Value("${aws.region:ap-southeast-2}") String region,
                                 @Value("${workflow.local-mode:false}") boolean localMode) {
        this.store = store; this.db = db; this.names = names; this.workflow = workflow; this.stockService = stockService;
        this.userPoolId = userPoolId; this.region = region; this.localMode = localMode;
    }

    private static ConflictException conflict(String code, String message) {
        return new ConflictException(code, message, Map.of());
    }
    private static String now() { return Instant.now().toString(); }
    private static Map<String, Object> copy(Row row) { return new HashMap<>(row.data()); }
    private Row run(String id) {
        Row row = store.get("RUN#" + id, "META");
        if (row == null) throw new IllegalArgumentException("Run not found");
        return row;
    }
    private TransactWriteItem putRun(Row row, Map<String, Object> data) {
        String id = str(data, "runId");
        String volunteer = str(data, "volunteerId");
        return store.put("RUN#" + id, "META", row.version() + 1, data,
                "RUN#" + str(data, "status"), str(data, "createdAt") + "#" + id,
                volunteer.isBlank() ? null : "USER#" + volunteer,
                volunteer.isBlank() ? null : "RUN#" + str(data, "createdAt") + "#" + id,
                row.version());
    }

    public Map<String, Object> contributionSummary(String runId, String actor) {
        run(runId);
        int total = 0, count = 0;
        Map<String, Object> mine = null;
        for (Row row : store.partition("RUN#" + runId, "PROMISE#")) {
            Map<String, Object> promise = row.data();
            if (!"PROMISED".equals(str(promise, "status"))) continue;
            total += integer(promise, "amount"); count++;
            if (actor.equals(str(promise, "contributorId"))) mine = promise;
        }
        Map<String, Object> result = new HashMap<>();
        result.put("totalPromised", total); result.put("count", count); result.put("myPromise", mine);
        return result;
    }

    public Map<String, Object> promise(String runId, String actor, int amount, String idempotencyKey) {
        if (amount < 1 || amount > 10_000_000) throw new IllegalArgumentException("Invalid contribution amount");
        Row run = run(runId);
        if (!List.of("TAKEN", "IN_TRANSIT").contains(str(run.data(), "status")))
            throw conflict("RUN_NOT_TAKEN", "Only taken runs accept promises");
        if (actor.equals(str(run.data(), "volunteerId"))) throw new ForbiddenException("The delivery volunteer cannot contribute to their own run");
        String id = idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString()
                : UUID.nameUUIDFromBytes((runId + "#" + actor + "#" + idempotencyKey).getBytes(StandardCharsets.UTF_8)).toString();
        Row existing = store.get("RUN#" + runId, "PROMISE#" + id);
        if (existing != null) return existing.data();
        String time = now();
        Map<String, Object> pledge = new HashMap<>();
        pledge.put("promiseId", id); pledge.put("runId", runId); pledge.put("contributorId", actor);
        pledge.put("amount", amount); pledge.put("status", "PROMISED"); pledge.put("createdAt", time);
        Map<String, Object> changed = copy(run);
        changed.put("pledgedTotal", integer(run.data(), "pledgedTotal") + amount);
        changed.put("pledgedCount", integer(run.data(), "pledgedCount") + 1);
        try {
            store.transact(List.of(putRun(run, changed), store.put("RUN#" + runId, "PROMISE#" + id, 1,
                    pledge, null, null, "USER#" + actor, "PROMISE#" + time + "#" + id, null)));
        } catch (TransactionCanceledException e) { throw conflict("PROMISE_RACE", "Run changed; retry the promise"); }
        return pledge;
    }

    public void cancelPromise(String runId, String promiseId, String actor) {
        Row row = store.get("RUN#" + runId, "PROMISE#" + promiseId);
        if (row == null) throw new IllegalArgumentException("Promise not found");
        if (!actor.equals(str(row.data(), "contributorId"))) throw new ForbiddenException("Only the contributor may cancel a promise");
        if (!"PROMISED".equals(str(row.data(), "status"))) return;
        Row run = run(runId);
        Map<String, Object> changed = copy(row); changed.put("status", "CANCELLED"); changed.put("updatedAt", now());
        Map<String, Object> changedRun = copy(run);
        changedRun.put("pledgedTotal", Math.max(0, integer(run.data(), "pledgedTotal") - integer(row.data(), "amount")));
        changedRun.put("pledgedCount", Math.max(0, integer(run.data(), "pledgedCount") - 1));
        try { store.transact(List.of(putRun(run, changedRun), store.put("RUN#" + runId,
                "PROMISE#" + promiseId, row.version() + 1, changed, null, null,
                "USER#" + actor, "PROMISE#" + str(row.data(), "createdAt") + "#" + promiseId, row.version()))); }
        catch (TransactionCanceledException e) { throw conflict("PROMISE_RACE", "Promise changed; retry"); }
    }

    public Map<String, Object> report(String runId, String actor, Map<String, Object> input) {
        Row run = run(runId);
        if (!actor.equals(str(run.data(), "volunteerId"))) throw new ForbiddenException("Only the assigned volunteer may report delivery");
        if (!"IN_TRANSIT".equals(str(run.data(), "status"))) throw conflict("INVALID_STATUS", "Run is not in transit");
        int quantity = integer(input, "deliveredQty");
        if (quantity != integer(run.data(), "quantity")) throw new IllegalArgumentException("Partial delivery needs manager reconciliation");
        String id = UUID.nameUUIDFromBytes((runId + "#" + run.version()).getBytes(StandardCharsets.UTF_8)).toString();
        String time = now();
        Map<String, Object> report = new HashMap<>(input);
        report.put("reportId", id); report.put("runId", runId); report.put("needId", run.data().get("needId"));
        report.put("kind", run.data().get("kind"));
        report.put("itemType", run.data().get("itemType")); report.put("volunteerId", actor);
        report.put("collectionPoint", run.data().get("collectionPoint")); report.put("shelter", run.data().get("shelter"));
        report.put("status", "PENDING"); report.put("reportedAt", time);
        Map<String, Object> changed = copy(run); changed.put("status", "DELIVERY_REPORTED"); changed.put("updatedAt", time);
        try { store.transact(List.of(putRun(run, changed), store.put("REPORT#" + id, "META", 1,
                report, "REPORT#PENDING", time + "#" + id, null, null, null))); }
        catch (TransactionCanceledException e) { throw conflict("REPORT_RACE", "Delivery report already exists or run changed"); }
        return report;
    }

    public List<Map<String, Object>> pendingReports() {
        return reportsByStatus("PENDING");
    }

    public List<Map<String, Object>> reportsByStatus(String status) {
        String normalized = status == null || status.isBlank() ? "PENDING" : status.trim().toUpperCase();
        if (!List.of("PENDING", "VERIFIED", "DISPUTED", "RESOLVED").contains(normalized)) {
            throw new IllegalArgumentException("Invalid delivery report status");
        }
        return store.index("g1-index", "REPORT#" + normalized).stream().map(Row::data).toList();
    }

    public void confirmDonorDropoff(String donationId, String manager) {
        String runId = UUID.nameUUIDFromBytes(("DONOR_PICKUP#" + donationId).getBytes(StandardCharsets.UTF_8)).toString();
        Row pickup = store.get("RUN#" + runId, "META");
        if (pickup == null || !"DONOR_PICKUP".equals(str(pickup.data(), "kind")) ||
                !"DELIVERY_REPORTED".equals(str(pickup.data(), "status")))
            throw conflict("DROPOFF_NOT_REPORTED", "Wait for the volunteer to report the hub drop-off");
        Map<String, Object> report = pendingReports().stream()
                .filter(item -> runId.equals(str(item, "runId"))).findFirst()
                .orElseThrow(() -> conflict("DROPOFF_NOT_REPORTED", "The volunteer drop-off report is missing"));
        if (integer(report, "deliveredQty") != integer(pickup.data(), "quantity"))
            throw conflict("INCOMPLETE_DROPOFF", "The full listed quantity has not been reported at the hub");
        decideReport(str(report, "reportId"), "VERIFY", manager);
    }

    public Map<String, Object> decideReport(String reportId, String decision, String manager) {
        Row report = store.get("REPORT#" + reportId, "META");
        if (report == null) throw new IllegalArgumentException("Report not found");
        if (!"PENDING".equals(str(report.data(), "status"))) throw conflict("REPORT_CLOSED", "Report is already decided");
        Row run = run(str(report.data(), "runId"));
        if (!"DELIVERY_REPORTED".equals(str(run.data(), "status"))) throw conflict("RUN_CHANGED", "Run status changed");
        if (!List.of("VERIFY", "DISPUTE").contains(decision)) throw new IllegalArgumentException("Invalid decision");
        boolean donorPickup = "DONOR_PICKUP".equals(str(run.data(), "kind"));
        if (donorPickup && "VERIFY".equals(decision))
            stockService.confirmDonation(str(run.data(), "donationId"), manager);
        Map<String, Object> changedReport = copy(report); changedReport.put("status", "VERIFY".equals(decision) ? "VERIFIED" : "DISPUTED");
        changedReport.put("managerId", manager); changedReport.put("decidedAt", now());
        Map<String, Object> changedRun = copy(run); changedRun.put("status", "VERIFY".equals(decision) ? "DELIVERED" : "NEEDS_REVIEW");
        changedRun.put("updatedAt", now());
        List<TransactWriteItem> tx = new ArrayList<>();
        tx.add(putRun(run, changedRun));
        tx.add(store.put("REPORT#" + reportId, "META", report.version() + 1, changedReport,
                "REPORT#" + str(changedReport, "status"), str(report.data(), "reportedAt") + "#" + reportId,
                null, null, report.version()));
        if ("VERIFY".equals(decision) && !donorPickup) {
            String needId = str(run.data(), "needId"), hubId = str(run.data(), "hubId"), itemType = str(run.data(), "itemType");
            int qty = integer(run.data(), "quantity");
            Row need = store.get("NEED#" + needId, "META");
            if (need == null) throw new IllegalArgumentException("Need not found");
            Map<String, Object> changedNeed = copy(need);
            changedNeed.put("activeRunQty", integer(need.data(), "activeRunQty") - qty);
            changedNeed.put("deliveredQty", integer(need.data(), "deliveredQty") + qty);
            if (integer(changedNeed, "deliveredQty") >= integer(changedNeed, "requestedQty")) changedNeed.put("status", "FULFILLED");
            tx.add(store.put("NEED#" + needId, "META", need.version() + 1, changedNeed,
                    "NEED#" + str(changedNeed, "status"), str(need.data(), "createdAt") + "#" + needId,
                    "USER#" + str(need.data(), "creatorId"), "NEED#" + str(need.data(), "createdAt") + "#" + needId,
                    need.version()));
            Map<String, AttributeValue> stock = db.getItem(GetItemRequest.builder().tableName(names.stock())
                    .key(Map.of("cpId", s(hubId), "itemType", s(itemType))).consistentRead(true).build()).item();
            int version = Integer.parseInt(stock.get("version").n());
            Update update = Update.builder().tableName(names.stock())
                    .key(Map.of("cpId", s(hubId), "itemType", s(itemType)))
                    .updateExpression("SET inTransit = inTransit - :q, delivered = if_not_exists(delivered, :zero) + :q, version = :next")
                    .conditionExpression("version = :version AND inTransit >= :q")
                    .expressionAttributeValues(Map.of(":q", n(qty), ":zero", n(0), ":version", n(version), ":next", n(version + 1)))
                    .build();
            tx.add(TransactWriteItem.builder().update(update).build());
        }
        try { store.transact(tx); }
        catch (TransactionCanceledException e) { throw conflict("REPORT_RACE", "Delivery state changed; refresh and retry"); }
        if (donorPickup && "VERIFY".equals(decision)) {
            try { workflow.replanOpenNeeds(); }
            catch (Exception e) { log.warn("Donor pickup verified, but need allocation must be retried: {}", e.getMessage()); }
        }
        return changedReport;
    }

    public Map<String, Object> resolveReport(String reportId, String manager, Map<String, Object> input) {
        Row report = store.get("REPORT#" + reportId, "META");
        if (report == null) throw new IllegalArgumentException("Report not found");
        if (!"DISPUTED".equals(str(report.data(), "status")))
            throw conflict("REPORT_NOT_DISPUTED", "Only a disputed report can be reconciled");
        Row run = run(str(report.data(), "runId"));
        if (!"NEEDS_REVIEW".equals(str(run.data(), "status"))) throw conflict("RUN_CHANGED", "Run is not under review");
        if ("DONOR_PICKUP".equals(str(run.data(), "kind")))
            return resolveDonorPickup(report, run, manager, input);
        int qty = integer(run.data(), "quantity");
        int delivered = exactQuantity(input, "deliveredQty", qty);
        int returned = exactQuantity(input, "returnedQty", qty);
        int lost = exactQuantity(input, "lostQty", qty);
        if (delivered + returned + lost != qty)
            throw new IllegalArgumentException("Delivered, returned and lost quantities must equal the run quantity");

        String needId = str(run.data(), "needId"), hubId = str(run.data(), "hubId"), itemType = str(run.data(), "itemType");
        Row need = store.get("NEED#" + needId, "META");
        if (need == null) throw new IllegalArgumentException("Need not found");
        Map<String, AttributeValue> stock = db.getItem(GetItemRequest.builder().tableName(names.stock())
                .key(Map.of("cpId", s(hubId), "itemType", s(itemType))).consistentRead(true).build()).item();
        if (stock == null || !stock.containsKey("version")) throw new IllegalArgumentException("Hub stock not found");
        int version = Integer.parseInt(stock.get("version").n());
        String time = now();
        Map<String, Object> changedRun = copy(run);
        changedRun.put("status", "DELIVERED");
        changedRun.put("deliveredQty", delivered); changedRun.put("returnedQty", returned);
        changedRun.put("lostQty", lost); changedRun.put("updatedAt", time);
        Map<String, Object> changedNeed = copy(need);
        changedNeed.put("activeRunQty", integer(need.data(), "activeRunQty") - qty);
        changedNeed.put("deliveredQty", integer(need.data(), "deliveredQty") + delivered);
        changedNeed.put("unallocatedQty", integer(need.data(), "unallocatedQty") + returned + lost);
        if (integer(changedNeed, "deliveredQty") >= integer(changedNeed, "requestedQty"))
            changedNeed.put("status", "FULFILLED");
        Map<String, Object> changedReport = copy(report);
        changedReport.put("status", "RESOLVED"); changedReport.put("resolvedAt", time);
        changedReport.put("resolvedBy", manager); changedReport.put("deliveredQty", delivered);
        changedReport.put("returnedQty", returned); changedReport.put("lostQty", lost);
        Update stockUpdate = Update.builder().tableName(names.stock())
                .key(Map.of("cpId", s(hubId), "itemType", s(itemType)))
                .updateExpression("SET inTransit = inTransit - :q, delivered = if_not_exists(delivered, :zero) + :delivered, " +
                        "available = available + :returned, lost = if_not_exists(lost, :zero) + :lost, version = :next")
                .conditionExpression("version = :version AND inTransit >= :q")
                .expressionAttributeValues(Map.of(":q", n(qty), ":delivered", n(delivered),
                        ":returned", n(returned), ":lost", n(lost), ":zero", n(0),
                        ":version", n(version), ":next", n(version + 1))).build();
        try { store.transact(List.of(putRun(run, changedRun),
                store.put("NEED#" + needId, "META", need.version() + 1, changedNeed,
                        "NEED#" + str(changedNeed, "status"), str(need.data(), "createdAt") + "#" + needId,
                        "USER#" + str(need.data(), "creatorId"), "NEED#" + str(need.data(), "createdAt") + "#" + needId,
                        need.version()),
                store.put("REPORT#" + reportId, "META", report.version() + 1, changedReport,
                        "REPORT#RESOLVED", str(report.data(), "reportedAt") + "#" + reportId,
                        null, null, report.version()),
                TransactWriteItem.builder().update(stockUpdate).build())); }
        catch (TransactionCanceledException e) { throw conflict("RECONCILIATION_RACE", "Delivery state changed; retry"); }
        if (returned + lost > 0) {
            try { workflow.replanNeed(needId); }
            catch (Exception e) { log.warn("Delivery {} reconciled; replan for need {} is pending: {}",
                    reportId, needId, e.getMessage()); }
        }
        return changedReport;
    }

    private Map<String, Object> resolveDonorPickup(Row report, Row run, String manager, Map<String, Object> input) {
        int qty = integer(run.data(), "quantity");
        int delivered = exactQuantity(input, "deliveredQty", qty);
        int returned = exactQuantity(input, "returnedQty", qty);
        int lost = exactQuantity(input, "lostQty", qty);
        if (lost != 0 || !((delivered == qty && returned == 0) || (delivered == 0 && returned == qty)))
            throw new IllegalArgumentException("Donor pickup can be resolved only as fully received or returned to donor");
        if (delivered == qty) stockService.confirmDonation(str(run.data(), "donationId"), manager);
        String time = now(), runId = str(run.data(), "runId"), reportId = str(report.data(), "reportId");
        Map<String, Object> changedRun = copy(run), changedReport = copy(report);
        changedRun.put("status", delivered == qty ? "DELIVERED" : "OPEN");
        changedRun.put("volunteerId", delivered == qty ? str(run.data(), "volunteerId") : "");
        changedRun.put("updatedAt", time);
        changedReport.put("status", "RESOLVED"); changedReport.put("resolvedAt", time);
        changedReport.put("resolvedBy", manager); changedReport.put("deliveredQty", delivered);
        changedReport.put("returnedQty", returned); changedReport.put("lostQty", 0);
        try { store.transact(List.of(
                store.put("RUN#" + runId, "META", run.version() + 1, changedRun,
                        "RUN#" + str(changedRun, "status"), str(run.data(), "createdAt") + "#" + runId,
                        delivered == qty ? "USER#" + str(run.data(), "volunteerId") : null,
                        delivered == qty ? "RUN#" + str(run.data(), "createdAt") + "#" + runId : null,
                        run.version()),
                store.put("REPORT#" + reportId, "META", report.version() + 1, changedReport,
                        "REPORT#RESOLVED", str(report.data(), "reportedAt") + "#" + reportId,
                        null, null, report.version()))); }
        catch (TransactionCanceledException e) { throw conflict("RECONCILIATION_RACE", "Delivery state changed; retry"); }
        if (delivered == qty) {
            try { workflow.replanOpenNeeds(); }
            catch (Exception e) { log.warn("Donor pickup reconciled, but need allocation must be retried: {}", e.getMessage()); }
        }
        return changedReport;
    }

    private static int exactQuantity(Map<String, Object> input, String field, int max) {
        Object raw = input.get(field);
        if (!(raw instanceof Number value) || !Double.isFinite(value.doubleValue()) ||
                value.doubleValue() != Math.rint(value.doubleValue()) || value.doubleValue() < 0 ||
                value.doubleValue() > max) throw new IllegalArgumentException("Invalid " + field);
        return value.intValue();
    }

    public List<Map<String, Object>> myApplications(String actor) {
        Row row = store.get("ROLE#" + actor, "META");
        return row == null ? List.of() : List.of(row.data());
    }
    public List<Map<String, Object>> pendingApplications() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.addAll(store.index("g1-index", "ROLE#PENDING").stream().map(Row::data).toList());
        out.addAll(store.index("g1-index", "ROLE#SYNC_FAILED").stream().map(Row::data).toList());
        return out;
    }
    public Map<String, Object> applyForVolunteer(String actor, String username, String name, String email) {
        Row old = store.get("ROLE#" + actor, "META");
        if (old != null && List.of("PENDING", "APPROVING", "APPROVED").contains(str(old.data(), "status"))) return old.data();
        String time = now();
        Map<String, Object> application = new HashMap<>();
        application.put("id", actor); application.put("userId", actor); application.put("username", username);
        application.put("name", name); application.put("email", email); application.put("status", "PENDING");
        application.put("createdAt", time);
        try { store.transact(List.of(store.put("ROLE#" + actor, "META", old == null ? 1 : old.version() + 1,
                application, "ROLE#PENDING", time + "#" + actor, "USER#" + actor,
                "ROLE#" + time + "#" + actor, old == null ? null : old.version()))); }
        catch (TransactionCanceledException e) { throw conflict("APPLICATION_RACE", "Volunteer application changed"); }
        return application;
    }

    private CognitoIdentityProviderClient cognito() {
        if (cognito == null) synchronized (this) {
            if (cognito == null) cognito = CognitoIdentityProviderClient.builder().region(Region.of(region))
                    .httpClient(UrlConnectionHttpClient.builder().build()).build();
        }
        return cognito;
    }

    public Map<String, Object> decideApplication(String applicantId, String decision, String manager) {
        Row row = store.get("ROLE#" + applicantId, "META");
        if (row == null) throw new IllegalArgumentException("Application not found");
        String status = str(row.data(), "status");
        if (!List.of("PENDING", "SYNC_FAILED").contains(status)) throw conflict("APPLICATION_CLOSED", "Application already decided");
        if (!List.of("APPROVED", "DECLINED").contains(decision)) throw new IllegalArgumentException("Invalid decision");
        Map<String, Object> changed = copy(row);
        changed.put("status", "APPROVED".equals(decision) ? "APPROVING" : "DECLINED");
        changed.put("managerId", manager); changed.put("decidedAt", now());
        store.transact(List.of(store.put("ROLE#" + applicantId, "META", row.version() + 1, changed,
                "ROLE#" + str(changed, "status"), str(row.data(), "createdAt") + "#" + applicantId,
                "USER#" + applicantId, "ROLE#" + str(row.data(), "createdAt") + "#" + applicantId, row.version())));
        if ("DECLINED".equals(decision)) return changed;
        try {
            if (!localMode) {
                if (userPoolId == null || userPoolId.isBlank()) throw new IllegalStateException("Cognito user pool ID is not configured");
                cognito().adminAddUserToGroup(AdminAddUserToGroupRequest.builder().userPoolId(userPoolId)
                        .username(str(changed, "username")).groupName("VOLUNTEER").build());
                cognito().adminRemoveUserFromGroup(AdminRemoveUserFromGroupRequest.builder().userPoolId(userPoolId)
                        .username(str(changed, "username")).groupName("DONOR").build());
            }
            changed.put("status", "APPROVED");
        } catch (Exception e) {
            changed.put("status", "SYNC_FAILED");
            changed.put("syncError", e.getMessage());
        }
        Row latest = store.get("ROLE#" + applicantId, "META");
        store.transact(List.of(store.put("ROLE#" + applicantId, "META", latest.version() + 1, changed,
                "ROLE#" + str(changed, "status"), str(changed, "createdAt") + "#" + applicantId,
                "USER#" + applicantId, "ROLE#" + str(changed, "createdAt") + "#" + applicantId, latest.version())));
        return changed;
    }
}
