package com.blanketrun.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables Spring scheduled background workers (used later for 30-minute claim expiry).
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
