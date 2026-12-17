package com.gnovoab.virtualsports.football.engine.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables scheduled runner beans. Individual runners are conditional on {@code
 * engine.scheduler.enabled} / {@code engine.relay.enabled} so background workers stay off unless
 * explicitly enabled.
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {}
