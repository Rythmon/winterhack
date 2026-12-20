package com.blanketrun.controller;

import com.blanketrun.dto.DonationResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.GlobalExceptionHandler;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.security.SecurityConfig;
import com.blanketrun.service.ClusterService;
import com.blanketrun.service.CollectionPointService;
import com.blanketrun.service.ShelterService;
import com.blanketrun.service.StockService;
import com.blanketrun.service.WorkflowService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {CollectionPointController.class, ShelterController.class})
@Import({GlobalExceptionHandler.class, SecurityConfig.class})
@WithMockUser(username = "coord-1", roles = {"INVENTORY_MANAGER", "DONOR", "SHELTER"})
class ApiValidationAndErrorShapeTest {

    private static final String VALID_IDEMPOTENCY_KEY = "550e8400-e29b-41d4-a716-446655440000";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CollectionPointService collectionPointService;

    @MockitoBean
    private StockService stockService;

    @MockitoBean
    private WorkflowService workflowService;

    @MockitoBean
    private ShelterService shelterService;

    @MockitoBean
    private ClusterService clusterService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void postDonation_qtyExceedsMax_returns400ValidationErrorShape() throws Exception {
        mockMvc.perform(post("/collection-points/cp-1/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", VALID_IDEMPOTENCY_KEY)
                        .content("""
                                {"itemType":"BLANKET","qty":10001}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value("Invalid request payload"))
                .andExpect(jsonPath("$.details.qty").isNotEmpty());

        verifyNoInteractions(stockService);
    }

    @Test
    void postDonation_qtyZeroAndMissingItemType_returnsFieldErrorsInDetails() throws Exception {
        mockMvc.perform(post("/collection-points/cp-1/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", VALID_IDEMPOTENCY_KEY)
                        .content("""
                                {"qty":0}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.itemType").isNotEmpty())
                .andExpect(jsonPath("$.details.qty").isNotEmpty());

        verifyNoInteractions(stockService);
    }

    @Test
    void postDonation_noteTooLong_returns400ValidationError() throws Exception {
        String longNote = "a".repeat(201);

        mockMvc.perform(post("/collection-points/cp-1/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", VALID_IDEMPOTENCY_KEY)
                        .content("""
                                {"itemType":"BLANKET","qty":5,"note":"%s"}
                                """.formatted(longNote)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.note").isNotEmpty());

        verifyNoInteractions(stockService);
    }

    @Test
    void postDonation_missingIdempotencyKey_returns400() throws Exception {
        mockMvc.perform(post("/collection-points/cp-1/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .content("""
                                {"itemType":"BLANKET","qty":5}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").isNotEmpty())
                .andExpect(jsonPath("$.message").isNotEmpty());

        verifyNoInteractions(stockService);
    }

    @Test
    void postDonation_invalidIdempotencyKey_returns400() throws Exception {
        mockMvc.perform(post("/collection-points/cp-1/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", "not-a-uuid")
                        .content("""
                                {"itemType":"BLANKET","qty":5}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").isNotEmpty())
                .andExpect(jsonPath("$.message").value(containsString("Idempotency-Key")));

        verifyNoInteractions(stockService);
    }

    @Test
    void postDonation_newDonation_returns201AndNormalizesIdempotencyKey() throws Exception {
        DonationResponse resp = new DonationResponse(
                "don-1", "cp-1", "BLANKET", 5, "SUBMITTED", "coord-1",
                null, null, null, "2026-12-20T00:00:00Z", null, null, null, null, false, null, null);
        when(stockService.addDonation(eq("cp-1"), any(), eq("coord-1"), eq(VALID_IDEMPOTENCY_KEY)))
                .thenReturn(new StockService.DonationResult(resp, false));

        mockMvc.perform(post("/collection-points/cp-1/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", VALID_IDEMPOTENCY_KEY.toUpperCase())
                        .content("""
                                {"itemType":"BLANKET","qty":5}
                                """))
                .andExpect(status().isCreated());
    }

    @Test
    void postDonation_replayedDonation_returns200() throws Exception {
        DonationResponse resp = new DonationResponse(
                "don-1", "cp-1", "BLANKET", 5, "SUBMITTED", "coord-1",
                null, null, null, "2026-12-20T00:00:00Z", null, null, null, null, false, null, null);
        when(stockService.addDonation(eq("cp-1"), any(), eq("coord-1"), eq(VALID_IDEMPOTENCY_KEY)))
                .thenReturn(new StockService.DonationResult(resp, true));

        mockMvc.perform(post("/collection-points/cp-1/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", VALID_IDEMPOTENCY_KEY)
                        .content("""
                                {"itemType":"BLANKET","qty":5}
                                """))
                .andExpect(status().isOk());
    }

    @Test
    void putShelterRequest_neededExceedsMax_returns400ValidationError() throws Exception {
        mockMvc.perform(put("/shelters/sh-1/requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"itemType":"BLANKET","needed":100001,"expectedVersion":1}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.needed").isNotEmpty());

        verifyNoInteractions(shelterService);
    }

    @Test
    void putShelterRequest_negativeNeeded_returns400ValidationError() throws Exception {
        mockMvc.perform(put("/shelters/sh-1/requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"itemType":"BLANKET","needed":-1,"expectedVersion":1}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.needed").isNotEmpty());

        verifyNoInteractions(shelterService);
    }

    @Test
    void postDonation_invalidItemTypeEnum_returns400ApiErrorShape() throws Exception {
        mockMvc.perform(post("/collection-points/cp-1/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", VALID_IDEMPOTENCY_KEY)
                        .content("""
                                {"itemType":"SOCKS","qty":5}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.details").isMap());

        verifyNoInteractions(stockService);
    }

    @Test
    void postDonation_notFoundException_returns404ApiErrorShape() throws Exception {
        when(stockService.addDonation(eq("cp-missing"), any(), eq("coord-1"), eq(VALID_IDEMPOTENCY_KEY)))
                .thenThrow(new NotFoundException("Collection point not found: cp-missing", Map.of("cpId", "cp-missing")));

        mockMvc.perform(post("/collection-points/cp-missing/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", VALID_IDEMPOTENCY_KEY)
                        .content("""
                                {"itemType":"BLANKET","qty":5}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Collection point not found: cp-missing"))
                .andExpect(jsonPath("$.details.cpId").value("cp-missing"));
    }

    @Test
    void postDonation_inactiveHubConflict_returns409ApiErrorShape() throws Exception {
        when(stockService.addDonation(eq("cp-3"), any(), eq("coord-1"), eq(VALID_IDEMPOTENCY_KEY)))
                .thenThrow(new ConflictException(
                        "COLLECTION_POINT_INACTIVE",
                        "Cannot record donation: collection point is inactive",
                        Map.of("cpId", "cp-3", "active", false)
                ));

        mockMvc.perform(post("/collection-points/cp-3/donations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Id", "coord-1")
                        .header("Idempotency-Key", VALID_IDEMPOTENCY_KEY)
                        .content("""
                                {"itemType":"BLANKET","qty":5}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COLLECTION_POINT_INACTIVE"))
                .andExpect(jsonPath("$.message").value("Cannot record donation: collection point is inactive"))
                .andExpect(jsonPath("$.details.cpId").value("cp-3"))
                .andExpect(jsonPath("$.details.active").value(false));
    }

    @Test
    void putShelterRequest_unexpectedIllegalState_returns500WithoutLeakingInternalMessage() throws Exception {
        when(shelterService.upsertRequest(eq("sh-1"), any()))
                .thenThrow(new IllegalStateException("Shelter request (sh-1, BLANKET) is missing required counter attribute(s): needed"));

        mockMvc.perform(put("/shelters/sh-1/requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"itemType":"BLANKET","needed":10,"expectedVersion":1}
                                """))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred."))
                .andExpect(jsonPath("$.message", not(containsString("missing required counter"))))
                .andExpect(jsonPath("$.details").isMap());
    }
}