package com.blanketrun;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockRepository;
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

import java.time.Instant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ClaimConcurrencyIntegrationTest {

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

    @Test
    void twentyParallelClaimsOnFiveUnits_exactlyFiveSucceedAndInvariantsHold() throws Exception {
        String cpId = "cp-" + UUID.randomUUID();
        String shelterId = "shelter-" + UUID.randomUUID();
        seedFixtures(cpId, shelterId);

        // Seed 5 units of stock and a shelter need of 20
        donate(cpId, ITEM_TYPE, 5, "coord-1");
        long reqVersion = upsertNeed(shelterId, ITEM_TYPE, 20);

        int threads = 20;
        List<String> claimIds = new ArrayList<>(threads);
        for (int i = 0; i < threads; i++) {
            final String volunteerId = "vol-" + i;
            String body = mapper.writeValueAsString(Map.of(
                    "cpId", cpId,
                    "itemType", ITEM_TYPE,
                    "shelterId", shelterId,
                    "quantity", 1,
                    "requestVersion", reqVersion));

            MvcResult createRes = mvc.perform(post("/claims")
                            .with(jwtFor(volunteerId, "VOLUNTEER"))
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isCreated())
                    .andReturn();

            claimIds.add(mapper.readTree(createRes.getResponse().getContentAsString()).get("claimId").asText());
        }

        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        List<Future<ClaimOutcome>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final String claimId = claimIds.get(i);
            final String coordinatorId = "coord-" + (i % 3);
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();

                MvcResult res = mvc.perform(post("/claims/{claimId}/approve", claimId)
                                .with(jwtFor(coordinatorId, "INVENTORY_MANAGER")))
                        .andReturn();

                int statusCode = res.getResponse().getStatus();
                String code = statusCode == 200
                        ? "APPROVED"
                        : mapper.readTree(res.getResponse().getContentAsString()).path("code").asText();
                return new ClaimOutcome(statusCode, code);
            }));
        }

        ready.await();
        start.countDown();

        List<ClaimOutcome> outcomes = new ArrayList<>();
        for (Future<ClaimOutcome> f : futures) {
            outcomes.add(f.get());
        }
        pool.shutdown();

        long succeeded = outcomes.stream().filter(o -> o.status() == 200).count();
        long outOfStock = outcomes.stream()
                .filter(o -> o.status() == 409 && "OUT_OF_STOCK".equals(o.code()))
                .count();
        long txConflicts = outcomes.stream()
                .filter(o -> o.status() != 200 && !(o.status() == 409 && "OUT_OF_STOCK".equals(o.code())))
                .count();

        // Exactly 5 succeed; zero overselling; no unexpected errors
        assertThat(succeeded).isEqualTo(5);
        assertThat(outOfStock + txConflicts).isEqualTo(15);
        assertThat(txConflicts)
                .as("Unexpected non-OUT_OF_STOCK failures: %s", outcomes)
                .isZero();

        // Stock invariants: 0 available, 5 reserved, 0 delivered, 5 totalDonated
        Stock stock = stockRepository.findByKey(cpId, ITEM_TYPE).orElseThrow();
        assertThat(stock.getAvailable()).isEqualTo(0);
        assertThat(stock.getReserved()).isEqualTo(5);
        assertThat(stock.getDelivered()).isEqualTo(0);
        assertThat(stock.getTotalDonated()).isEqualTo(5);

        // ShelterRequest invariants: 5 inTransit, 15 remainingNeed, 20 unfulfilled, version unchanged
        ShelterRequest req = shelterRequestRepository.findByKey(shelterId, ITEM_TYPE).orElseThrow();
        assertThat(req.getInTransit()).isEqualTo(5);
        assertThat(req.getRemainingNeed()).isEqualTo(15);
        assertThat(req.getUnfulfilled()).isEqualTo(20);
        assertThat(req.getVersion()).isEqualTo(reqVersion);
    }

    private record ClaimOutcome(int status, String code) {}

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

    private void donate(String cpId, String itemType, int qty, String actorId) throws Exception {
        String body = mapper.writeValueAsString(Map.of("itemType", itemType, "qty", qty));
        MvcResult submitRes = mvc.perform(post("/collection-points/{cpId}/donations", cpId)
                        .with(jwtFor(actorId, "INVENTORY_MANAGER"))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        String donationId = mapper.readTree(submitRes.getResponse().getContentAsString())
                .get("donationId").asText();

        MvcResult confirmRes = mvc.perform(post("/donations/{donationId}/confirm", donationId)
                        .with(jwtFor(actorId, "INVENTORY_MANAGER")))
                .andExpect(status().isOk())
                .andReturn();

        assertThat(mapper.readTree(confirmRes.getResponse().getContentAsString())
                .get("status").asText()).isEqualTo("RECEIVED");
    }

    private long upsertNeed(String shelterId, String itemType, int needed) throws Exception {
        String body = mapper.writeValueAsString(Map.of("itemType", itemType, "needed", needed));
        MvcResult res = mvc.perform(put("/shelters/{shelterId}/requests", shelterId)
                        .with(jwtFor("coord-1", "INVENTORY_MANAGER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return mapper.readTree(res.getResponse().getContentAsString()).get("version").asLong();
    }
}