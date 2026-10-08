package com.misfinanzas.expensetracker.demo;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Restores the public demo every night ({@code demo.reset-cron}, default 04:00,
 * in {@code demo.reset-zone}, default Europe/Madrid): anything visitors added
 * is discarded and a fresh year of fictitious data ending today is seeded.
 */
@Component
@Profile("demo")
public class DemoResetJob {

    private final DemoDataSeeder seeder;

    public DemoResetJob(DemoDataSeeder seeder) {
        this.seeder = seeder;
    }

    @Scheduled(cron = "${demo.reset-cron:0 0 4 * * *}", zone = "${demo.reset-zone:Europe/Madrid}")
    public void resetDemoData() {
        seeder.reseed();
    }
}
