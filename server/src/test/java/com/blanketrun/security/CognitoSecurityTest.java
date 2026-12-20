package com.blanketrun.security;

import com.blanketrun.controller.*;
import com.blanketrun.dto.*;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ItemType;
import com.blanketrun.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {
        HealthController.class,
        DashboardController.class,
        DonationController.class,
        ClaimController.class,
        ShelterController.class,
        VolunteerDonationRequestController.class,
        OptimizerController.class,
        AdminOpsController.class
})
@Import(SecurityConfig.class)
class CognitoSecurityTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private JwtDecoder jwtDecoder;

    @MockBean
    private DashboardService dashboardService;

    @MockBean
    private StockService stockService;

    @MockBean
    private ClaimService claimService;

    @MockBean
    private ShelterService shelterService;

    @MockBean
    private VolunteerDonationRequestService volunteerDonationRequestService;

    @MockBean
    private ClusterService clusterService;

    @MockBean
    private OptimizationService optimizationService;

    @MockBean
    private WorkflowService workflowService;

    @MockBean
    private WorkflowExtrasService workflowExtrasService;

    private static Jwt tokenWithRole(String sub, String group, String shelterId) {
        return Jwt.withTokenValue("mock-jwt")
                .header("alg", "RS256")
                .subject(sub)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .claim("token_use", "access")
                .claim("client_id", "1v5fcj2r8t1k053ivf8504mtae")
                .claim("cognito:groups", List.of(group))
                .claim("custom:shelterId", shelterId == null ? "" : shelterId)
                .build();
    }

    @Test
    void rejectsMissingTokenOnProtectedEndpointsAndPermitsHealth() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk());
        mvc.perform(get("/dashboard")).andExpect(status().isUnauthorized());
        mvc.perform(get("/claims/mine")).andExpect(status().isUnauthorized());
        mvc.perform(post("/donations/don-1/confirm")).andExpect(status().isUnauthorized());
    }

    @Test
    void enforcesRoleBoundariesAndRejectsForgedHeaders() throws Exception {
        mvc.perform(post("/donations/don-1/confirm")
                        .with(jwt().jwt(tokenWithRole("donor-1", "DONOR", null))
                                .authorities(() -> "ROLE_DONOR"))
                        .header("X-Actor-Role", "INVENTORY_MANAGER"))
                .andExpect(status().isForbidden());

        mvc.perform(post("/claims/claim-1/approve")
                        .with(jwt().jwt(tokenWithRole("vol-1", "VOLUNTEER", null))
                                .authorities(() -> "ROLE_VOLUNTEER"))
                        .header("X-Actor-Role", "INVENTORY_MANAGER"))
                .andExpect(status().isForbidden());

        when(dashboardService.getSummary()).thenReturn(new DashboardResponse(10, 5, 2, 3, 4));
        mvc.perform(get("/dashboard")
                        .with(jwt().jwt(tokenWithRole("mgr-1", "INVENTORY_MANAGER", null))
                                .authorities(() -> "ROLE_INVENTORY_MANAGER")))
                .andExpect(status().isOk());

        // New Lambda endpoints must also enforce INVENTORY_MANAGER role
        mvc.perform(post("/optimizer/plan")
                        .with(jwt().jwt(tokenWithRole("vol-1", "VOLUNTEER", null))
                                .authorities(() -> "ROLE_VOLUNTEER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());

        mvc.perform(post("/shelters/sh-own/assign-cluster")
                        .with(jwt().jwt(tokenWithRole("sh-user", "SHELTER", "sh-own"))
                                .authorities(() -> "ROLE_SHELTER")))
                .andExpect(status().isForbidden());

        mvc.perform(post("/admin/sweeper/run")
                        .with(jwt().jwt(tokenWithRole("donor-1", "DONOR", null))
                                .authorities(() -> "ROLE_DONOR")))
                .andExpect(status().isForbidden());

        mvc.perform(post("/optimizer/plan")
                        .with(jwt().jwt(tokenWithRole("mgr-1", "INVENTORY_MANAGER", null))
                                .authorities(() -> "ROLE_INVENTORY_MANAGER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
    }

    @Test
    void isolatesShelterAccessToOwnShelterId() throws Exception {
        when(shelterService.getById("sh-own"))
                .thenReturn(new ShelterResponse("sh-own", "Own Shelter", 25.4, 81.8, "Addr", "9999999999", 4, null, null, List.of()));

        mvc.perform(get("/shelters/sh-own")
                        .with(jwt().jwt(tokenWithRole("sh-user", "SHELTER", "sh-own"))
                                .authorities(() -> "ROLE_SHELTER")))
                .andExpect(status().isOk());

        mvc.perform(get("/shelters/sh-other")
                        .with(jwt().jwt(tokenWithRole("sh-user", "SHELTER", "sh-own"))
                                .authorities(() -> "ROLE_SHELTER")))
                .andExpect(status().isForbidden());

        mvc.perform(put("/shelters/sh-other/requests")
                        .with(jwt().jwt(tokenWithRole("sh-user", "SHELTER", "sh-own"))
                                .authorities(() -> "ROLE_SHELTER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"itemType\":\"BLANKET\",\"needed\":10}"))
                .andExpect(status().isForbidden());
    }
}
