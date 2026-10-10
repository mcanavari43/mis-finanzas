package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V7 constraints probed with plain SQL on H2 in PostgreSQL mode. The same
 * assertions run on a real PostgreSQL in {@code PortableSchemaPostgresIT}.
 */
class AccountTokenMigrationTest {

    private static final String INSERT = "INSERT INTO account_token (purpose, token_hash, user_id, created_by,"
            + " created_at, expires_at) VALUES (?, ?, ?, 1, NOW(), NOW())";

    private JdbcTemplate jdbc;

    @BeforeEach
    void migrateToLatestWithTwoUsers() {
        String url = "jdbc:h2:mem:accounttoken-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        for (String email : new String[] {"a@example.com", "b@example.com"}) {
            jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                    + " VALUES (?, 'x', 'ADMIN', TRUE, NOW())", email);
        }
    }

    @Test
    void anInvitationHasNoTargetUserAndAResetHasOne() {
        jdbc.update(INSERT, "INVITATION", "h1", null);
        jdbc.update(INSERT, "PASSWORD_RESET", "h2", 2);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isEqualTo(2);
    }

    @Test
    void anUnknownPurposeIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update(INSERT, "SIGNUP", "h1", null))
                .hasMessageContaining("ck_account_token_purpose");
    }

    @Test
    void anInvitationWithATargetUserIsRejected() {
        assertThatThrownBy(() -> jdbc.update(INSERT, "INVITATION", "h1", 2))
                .hasMessageContaining("ck_account_token_target");
    }

    @Test
    void aResetWithoutATargetUserIsRejected() {
        assertThatThrownBy(() -> jdbc.update(INSERT, "PASSWORD_RESET", "h1", null))
                .hasMessageContaining("ck_account_token_target");
    }

    @Test
    void aTokenHashIsUnique() {
        jdbc.update(INSERT, "INVITATION", "same", null);

        assertThatThrownBy(() -> jdbc.update(INSERT, "INVITATION", "same", null))
                .hasMessageContaining("uk_account_token_hash");
    }

    @Test
    void theTargetAndTheCreatorMustBeExistingUsers() {
        assertThatThrownBy(() -> jdbc.update(INSERT, "PASSWORD_RESET", "h1", 999))
                .hasMessageContaining("fk_account_token_user");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO account_token (purpose, token_hash, created_by,"
                + " created_at, expires_at) VALUES ('INVITATION', 'h2', 999, NOW(), NOW())"))
                .hasMessageContaining("fk_account_token_creator");
    }

    @Test
    void usedAtAndRevokedAtStartEmpty() {
        jdbc.update(INSERT, "INVITATION", "h1", null);

        assertThat(jdbc.queryForObject("SELECT used_at IS NULL AND revoked_at IS NULL FROM account_token",
                Boolean.class)).isTrue();
    }
}
