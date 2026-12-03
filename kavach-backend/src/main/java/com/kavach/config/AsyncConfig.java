package com.kavach.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/** Enables @Async (used for the startup backup so it does not delay application readiness). */
@Configuration
@EnableAsync
public class AsyncConfig {
}
