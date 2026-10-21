package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.sql.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V13 versions the budgets by month. A database left by V12 holds one limit per (user, category, currency);
 * after the migration each of them must apply to every month, exactly as before, and the new constraints must
 * hold (on H2 here, on PostgreSQL in {@code PortableSchemaPostgresIT}).
 */
class BudgetEffectiveMonthMigrationTest {

    private JdbcTemplate jdbc;
    private Flyway flyway;

    @BeforeEach
    void aDatabaseAtV12WithTwoBudgets() {
        String url = "jdbc:h2:mem:budget-month-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        Flyway.configure().dataSource(dataSource).target("12").load().migrate();
        jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('a@example.com', 'x', 'ADMIN', TRUE, NOW())");
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Ocio', 'ocio', 1)");
        jdbc.update("INSERT INTO category_budgets (category_id, currency, monthly_limit, user_id)"
                + " VALUES (1, 'EUR', 150.00, 1)");
        jdbc.update("INSERT INTO category_budgets (category_id, currency, monthly_limit, user_id)"
                + " VALUES (1, 'USD', 100.00, 1)");
        // Up to V13 only: this test is about that migration, whatever comes after it.
        flyway = Flyway.configure().dataSource(dataSource).target("13").load();
    }

    private void insert(String currency, String effectiveFrom, String limit) {
        jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id)"
                + " VALUES (1, ?, " + effectiveFrom + ", " + limit + ", 1)", currency);
    }

    @Test
    void everyExistingBudgetIsBackfilledToApplyToAllPastMonthsWithItsLimitUntouched() {
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT currency, effective_from, monthly_limit FROM category_budgets ORDER BY currency");
        assertThat(rows).extracting(r -> r.get("currency").toString().trim(), r -> r.get("effective_from"),
                        r -> r.get("monthly_limit"))
                .containsExactly(
                        org.assertj.core.api.Assertions.tuple("EUR", Date.valueOf("1900-01-01"), new BigDecimal("150.00")),
                        org.assertj.core.api.Assertions.tuple("USD", Date.valueOf("1900-01-01"), new BigDecimal("100.00")));
    }

    @Test
    void aPairMayNowHoldOneVersionPerMonthButNotTwoInTheSameMonth() {
        flyway.migrate();

        insert("EUR", "DATE '2026-11-01'", "200.00");
        insert("EUR", "DATE '2026-12-01'", "NULL");

        assertThatThrownBy(() -> insert("EUR", "DATE '2026-11-01'", "300.00"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_category_budgets_user_category_currency_month");
        assertThatThrownBy(() -> insert("EUR", "DATE '1900-01-01'", "300.00"))
                .as("the backfilled version already holds that month")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aVersionWithoutALimitIsATombstoneButALimitMustStillBePositive() {
        flyway.migrate();

        insert("EUR", "DATE '2026-11-01'", "NULL");

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM category_budgets WHERE monthly_limit IS NULL", Integer.class)).isEqualTo(1);
        assertThatThrownBy(() -> insert("EUR", "DATE '2026-12-01'", "0"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_category_budgets_positive_limit");
        assertThatThrownBy(() -> insert("EUR", "DATE '2026-12-01'", "-5"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theEffectiveMonthIsRequiredAndMustBeTheFirstDayOfAMonth() {
        flyway.migrate();

        assertThatThrownBy(() -> insert("EUR", "NULL", "10.00"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert("EUR", "DATE '2026-11-15'", "10.00"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_category_budgets_month_start");
    }

    @Test
    void theOwnerForeignKeysSurvive() {
        flyway.migrate();

        assertThatThrownBy(() -> jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from,"
                + " monthly_limit, user_id) VALUES (1, 'GBP', DATE '2026-11-01', 10, 2)"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from,"
                + " monthly_limit, user_id) VALUES (99, 'GBP', DATE '2026-11-01', 10, 1)"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
