package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V8 (account_audit and users.password_reset_by_admin_at) and V12 (detail, nullable actor, four more actions) and V16 (the two password-reset-by-email actions) probed with plain SQL on H2 in PostgreSQL
 * mode. The same assertions run on a real PostgreSQL in {@code PortableSchemaPostgresIT}.
 */
class AccountAuditMigrationTest {

    private static final String INSERT = "INSERT INTO account_audit (actor_user_id, target_user_id, action,"
            + " created_at) VALUES (?, ?, ?, NOW())";

    private static final String INSERT_DETAIL = "INSERT INTO account_audit (actor_user_id, target_user_id, action,"
            + " detail, created_at) VALUES (?, ?, ?, ?, NOW())";

    private JdbcTemplate jdbc;

    @BeforeEach
    void migrateToLatestWithTwoUsers() {
        String url = "jdbc:h2:mem:accountaudit-" + UUID.randomUUID()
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
    void everyAuditedActionIsAccepted() {
        for (String action : List.of("INVITATION_ISSUED", "INVITATION_REVOKED", "RESET_ISSUED", "RESET_REVOKED",
                "USER_ENABLED", "USER_DISABLED", "INVITATION_USED", "RESET_USED", "REQUEST_RECEIVED",
                "INVITATION_SHARED", "RESET_REQUESTED", "RESET_EMAIL_SENT")) {
            jdbc.update(INSERT, 1, 2, action);
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit", Integer.class)).isEqualTo(12);
    }

    @Test
    void anInvitationEntryHasNoTargetUser() {
        jdbc.update(INSERT, 1, null, "INVITATION_ISSUED");

        assertThat(jdbc.queryForObject("SELECT target_user_id IS NULL FROM account_audit", Boolean.class)).isTrue();
    }

    @Test
    void anUnknownActionIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update(INSERT, 1, 2, "PASSWORD_CHANGED"))
                .hasMessageContaining("ck_account_audit_action");
    }

    @Test
    void theActorMayBeAbsentForAnAnonymousEvent() {
        jdbc.update(INSERT_DETAIL, null, null, "REQUEST_RECEIVED", "Lucía");

        assertThat(jdbc.queryForObject("SELECT actor_user_id IS NULL FROM account_audit", Boolean.class)).isTrue();
    }

    @Test
    void aPresentActorOrTargetMustStillBeAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(INSERT, 999, 2, "USER_DISABLED"))
                .hasMessageContaining("fk_account_audit_actor");
        assertThatThrownBy(() -> jdbc.update(INSERT, 1, 999, "USER_DISABLED"))
                .hasMessageContaining("fk_account_audit_target");
    }

    @Test
    void theDetailIsOptionalAndCappedAt200Characters() {
        jdbc.update(INSERT, 1, null, "INVITATION_ISSUED");
        jdbc.update(INSERT_DETAIL, 1, null, "INVITATION_ISSUED", "d".repeat(200));

        assertThat(jdbc.queryForList("SELECT detail FROM account_audit ORDER BY id", String.class))
                .containsExactly(null, "d".repeat(200));
        assertThatThrownBy(() -> jdbc.update(INSERT_DETAIL, 1, null, "INVITATION_ISSUED", "d".repeat(201)))
                .isInstanceOf(Exception.class);
    }

    @Test
    void theAuditTableHoldsOnlyShortLabelsNeverATokenOrALink() {
        List<String> columns = jdbc.queryForList("SELECT column_name FROM information_schema.columns"
                + " WHERE table_name = 'account_audit'", String.class);

        assertThat(columns).containsExactlyInAnyOrder("id", "actor_user_id", "target_user_id", "action", "detail",
                "created_at");
    }

    @Test
    void usersGetANullablePasswordResetByAdminMarker() {
        assertThat(jdbc.queryForObject("SELECT password_reset_by_admin_at IS NULL FROM users WHERE id = 1",
                Boolean.class)).isTrue();

        jdbc.update("UPDATE users SET password_reset_by_admin_at = NOW() WHERE id = 1");

        assertThat(jdbc.queryForObject("SELECT password_reset_by_admin_at IS NOT NULL FROM users WHERE id = 1",
                Boolean.class)).isTrue();
    }
}
