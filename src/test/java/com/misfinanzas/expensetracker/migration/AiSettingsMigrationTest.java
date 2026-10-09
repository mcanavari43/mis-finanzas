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
 * V6 constraints probed with plain SQL on H2 in PostgreSQL mode. The same
 * assertions run on a real PostgreSQL in {@code PortableSchemaPostgresIT}.
 */
class AiSettingsMigrationTest {

    private static final String INSERT = "INSERT INTO user_ai_settings (user_id, provider, api_key_ciphertext,"
            + " key_hint, updated_at) VALUES (?, ?, 'v1:x', 'abcd', NOW())";

    private JdbcTemplate jdbc;

    @BeforeEach
    void migrateToLatestWithTwoUsers() {
        String url = "jdbc:h2:mem:aisettings-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        for (String email : new String[] {"a@example.com", "b@example.com"}) {
            jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                    + " VALUES (?, 'x', 'USER', TRUE, NOW())", email);
        }
    }

    @Test
    void bothProvidersAreAccepted() {
        jdbc.update(INSERT, 1, "OPENROUTER");
        jdbc.update(INSERT, 2, "GEMINI");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_ai_settings", Integer.class)).isEqualTo(2);
    }

    @Test
    void anUnknownProviderIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update(INSERT, 1, "CLAUDE"))
                .hasMessageContaining("ck_user_ai_settings_provider");
    }

    @Test
    void aUserHasAtMostOneRow() {
        jdbc.update(INSERT, 1, "OPENROUTER");

        assertThatThrownBy(() -> jdbc.update(INSERT, 1, "GEMINI")).isInstanceOf(Exception.class);
    }

    @Test
    void theRowMustBelongToAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(INSERT, 999, "GEMINI"))
                .hasMessageContaining("fk_user_ai_settings_user");
    }

    @Test
    void deletingTheUserDeletesTheStoredKey() {
        jdbc.update(INSERT, 1, "OPENROUTER");
        jdbc.update(INSERT, 2, "OPENROUTER");

        jdbc.update("DELETE FROM users WHERE id = 1");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_ai_settings", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT user_id FROM user_ai_settings", Long.class)).isEqualTo(2L);
    }

    @Test
    void ciphertextAndHintAreRequired() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO user_ai_settings (user_id, provider, updated_at)"
                + " VALUES (1, 'GEMINI', NOW())")).isInstanceOf(Exception.class);
    }
}
