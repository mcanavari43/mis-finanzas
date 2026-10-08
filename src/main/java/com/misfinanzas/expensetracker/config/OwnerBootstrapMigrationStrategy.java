package com.misfinanzas.expensetracker.config;

import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Migrates, then bootstraps the first account. This is bootstrap only: it
 * never touches an existing account. The staged variant that must create the
 * owner before the tenant-ownership migration arrives with that migration.
 */
public class OwnerBootstrapMigrationStrategy implements FlywayMigrationStrategy {

    private final UserBootstrap bootstrap;

    public OwnerBootstrapMigrationStrategy(UserBootstrap bootstrap) {
        this.bootstrap = bootstrap;
    }

    @Override
    public void migrate(Flyway flyway) {
        flyway.migrate();
        bootstrap.createInitialUsersIfEmpty(new JdbcTemplate(flyway.getConfiguration().getDataSource()));
    }
}
