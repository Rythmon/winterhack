package com.blanketrun;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
    @MockitoBean JwtDecoder jwtDecoder;

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor jwtFor(String actorId, String role) {
        return SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(Jwt.withTokenValue("test-jwt")
                        .header("alg", "RS256")
                        .subject(actorId)
                        .issuedAt(Instant.now())
                        .expiresAt(Instant.now().plusSeconds(300))
                        .claim("token_use", "access")
                        .claim("client_id", "1v5fcj2r8t1k053ivf8504mtae")
                        .claim("cognito:groups", List.of(role))
                        .build())
                .authorities(() -> "ROLE_" + role);
    }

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

    // 1. Happy path: donate -> match -> request -> approve -> pickup -> deliver (invariants checked at every step)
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

        // Request 10 -> REQUESTED (stock and need not yet reserved)
        JsonNode requested = createClaim(volunteer, UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 10, reqVersion)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value(ClaimStatus.REQUESTED.name()))
                .andReturnJson();
        String claimId = requested.get("claimId").asText();

        assertStockInvariants(cpId, ITEM_TYPE, 10, 0, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 0, 10, 10, "OPEN");

        // Approve -> CLAIMED (reserves stock and shelter need, resets expiresAt)
        long originalExpiresAt = requested.get("expiresAt").asLong();
        JsonNode claimed = approveClaim(claimId, "coord-1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.CLAIMED.name()))
                .andReturnJson();
        assertThat(claimed.get("expiresAt").asLong())
                .isGreaterThanOrEqualTo(originalExpiresAt)
                .isLessThanOrEqualTo(Instant.now().plus(Duration.ofMinutes(30)).getEpochSecond() + 5);

        assertStockInvariants(cpId, ITEM_TYPE, 0, 10, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 10, 0, 10, "OPEN");

        // Verify GET /claims/mine returns the claim
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(200))
                .untilAsserted(() ->
                        mvc.perform(get("/claims/mine").with(jwtFor(volunteer, "VOLUNTEER")))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$[?(@.claimId == '" + claimId + "')]").exists())
                );

        // Pickup
        mvc.perform(post("/claims/{id}/pickup", claimId).with(jwtFor(volunteer, "VOLUNTEER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.PICKED_UP.name()));

        assertStockInvariants(cpId, ITEM_TYPE, 0, 10, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 10, 0, 10, "OPEN");

        // Deliver -> flips ShelterRequest to FULFILLED
        mvc.perform(post("/claims/{id}/deliver", claimId).with(jwtFor(volunteer, "VOLUNTEER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.DELIVERED.name()));

        assertStockInvariants(cpId, ITEM_TYPE, 0, 0, 10, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 10, 0, 0, 0, "FULFILLED");

        mvc.perform(get("/claims/{id}", claimId).with(jwtFor(volunteer, "VOLUNTEER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.claimId").value(claimId))
                .andExpect(jsonPath("$.status").value(ClaimStatus.DELIVERED.name()));

        mvc.perform(get("/claims/{id}", UUID.randomUUID()).with(jwtFor(volunteer, "VOLUNTEER")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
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
        String claimId = createAndApproveClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 5, reqVersion);
        mvc.perform(post("/claims/{id}/pickup", claimId).with(jwtFor("vol-1", "VOLUNTEER"))).andExpect(status().isOk());
        mvc.perform(post("/claims/{id}/deliver", claimId).with(jwtFor("vol-1", "VOLUNTEER"))).andExpect(status().isOk());

        // Attempting another claim against the closed need
        createClaim("vol-2", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 1, reqVersion)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NEED_CLOSED"));
    }

    // 4. Claim twice with the same Idempotency-Key -> 200 with same claimId, no double reservation after approve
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
        approveClaim(first.get("claimId").asText(), "coord-1").andExpect(status().isOk());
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

        String claimId = createAndApproveClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 2, reqVersion);

        // Backdate expiresAt in DynamoDB by 5 minutes
        long pastEpoch = Instant.now().minusSeconds(300).getEpochSecond();
        dynamoDbClient.updateItem(UpdateItemRequest.builder()
                .tableName(tableNames.claims())
                .key(Map.of("claimId", AttributeValue.fromS(claimId)))
                .updateExpression("SET expiresAt = :past")
                .expressionAttributeValues(Map.of(":past", AttributeValue.fromN(Long.toString(pastEpoch))))
                .build());

        mvc.perform(post("/claims/{id}/pickup", claimId).with(jwtFor("vol-1", "VOLUNTEER")))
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

        String claimId = createAndApproveClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 2, reqVersion);

        mvc.perform(post("/claims/{id}/deliver", claimId).with(jwtFor("vol-1", "VOLUNTEER")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
    }

    // 8. Cancel after pickup -> 200 CANCELLED (returned to hub), releases stock & need; cancel after deliver -> 409
    @Test
    void cancel_afterPickup_releasesStockAndNeed_andCancelAfterDeliverRejected() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        // Pickup then cancel -> 200, stock and need restored
        String claimId1 = createAndApproveClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 4, reqVersion);

        mvc.perform(post("/claims/{id}/pickup", claimId1).with(jwtFor("vol-1", "VOLUNTEER")))
                .andExpect(status().isOk());

        mvc.perform(post("/claims/{id}/cancel", claimId1).with(jwtFor("vol-1", "VOLUNTEER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.CANCELLED.name()));

        assertStockInvariants(cpId, ITEM_TYPE, 10, 0, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 0, 10, 10, "OPEN");

        // Pickup + deliver then cancel -> 409 INVALID_TRANSITION
        String claimId2 = createAndApproveClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 2, reqVersion);

        mvc.perform(post("/claims/{id}/pickup", claimId2).with(jwtFor("vol-1", "VOLUNTEER")))
                .andExpect(status().isOk());
        mvc.perform(post("/claims/{id}/deliver", claimId2).with(jwtFor("vol-1", "VOLUNTEER")))
                .andExpect(status().isOk());

        mvc.perform(post("/claims/{id}/cancel", claimId2).with(jwtFor("vol-1", "VOLUNTEER")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
    }

    // 8b. Cancel REQUESTED claim does not release stock; decline REQUESTED claim leaves stock untouched
    @Test
    void cancelAndDecline_requestedClaim_doNotReleaseStock() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        JsonNode req1 = createClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 4, reqVersion)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value(ClaimStatus.REQUESTED.name()))
                .andReturnJson();
        String claimId1 = req1.get("claimId").asText();

        mvc.perform(post("/claims/{id}/cancel", claimId1).with(jwtFor("vol-1", "VOLUNTEER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.CANCELLED.name()));

        assertStockInvariants(cpId, ITEM_TYPE, 10, 0, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 0, 10, 10, "OPEN");

        JsonNode req2 = createClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 3, reqVersion)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value(ClaimStatus.REQUESTED.name()))
                .andReturnJson();
        String claimId2 = req2.get("claimId").asText();

        mvc.perform(post("/claims/{id}/decline", claimId2).with(jwtFor("coord-1", "INVENTORY_MANAGER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.DECLINED.name()));

        assertStockInvariants(cpId, ITEM_TYPE, 10, 0, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 0, 10, 10, "OPEN");
    }

    // 9. Another user's claim -> 403 FORBIDDEN
    @Test
    void transition_byAnotherUser_returns403Forbidden() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        String claimId = createAndApproveClaim("vol-owner", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 2, reqVersion);

        mvc.perform(post("/claims/{id}/pickup", claimId).with(jwtFor("vol-intruder", "VOLUNTEER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mvc.perform(post("/claims/{id}/cancel", claimId).with(jwtFor("vol-intruder", "VOLUNTEER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    // 10. Two sequential claims on one request using the same requestVersion both succeed
    @Test
    void claim_twoSequentialClaimsWithSameRequestVersion_bothSucceed() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 10);

        createAndApproveClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 4, reqVersion);
        createAndApproveClaim("vol-2", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 3, reqVersion);

        assertStockInvariants(cpId, ITEM_TYPE, 3, 7, 0, 10);
        assertNeedInvariants(shelterId, ITEM_TYPE, 10, 0, 7, 3, 10, "OPEN");

        // ShelterRequest version must still be unchanged
        ShelterRequest req = shelterRequestRepository.findByKey(shelterId, ITEM_TYPE).orElseThrow();
        assertThat(req.getVersion()).isEqualTo(reqVersion);
    }

    @Test
    void createClaim_withInvalidInput_returns400() throws Exception {
        // Unknown ItemType -> 400 INVALID_REQUEST_BODY (not 409 OUT_OF_STOCK)
        String badEnum = mapper.writeValueAsString(Map.of(
                "cpId", "cp-1",
                "itemType", "FOO",
                "shelterId", "sh-1",
                "quantity", 1));
        mvc.perform(post("/claims")
                        .with(jwtFor("vol-1", "VOLUNTEER"))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badEnum))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"));

        // Constraint violation -> 400 VALIDATION_ERROR with field details
        String badQty = mapper.writeValueAsString(Map.of(
                "cpId", "",
                "itemType", "BLANKET",
                "shelterId", "sh-1",
                "quantity", 0));
        mvc.perform(post("/claims")
                        .with(jwtFor("vol-1", "VOLUNTEER"))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badQty))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.cpId").exists())
                .andExpect(jsonPath("$.details.quantity").exists());
    }

    @Test
    void claims_withoutAuthToken_returns401() throws Exception {
        mvc.perform(get("/claims/mine"))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/claims/mine").header("X-Actor-Id", "vol-1"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void missingOrInvalidIdempotencyKey_returnsConsistentCodesOnClaimsAndDonations() throws Exception {
        String claimBody = mapper.writeValueAsString(Map.of(
                "cpId", "cp-1", "itemType", "BLANKET", "shelterId", "sh-1", "quantity", 1));
        String donationBody = mapper.writeValueAsString(Map.of(
                "itemType", "BLANKET", "qty", 1));

        // Missing -> IDEMPOTENCY_KEY_REQUIRED
        mvc.perform(post("/claims").with(jwtFor("vol-1", "VOLUNTEER"))
                        .contentType(MediaType.APPLICATION_JSON).content(claimBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));

        mvc.perform(post("/collection-points/cp-1/donations").with(jwtFor("coord-1", "INVENTORY_MANAGER"))
                        .contentType(MediaType.APPLICATION_JSON).content(donationBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));

        // Non-UUID -> INVALID_IDEMPOTENCY_KEY
        mvc.perform(post("/claims").with(jwtFor("vol-1", "VOLUNTEER")).header("Idempotency-Key", "not-a-uuid")
                        .contentType(MediaType.APPLICATION_JSON).content(claimBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IDEMPOTENCY_KEY"));

        mvc.perform(post("/collection-points/cp-1/donations").with(jwtFor("coord-1", "INVENTORY_MANAGER")).header("Idempotency-Key", "not-a-uuid")
                        .contentType(MediaType.APPLICATION_JSON).content(donationBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IDEMPOTENCY_KEY"));
    }

    @Test
    void claim_whenExceedsRemainingNeed_returns409InsufficientNeed() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        donate(cpId, ITEM_TYPE, 10, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 3);

        createClaim("vol-1", UUID.randomUUID(), cpId, ITEM_TYPE, shelterId, 5, reqVersion)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_NEED"))
                .andExpect(jsonPath("$.details.remainingNeed").value(3))
                .andExpect(jsonPath("$.details.requestedQuantity").value(5));
    }

    // --- Helpers ---

    private void donate(String cpId, String itemType, int qty, String actorId) throws Exception {
        String submitBody = mvc.perform(post("/collection-points/{cpId}/donations", cpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .with(jwtFor(actorId, "INVENTORY_MANAGER"))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .content(mapper.writeValueAsString(Map.of(
                                "itemType", itemType,
                                "qty", qty))))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String donationId = mapper.readTree(submitBody).get("donationId").asText();

        mvc.perform(post("/donations/{donationId}/confirm", donationId)
                        .with(jwtFor(actorId, "INVENTORY_MANAGER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
    }

    private long upsertNeed(String shelterId, String itemType, int needed) throws Exception {
        String body = mapper.writeValueAsString(Map.of(
                "itemType", itemType,
                "needed", needed));
        MvcResult res = mvc.perform(put("/shelters/{shelterId}/requests", shelterId)
                        .with(jwtFor("coord-1", "INVENTORY_MANAGER"))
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
                .with(jwtFor(actorId, "VOLUNTEER"))
                .header("Idempotency-Key", idemKey.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
        return new ClaimResultActions(actions, mapper);
    }

    private ClaimResultActions approveClaim(String claimId, String coordinatorId) throws Exception {
        var actions = mvc.perform(post("/claims/{id}/approve", claimId)
                .with(jwtFor(coordinatorId, "INVENTORY_MANAGER")));
        return new ClaimResultActions(actions, mapper);
    }

    private String createAndApproveClaim(
            String volunteerId, UUID idemKey, String cpId, String itemType,
            String shelterId, int qty, long reqVersion) throws Exception {
        JsonNode created = createClaim(volunteerId, idemKey, cpId, itemType, shelterId, qty, reqVersion)
                .andExpect(status().isCreated())
                .andReturnJson();
        String claimId = created.get("claimId").asText();
        approveClaim(claimId, "coord-1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(ClaimStatus.CLAIMED.name()));
        return claimId;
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