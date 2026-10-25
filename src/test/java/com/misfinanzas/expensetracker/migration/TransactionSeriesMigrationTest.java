package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V14 adds transaction series (installment purchases). Existing transactions stay outside any series, and the
 * database enforces that a transaction can only belong to a series of the same user, with a position
 * (on H2 here, on PostgreSQL in {@code PortableSchemaPostgresIT}).
 */
class TransactionSeriesMigrationTest {

    private JdbcTemplate jdbc;
    private Flyway flyway;

    @BeforeEach
    void aDatabaseAtV13WithTwoUsersAndATransaction() {
        String url = "jdbc:h2:mem:transaction-series-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        Flyway.configure().dataSource(dataSource).target("13").load().migrate();
        jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('a@example.com', 'x', 'ADMIN', TRUE, NOW())");
        jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('b@example.com', 'x', 'USER', TRUE, NOW())");
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Ocio', 'ocio', 1)");
        jdbc.update("INSERT INTO transactions (type, amount, currency, date, concept, category_id, created_at,"
                + " updated_at, user_id) VALUES ('EXPENSE', 10.00, 'EUR', DATE '2026-06-01', 'Cine', 1, NOW(), NOW(), 1)");
        flyway = Flyway.configure().dataSource(dataSource).target("14").load();
    }

    private void insertSeries(long userId, String kind, String total, int count) {
        jdbc.update("INSERT INTO transaction_series (user_id, kind, total_amount, installment_count, start_date,"
                + " created_at) VALUES (?, ?, " + total + ", ?, DATE '2026-06-10', NOW())", userId, kind, count);
    }

    private void insertInstallment(long userId, Long seriesId, Integer number) {
        jdbc.update("INSERT INTO transactions (type, amount, currency, date, concept, category_id, created_at,"
                + " updated_at, user_id, series_id, installment_number)"
                + " VALUES ('EXPENSE', 33.33, 'EUR', DATE '2026-06-10', 'TV', NULL, NOW(), NOW(), ?, ?, ?)",
                userId, seriesId, number);
    }

    @Test
    void existingTransactionsStayOutsideAnySeries() {
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);

        Map<String, Object> row = jdbc.queryForMap("SELECT series_id, installment_number FROM transactions");
        assertThat(row.get("series_id")).isNull();
        assertThat(row.get("installment_number")).isNull();
    }

    @Test
    void aSeriesHoldsNumberedInstallmentsOfItsOwner() {
        flyway.migrate();
        insertSeries(1, "INSTALLMENT", "100.00", 3);

        insertInstallment(1, 1L, 1);
        insertInstallment(1, 1L, 2);
        insertInstallment(1, 1L, 3);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE series_id = 1", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void aTransactionCannotJoinAnotherUsersSeries() {
        flyway.migrate();
        insertSeries(1, "INSTALLMENT", "100.00", 3);

        assertThatThrownBy(() -> insertInstallment(2, 1L, 1))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_transactions_series_owner");
        assertThatThrownBy(() -> insertInstallment(1, 99L, 1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aPositionIsRequiredInsideASeriesUniqueAndPositive_andForbiddenOutsideOne() {
        flyway.migrate();
        insertSeries(1, "INSTALLMENT", "100.00", 3);
        insertInstallment(1, 1L, 1);

        assertThatThrownBy(() -> insertInstallment(1, 1L, 1))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_transactions_series_installment");
        assertThatThrownBy(() -> insertInstallment(1, 1L, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transactions_series_position");
        assertThatThrownBy(() -> insertInstallment(1, 1L, 0))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transactions_series_position");
        assertThatThrownBy(() -> insertInstallment(1, null, 2))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transactions_series_position");
    }

    @Test
    void theSeriesKindTotalAndCountAreChecked() {
        flyway.migrate();

        assertThatThrownBy(() -> insertSeries(1, "RECURRING", "100.00", 3))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transaction_series_kind");
        assertThatThrownBy(() -> insertSeries(1, "INSTALLMENT", "0", 3))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transaction_series_positive_total");
        assertThatThrownBy(() -> insertSeries(1, "INSTALLMENT", "100.00", 1))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transaction_series_count");
        assertThatThrownBy(() -> insertSeries(1, "INSTALLMENT", "100.00", 61))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transaction_series_count");
        assertThatThrownBy(() -> insertSeries(3, "INSTALLMENT", "100.00", 3))
                .as("the owner must exist")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aSeriesStillReferencedByAnInstallmentCannotBeDeleted() {
        flyway.migrate();
        insertSeries(1, "INSTALLMENT", "100.00", 3);
        insertInstallment(1, 1L, 1);

        assertThatThrownBy(() -> jdbc.update("DELETE FROM transaction_series WHERE id = 1"))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("DELETE FROM transactions WHERE series_id = 1");
        assertThat(jdbc.update("DELETE FROM transaction_series WHERE id = 1")).isEqualTo(1);
    }
}
