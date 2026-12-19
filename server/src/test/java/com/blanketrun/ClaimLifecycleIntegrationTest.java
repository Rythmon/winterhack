package com.blanketrun;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockRepository;
import com.blanketrun.util.Timestamps;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ClaimLifecycleIntegrationTest {

    private static final String ITEM_TYPE = "BLANKET";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired StockRepository stockRepository;
    @Autowired ShelterRequestRepository shelterRequestRepository;
    @Autowired DynamoDbClient dynamoDbClient;
    @Autowired TableNames tableNames;

    private void seedFixtures(String cpId, String shelterId) {
        dynamoDbClient.putItem(PutItemRequest.builder()
                .tableName(tableNames.collectionPoints())
                .item(Map.of(
                        "cpId", AttributeValue.fromS(cpId),
                        "name", AttributeValue.fromS("Test CP " + cpId),
                        "active", AttributeValue.fromBool(true)))
                .build());

        dynamoDbClient.putItem(PutItemRequest.builder()
                .tableName(tableNames.shelters())
                .item(Map.of(
                        "shelterId", AttributeValue.fromS(shelterId),
                        "name", AttributeValue.fromS("Test Shelter " + shelterId),
                        "active", AttributeValue.fromBool(true)))
                .build());
    }

    // 1. Happy path: donate -> match -> claim -> pickup -> deliver (invariants checked at every step)
    @Test
    void happyPath_checksInvariantsAtEveryStep() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);
        String volunteer = "vol-" + UUID.randomUUID();

        // Donate 10
        donate(cpId, ITEM_TYPE, 10, "coord-1");
        assertStockInvariants(cpId, ITEM_TYPE, 10, 0, 0, 10);

        // Create shelter need for 10 (matchable)
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 0, 10, 10, "OPEN");

        // Claim 10
        JsonNode claimed = createClaim(volunteer, UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 10, reqVersion)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value(ClaimStatus.CLAIMED.name()))
                .andReturnJson();
        String claimId = claimed.get("claimId").asText();

        assertStockInvariants(cpId, ITEM_TYPE, 0, 10, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 10, 0, 10, "OPEN");

        // Verify GET /claims/mine returns the claim
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(200))
                .untilAsserted(() ->
                        mvc.perform(get("/claims/mine").header("X-Actor-Id", volunteer))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$[?(@.claimId == '" + claimId + "')]").exists())
                );

        // Pickup
        mvc.perform(post("/claims/{id}/pickup", claimId).header("X-Actor-Id", volunteer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.PICKED_UP.name()));

        assertStockInvariants(cpId, ITEM_TYPE, 0, 10, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 10, 0, 10, "OPEN");

        // Deliver -> flips ShelterRequest to FULFILLED
        mvc.perform(post("/claims/{id}/deliver", claimId).header("X-Actor-Id", volunteer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.DELIVERED.name()));

        assertStockInvariants(cpId, ITEM_TYPE, 0, 0, 10, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 10, 0, 0, 0, "FULFILLED");
    }

    // 2. Out of stock -> 409 OUT_OF_STOCK
    @Test
    void claim_whenOutOfStock_returns409OutOfStock() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 3, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        createClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 5, reqVersion)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OUT_OF_STOCK"));
    }

    // 3. Closed need -> 409 NEED_CLOSED
    @Test
    void claim_whenNeedClosed_returns409NeedClosed() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 5);

        // Fulfill the need completely so status flips to FULFILLED
        JsonNode claim = createClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 5, reqVersion)
                .andExpect(status().isCreated())
                .andReturnJson();
        String claimId = claim.get("claimId").asText();
        mvc.perform(post("/claims/{id}/pickup", claimId).header("X-Actor-Id", "vol-1")).andExpect(status().isOk());
        mvc.perform(post("/claims/{id}/deliver", claimId).header("X-Actor-Id", "vol-1")).andExpect(status().isOk());

        // Attempting another claim against the closed need
        createClaim("vol-2", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 1, reqVersion)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NEED_CLOSED"));
    }

    // 4. Claim twice with the same Idempotency-Key -> 200 with same claimId, no double deduction
    @Test
    void claim_twiceWithSameKey_returns200AndSameClaimId() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);
        UUID idemKey = UUID.randomUUID();

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        JsonNode first = createClaim("vol-1", idemKey, cpId, ITEM_TYPE, shelterId, 4, reqVersion)
                .andExpect(status().isCreated())
                .andReturnJson();

        JsonNode second = createClaim("vol-1", idemKey, cpId, ITEM_TYPE, shelterId, 4, reqVersion)
                .andExpect(status().isOk())
                .andReturnJson();

        assertThat(second.get("claimId").asText()).isEqualTo(first.get("claimId").asText());
        assertStockInvariants(cpId, ITEM_TYPE, 6, 4, 0, 10);
    }

    // 5. Retry after restock succeeds with the same Idempotency-Key (failed tx does not consume key)
    @Test
    void claim_retryWithSameKeyAfterRestock_succeeds() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);
        UUID idemKey = UUID.randomUUID();

        donate(cpId, ITEM_TYPE, 2, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 5);

        // First attempt fails -> tx rolls back, idempotency key not written
        createClaim("vol-1", idemKey, cpId, ITEM_TYPE, shelterId, 5, reqVersion)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OUT_OF_STOCK"));

        // Restock +3 (total 5)
        donate(cpId, ITEM_TYPE, 3, "coord-1");

        // Retry with the exact same key now succeeds with 201
        createClaim("vol-1", idemKey, cpId, ITEM_TYPE, shelterId, 5, reqVersion)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.quantity").value(5));
    }

    // 6. Pickup after expiry -> 409 CLAIM_EXPIRED
    @Test
    void pickup_afterExpiry_returns409ClaimExpired() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        JsonNode claim = createClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 2, reqVersion)
                .andExpect(status().isCreated())
                .andReturnJson();
        String claimId = claim.get("claimId").asText();

        // Backdate expiresAt in DynamoDB by 5 minutes
        long pastEpoch = Instant.now().minusSeconds(300).getEpochSecond();
        dynamoDbClient.updateItem(UpdateItemRequest.builder()
                .tableName(tableNames.claims())
                .key(Map.of("claimId", AttributeValue.fromS(claimId)))
                .updateExpression("SET expiresAt = :past")
                .expressionAttributeValues(Map.of(":past", AttributeValue.fromN(Long.toString(pastEpoch))))
                .build());

        mvc.perform(post("/claims/{id}/pickup", claimId).header("X-Actor-Id", "vol-1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLAIM_EXPIRED"));
    }

    // 7. Deliver from CLAIMED -> 409 INVALID_TRANSITION
    @Test
    void deliver_fromClaimed_returns409InvalidTransition() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        JsonNode claim = createClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 2, reqVersion)
                .andExpect(status().isCreated())
                .andReturnJson();

        mvc.perform(post("/claims/{id}/deliver", claim.get("claimId").asText()).header("X-Actor-Id", "vol-1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
    }

    // 8. Cancel after pickup -> rejected with 409 INVALID_TRANSITION
    @Test
    void cancel_afterPickup_returns409InvalidTransition() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        JsonNode claim = createClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 2, reqVersion)
                .andExpect(status().isCreated())
                .andReturnJson();
        String claimId = claim.get("claimId").asText();

        mvc.perform(post("/claims/{id}/pickup", claimId).header("X-Actor-Id", "vol-1"))
                .andExpect(status().isOk());

        mvc.perform(post("/claims/{id}/cancel", claimId).header("X-Actor-Id", "vol-1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
    }

    // 9. Another user's claim -> 403 FORBIDDEN
    @Test
    void transition_byAnotherUser_returns403Forbidden() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        JsonNode claim = createClaim("vol-owner", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 2, reqVersion)
                .andExpect(status().isCreated())
                .andReturnJson();
        String claimId = claim.get("claimId").asText();

        mvc.perform(post("/claims/{id}/pickup", claimId).header("X-Actor-Id", "vol-intruder"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mvc.perform(post("/claims/{id}/cancel", claimId).header("X-Actor-Id", "vol-intruder"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    // --- Helpers ---

    private void donate(String cpId, String itemType, int qty, String actorId) throws Exception {
        String body = mapper.writeValueAsString(Map.of("itemType", itemType, "qty", qty));
        mvc.perform(post("/collection-points/{cpId}/donations", cpId)
                        .header("X-Actor-Id", actorId)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());
    }

    private long upsertNeed(String shelterId, String itemType, int needed) throws Exception {
        String body = mapper.writeValueAsString(Map.of(
                "itemType", itemType,
                "needed", needed));
        MvcResult res = mvc.perform(put("/shelters/{shelterId}/requests", shelterId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return mapper.readTree(res.getResponse().getContentAsString()).get("version").asLong();
    }

    private ClaimResultActions createClaim(
            String actorId, UUID idemKey, String cpId, String itemType,
            String shelterId, int qty, long reqVersion) throws Exception {
        String body = mapper.writeValueAsString(Map.of(
                "cpId", cpId,
                "itemType", itemType,
                "shelterId", shelterId,
                "quantity", qty,
                "requestVersion", reqVersion));
        var actions = mvc.perform(post("/claims")
                .header("X-Actor-Id", actorId)
                .header("Idempotency-Key", idemKey.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
        return new ClaimResultActions(actions, mapper);
    }

    private void assertStockInvariants(
            String cpId, String itemType, int available, int reserved, int delivered, int totalDonated) {
        Stock s = stockRepository.findByKey(cpId, itemType).orElseThrow();
        assertThat(s.getAvailable()).isEqualTo(available);
        assertThat(s.getReserved()).isEqualTo(reserved);
        assertThat(s.getDelivered()).isEqualTo(delivered);
        assertThat(s.getTotalDonated()).isEqualTo(totalDonated);
        assertThat(s.getAvailable() + s.getReserved() + s.getDelivered()).isEqualTo(s.getTotalDonated());
    }

    private void assertNeedInvariants(
            String shelterId, String itemType, int needed, int fulfilled,
            int inTransit, int remainingNeed, int unfulfilled, String status) {
        ShelterRequest r = shelterRequestRepository.findByKey(shelterId, itemType).orElseThrow();
        assertThat(r.getNeeded()).isEqualTo(needed);
        assertThat(r.getFulfilled()).isEqualTo(fulfilled);
        assertThat(r.getInTransit()).isEqualTo(inTransit);
        assertThat(r.getRemainingNeed()).isEqualTo(remainingNeed);
        assertThat(r.getUnfulfilled()).isEqualTo(unfulfilled);
        assertThat(r.getStatus().name()).isEqualTo(status);
        assertThat(r.getFulfilled() + r.getInTransit() + r.getRemainingNeed()).isEqualTo(r.getNeeded());
        assertThat(r.getUnfulfilled()).isEqualTo(r.getNeeded() - r.getFulfilled());
    }

    private record ClaimResultActions(org.springframework.test.web.servlet.ResultActions actions, ObjectMapper mapper) {
        ClaimResultActions andExpect(org.springframework.test.web.servlet.ResultMatcher matcher) throws Exception {
            actions.andExpect(matcher);
            return this;
        }
        JsonNode andReturnJson() throws Exception {
            return mapper.readTree(actions.andReturn().getResponse().getContentAsString());
        }
    }
}