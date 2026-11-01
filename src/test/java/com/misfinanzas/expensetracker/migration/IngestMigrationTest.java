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
 * V18 (ingest tokens and the review/source columns of transactions) probed with plain
 * SQL on H2 in PostgreSQL mode. The same assertions run on a real PostgreSQL in
 * {@code PortableSchemaPostgresIT}.
 */
class IngestMigrationTest {

    private static final String TOKEN = "INSERT INTO ingest_token (user_id, token_hash, label, lang, zone_id,"
            + " created_at) VALUES (?, ?, 'iPhone', ?, 'Europe/Rome', NOW())";

    private static final String INGESTED = "INSERT INTO transactions (type, amount, currency, date, concept, user_id,"
            + " source, ingest_key, ingest_merchant, created_at, updated_at)"
            + " VALUES ('EXPENSE', 1.00, 'EUR', DATE '2026-06-01', 'x', ?, ?, ?, ?, NOW(), NOW())";

    private JdbcTemplate jdbc;
    private DriverManagerDataSource dataSource;

    @BeforeEach
    void migrateToV17WithTwoUsersAndARow() {
        String url = "jdbc:h2:mem:ingest-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        dataSource = new DriverManagerDataSource(url, "sa", "");
        Flyway.configure().dataSource(dataSource).target("17").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        for (String email : new String[] {"a@example.com", "b@example.com"}) {
            jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                    + " VALUES (?, 'x', 'USER', TRUE, NOW())", email);
        }
        jdbc.update("INSERT INTO transactions (type, amount, currency, date, concept, user_id, created_at, updated_at)"
                + " VALUES ('INCOME', 900.00, 'EUR', DATE '2026-06-01', 'Salary', 1, NOW(), NOW())");
        Flyway.configure().dataSource(dataSource).load().migrate();
    }

    @Test
    void existingRowsAreManualUnflaggedWithoutIngestFields() {
        assertThat(jdbc.queryForObject("SELECT source = 'MANUAL' AND needs_review = FALSE AND ingest_key IS NULL"
                + " AND ingest_merchant IS NULL FROM transactions", Boolean.class)).isTrue();
    }

    @Test
    void aTransactionSourceOutsideTheListIsRejected() {
        assertThatThrownBy(() -> jdbc.update(INGESTED, 1, "BOGUS", null, null))
                .hasMessageContaining("ck_transactions_source");
    }

    @Test
    void aManualTransactionCannotCarryIngestFields() {
        assertThatThrownBy(() -> jdbc.update(INGESTED, 1, "MANUAL", "key", null))
                .hasMessageContaining("ck_transactions_ingest_fields");
        assertThatThrownBy(() -> jdbc.update(INGESTED, 1, "MANUAL", null, "mercadona"))
                .hasMessageContaining("ck_transactions_ingest_fields");
    }

    @Test
    void anIngestedTransactionMayCarryIngestFields() {
        jdbc.update(INGESTED, 1, "INGEST", "key", "mercadona");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE source = 'INGEST'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void anIngestKeyIsUniquePerUserButNotAcrossUsers() {
        jdbc.update(INGESTED, 1, "INGEST", "same", "m");
        jdbc.update(INGESTED, 2, "INGEST", "same", "m");

        assertThatThrownBy(() -> jdbc.update(INGESTED, 1, "INGEST", "same", "m"))
                .hasMessageContaining("uk_transactions_user_ingest_key");
    }

    @Test
    void manyTransactionsOfOneUserMayHaveNoIngestKey() {
        jdbc.update(INGESTED, 1, "INGEST", null, null);
        jdbc.update(INGESTED, 1, "INGEST", null, null);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE ingest_key IS NULL", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void anIngestTokenLanguageOutsideEsAndItIsRejected() {
        assertThatThrownBy(() -> jdbc.update(TOKEN, 1, "h1", "fr")).hasMessageContaining("ck_ingest_token_lang");
    }

    @Test
    void aTokenHashIsUnique() {
        jdbc.update(TOKEN, 1, "same", "es");

        assertThatThrownBy(() -> jdbc.update(TOKEN, 2, "same", "it")).hasMessageContaining("uk_ingest_token_hash");
    }

    @Test
    void aTokenMustBelongToAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(TOKEN, 999, "h1", "es")).hasMessageContaining("fk_ingest_token_user");
    }

    @Test
    void lastUsedAtAndRevokedAtStartEmpty() {
        jdbc.update(TOKEN, 1, "h1", "es");

        assertThat(jdbc.queryForObject("SELECT last_used_at IS NULL AND revoked_at IS NULL FROM ingest_token",
                Boolean.class)).isTrue();
    }

    @Test
    void deletingAUserRemovesTheirTokensAndNoOthers() {
        jdbc.update(TOKEN, 2, "h1", "es");
        jdbc.update(TOKEN, 2, "h2", "it");
        jdbc.update(TOKEN, 1, "h3", "es");

        jdbc.update("DELETE FROM users WHERE id = 2");

        assertThat(jdbc.queryForList("SELECT token_hash FROM ingest_token", String.class)).containsExactly("h3");
    }
}
