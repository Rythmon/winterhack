package com.blanketrun.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables Spring scheduled background workers (used later for 30-minute claim expiry).
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(
        name = "aws.dynamodb.expiry.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class SchedulingConfig {
}
