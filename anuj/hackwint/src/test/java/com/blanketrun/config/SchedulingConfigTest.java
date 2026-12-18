package com.blanketrun.config;

import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;
import com.blanketrun.service.ClaimExpiryScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies that {@link SchedulingConfig} enables Spring scheduling by default in production,
 * disables automatic scheduling when {@code aws.dynamodb.expiry.enabled=false}, and keeps
 * {@link ClaimExpiryScheduler} injectable for explicit test invocations.
 */
class SchedulingConfigTest {

    private ApplicationContextRunner baseContextRunner() {
        ClaimRepository claimRepository = mock(ClaimRepository.class);
        when(claimRepository.findExpiredClaimsPage(anyString(), anyLong(), isNull(), anyInt()))
                .thenReturn(Page.builder(com.blanketrun.model.Claim.class).items(Collections.emptyList()).build());

        return new ApplicationContextRunner()
                .withUserConfiguration(SchedulingConfig.class, ClaimExpiryScheduler.class)
                .withBean(DynamoDbProperties.class, DynamoDbProperties::new)
                .withBean(DynamoDbClient.class, () -> mock(DynamoDbClient.class))
                .withBean(ClaimRepository.class, () -> claimRepository)
                .withBean(ShelterRequestRepository.class, () -> mock(ShelterRequestRepository.class))
                .withBean(StockLedgerRepository.class, () -> mock(StockLedgerRepository.class));
    }

    @Test
    void schedulingIsEnabledByDefaultInProduction() {
        baseContextRunner().run(context -> {
            assertTrue(context.containsBean("schedulingConfig"));
            assertFalse(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class).isEmpty(),
                    "@EnableScheduling must be active when aws.dynamodb.expiry.enabled is not set");
            assertNotNull(context.getBean(ClaimExpiryScheduler.class));
        });
    }

    @Test
    void schedulingIsDisabledWhenPropertyIsFalseButSchedulerBeanRemainsUsable() {
        baseContextRunner()
                .withPropertyValues("aws.dynamodb.expiry.enabled=false")
                .run(context -> {
                    assertFalse(context.containsBean("schedulingConfig"),
                            "SchedulingConfig must not load when aws.dynamodb.expiry.enabled=false");
                    assertTrue(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class).isEmpty(),
                            "@EnableScheduling must be disabled when aws.dynamodb.expiry.enabled=false");

                    ClaimExpiryScheduler scheduler = context.getBean(ClaimExpiryScheduler.class);
                    assertNotNull(scheduler, "ClaimExpiryScheduler bean must remain injectable");
                    assertEquals(0, scheduler.expireStaleClaims(1_800_000_000L));
                });
    }
}
