package com.misfinanzas.expensetracker.demo;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Scheduling exists only for the demo's nightly reset, so it is enabled only under that profile. */
@Configuration
@Profile("demo")
@EnableScheduling
public class DemoSchedulingConfig {
}
