package com.misfinanzas.expensetracker.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Migrates and bootstraps the first account. This is bootstrap only: it never
 * touches an existing account.
 *
 * <p>The tenant-ownership migration (V5) hands every existing financial row to
 * the first admin, so on a database still below V5 the migration is staged:
 * migrate to V4, create the owner, check the data can be owned, then migrate
 * fully. A database already at V5 or later (or a fresh one, which has no rows
 * to adopt) just migrates and then bootstraps into an empty users table.
 * Either way, a newly created admin gets the default categories once the schema is complete.
 */
public class OwnerBootstrapMigrationStrategy implements FlywayMigrationStrategy {

    /** The last migration before tenant ownership: the owner must exist by then. */
    static final String STAGING_TARGET = "4";

    private final UserBootstrap bootstrap;

    public OwnerBootstrapMigrationStrategy(UserBootstrap bootstrap) {
        this.bootstrap = bootstrap;
    }

    @Override
    public void migrate(Flyway flyway) {
        JdbcTemplate jdbc = new JdbcTemplate(flyway.getConfiguration().getDataSource());
        if (needsStaging(flyway)) {
            Flyway.configure().configuration(flyway.getConfiguration())
                    .target(MigrationVersion.fromVersion(STAGING_TARGET)).load().migrate();
            bootstrap.createInitialUsersIfEmpty(jdbc);
            bootstrap.prepareForTenantOwnership(jdbc);
            flyway.migrate();
        } else {
            flyway.migrate();
            bootstrap.createInitialUsersIfEmpty(jdbc);
        }
        bootstrap.seedDefaultCategoriesForNewAdmin(jdbc);
    }

    /** No history yet (fresh or legacy database) or still at V4 or below. */
    private static boolean needsStaging(Flyway flyway) {
        MigrationInfo current = flyway.info().current();
        return current == null || !current.getVersion().isNewerThan(STAGING_TARGET);
    }
}
