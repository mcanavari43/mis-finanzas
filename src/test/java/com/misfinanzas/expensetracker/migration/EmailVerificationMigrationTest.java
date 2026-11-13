package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V19 (email verification, issue #183) on H2 in PostgreSQL mode: accounts that exist before it are verified at
 * their creation time, new rows start unverified, and the verification token purpose must target an account.
 */
class EmailVerificationMigrationTest {

    private static final String INSERT_TOKEN = "INSERT INTO account_token (purpose, token_hash, user_id, created_by,"
            + " created_at, expires_at) VALUES (?, ?, ?, 1, NOW(), NOW())";

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void migrateToV18WithOneUser() {
        String url = "jdbc:h2:mem:emailverification-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        dataSource = new DriverManagerDataSource(url, "sa", "");
        Flyway.configure().dataSource(dataSource).target(MigrationVersion.fromVersion("18")).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('old@example.com', 'x', 'USER', TRUE, TIMESTAMP WITH TIME ZONE '2025-01-02 03:04:05+00')");
        Flyway.configure().dataSource(dataSource).load().migrate();
    }

    @Test
    void existingAccountsAreVerifiedAtTheirCreationTime() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email_verified_at = created_at",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void aNewRowStartsUnverified() {
        jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('new@example.com', 'x', 'USER', TRUE, NOW())");

        assertThat(jdbc.queryForObject("SELECT email_verified_at FROM users WHERE email = 'new@example.com'",
                Object.class)).isNull();
    }

    @Test
    void aVerificationTokenTargetsAnAccount() {
        jdbc.update(INSERT_TOKEN, "EMAIL_VERIFICATION", "h1", 1);
        jdbc.update(INSERT_TOKEN, "PASSWORD_RESET", "h2", 1);
        jdbc.update(INSERT_TOKEN, "INVITATION", "h3", null);

        assertThatThrownBy(() -> jdbc.update(INSERT_TOKEN, "EMAIL_VERIFICATION", "h4", null))
                .hasMessageContaining("ck_account_token_target");
        assertThatThrownBy(() -> jdbc.update(INSERT_TOKEN, "SIGNUP", "h5", 1))
                .hasMessageContaining("ck_account_token_purpose");
    }
}
