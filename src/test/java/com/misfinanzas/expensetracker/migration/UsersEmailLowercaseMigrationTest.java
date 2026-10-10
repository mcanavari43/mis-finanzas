package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V7 makes email uniqueness case-insensitive at the database: existing rows are lower-cased
 * and a CHECK refuses any mixed-case address afterwards. Same assertions on PostgreSQL in
 * {@code PortableSchemaPostgresIT}.
 */
class UsersEmailLowercaseMigrationTest {

    private static final String INSERT = "INSERT INTO users (email, password_hash, role, enabled, created_at)"
            + " VALUES (?, 'x', 'USER', TRUE, NOW())";

    private static DriverManagerDataSource freshDatabase() {
        String url = "jdbc:h2:mem:emaillower-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        return new DriverManagerDataSource(url, "sa", "");
    }

    private static void migrate(DriverManagerDataSource dataSource, String target) {
        Flyway.configure().dataSource(dataSource).target(target).load().migrate();
    }

    @Test
    void existingMixedCaseEmailsAreLowerCased() {
        DriverManagerDataSource dataSource = freshDatabase();
        migrate(dataSource, "6");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update(INSERT, "Ana@Example.COM");
        jdbc.update(INSERT, "ben@example.com");

        migrate(dataSource, "7");

        assertThat(jdbc.queryForList("SELECT email FROM users ORDER BY id", String.class))
                .containsExactly("ana@example.com", "ben@example.com");
    }

    @Test
    void addressesThatDifferOnlyByCaseAbortTheMigrationOnTheUniqueKey() {
        DriverManagerDataSource dataSource = freshDatabase();
        migrate(dataSource, "6");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update(INSERT, "Ana@example.com");
        jdbc.update(INSERT, "ana@example.com");

        assertThatThrownBy(() -> migrate(dataSource, "7")).hasMessageContaining("uk_users_email");
    }

    @Test
    void aMixedCaseEmailIsRejectedAfterTheMigration() {
        DriverManagerDataSource dataSource = freshDatabase();
        migrate(dataSource, "7");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);

        assertThatThrownBy(() -> jdbc.update(INSERT, "Ana@example.com"))
                .hasMessageContaining("ck_users_email_lowercase");
        jdbc.update(INSERT, "ana@example.com");
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET email = 'ANA@example.com'"))
                .hasMessageContaining("ck_users_email_lowercase");
    }
}
