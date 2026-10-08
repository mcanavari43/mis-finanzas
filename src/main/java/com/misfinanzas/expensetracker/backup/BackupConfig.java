package com.misfinanzas.expensetracker.backup;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.nio.file.Path;
import java.time.Clock;

/**
 * Nightly H2 backups for the interim personal instance. Off unless
 * {@code app.backup.enabled=true}, which only deploy/prod/compose.yml sets
 * (never the demo or the tests).
 */
@Configuration
@ConditionalOnProperty(name = "app.backup.enabled", havingValue = "true")
@EnableScheduling
public class BackupConfig {

    @Bean
    public H2BackupJob h2BackupJob(JdbcTemplate jdbcTemplate,
                                   Clock clock,
                                   @Value("${app.backup.dir:/data/backups}") Path directory,
                                   @Value("${app.backup.keep:14}") int keep) {
        return new H2BackupJob(jdbcTemplate, directory, new BackupRotation(keep), clock);
    }
}
