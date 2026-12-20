package com.blanketrun.controller;

import com.blanketrun.security.SecurityConfig;
import com.blanketrun.service.OptimizerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = OptimizerController.class)
@Import(SecurityConfig.class)
class OptimizerControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private JwtDecoder jwtDecoder;

    @MockBean
    private OptimizerService optimizerService;

    @Test
    void managerCanInvokeOptimizerAndRateOverridesAreRejected() throws Exception {
        when(optimizerService.invokeOptimizer(anyMap()))
                .thenReturn(Map.of("summary", Map.of("totalBatches", 1), "batches", List.of()));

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
                .andExpect(status().isBadRequest());

        mvc.perform(post("/optimizer/plan")
                        .with(jwt().authorities(() -> "ROLE_DONOR"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
    }
}
