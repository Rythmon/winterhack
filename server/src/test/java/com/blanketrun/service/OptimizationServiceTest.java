package com.blanketrun.service;

import com.blanketrun.client.PythonLambdaInvoker;
import com.blanketrun.exception.BadRequestException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OptimizationServiceTest {

    @Mock
    private PythonLambdaInvoker lambdaInvoker;

    @Test
    void planDistributions_rejectsLockedRateOverrides() {
        OptimizationService service = new OptimizationService(lambdaInvoker);

        assertThatThrownBy(() -> service.planDistributions(Map.of(
                "smallRatePerKm", 5.0,
                "bigRatePerKm", 10.0)))
                .isInstanceOf(BadRequestException.class)
                .satisfies(ex -> {
                    BadRequestException bre = (BadRequestException) ex;
                    assertThat(bre.getCode()).isEqualTo("FORBIDDEN_RATE_OVERRIDE");
                    assertThat(bre.getDetails()).containsKey("rejectedFields");
                });

        verifyNoInteractions(lambdaInvoker);
    }

    @Test
    void planDistributions_forwardsOnlyAllowedTunableKeys() {
        OptimizationService service = new OptimizationService(lambdaInvoker);
        ObjectMapper mapper = new ObjectMapper();
        when(lambdaInvoker.invokeOptimizer(any())).thenReturn(mapper.createObjectNode().put("ok", true));

        service.planDistributions(Map.of(
                "minStopDispatchQty", 6,
                "applyUrgencyPolicyCaps", true,
                "unknownKey", "ignored"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(lambdaInvoker).invokeOptimizer(captor.capture());
        assertThat(captor.getValue())
                .containsEntry("minStopDispatchQty", 6)
                .containsEntry("applyUrgencyPolicyCaps", true)
                .doesNotContainKey("unknownKey");
    }
}
