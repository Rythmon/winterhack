package com.blanketrun.controller;

import com.blanketrun.exception.BadRequestException;
import com.blanketrun.exception.GlobalExceptionHandler;
import com.blanketrun.security.SecurityConfig;
import com.blanketrun.service.OptimizationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = OptimizerController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
class OptimizerControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private OptimizationService optimizationService;

    @Test
    void managerCanInvokeOptimizerAndRateOverridesAreRejected() throws Exception {
        when(optimizationService.planDistributions(anyMap()))
                .thenReturn(MAPPER.readTree("{\"summary\":{\"totalBatches\":1},\"batches\":[]}"));
        when(optimizationService.planDistributions(argThat(m -> m != null && m.containsKey("smallRatePerKm"))))
                .thenThrow(new BadRequestException("FORBIDDEN_RATE_OVERRIDE", "Locked rates", Map.of("rejectedFields", new String[]{"smallRatePerKm"})));

        mvc.perform(post("/optimizer/plan")
                        .with(jwt().authorities(() -> "ROLE_INVENTORY_MANAGER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.totalBatches").value(1));

        mvc.perform(post("/optimizer/plan")
                        .with(jwt().authorities(() -> "ROLE_INVENTORY_MANAGER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"smallRatePerKm\": 1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_RATE_OVERRIDE"));

        mvc.perform(post("/optimizer/plan")
                        .with(jwt().authorities(() -> "ROLE_DONOR"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
    }
}
