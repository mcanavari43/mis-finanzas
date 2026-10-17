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
 * V5 constraints, probed with plain SQL on H2 in PostgreSQL mode: the composite
 * (id, user_id) foreign keys reject a row that points at another user's
 * category, and category names and budgets are unique per user. The same
 * assertions run on a real PostgreSQL in {@code PortableSchemaPostgresIT}.
 */
class TenantOwnershipMigrationTest {

    private JdbcTemplate jdbc;

    @BeforeEach
    void migrateToLatestWithTwoUsers() {
        String url = "jdbc:h2:mem:tenant-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        for (String email : new String[] {"a@example.com", "b@example.com"}) {
            jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                    + " VALUES (?, 'x', 'USER', TRUE, NOW())", email);
        }
        // user 1 = A, user 2 = B
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Food', 'food', 1)");
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Fun', 'fun', 2)");
    }

    private static final String TRANSACTION = "INSERT INTO transactions (type, amount, currency, date, concept,"
            + " category_id, user_id, created_at, updated_at)"
            + " VALUES ('EXPENSE', 1.00, 'EUR', DATE '2026-06-01', 'x', ?, ?, NOW(), NOW())";

    @Test
    void aTransactionMayReferenceACategoryOfItsOwnUser() {
        jdbc.update(TRANSACTION, 1, 1);
        jdbc.update(TRANSACTION, 2, 2);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions", Integer.class)).isEqualTo(2);
    }

    @Test
    void aTransactionCannotReferenceAnotherUsersCategory() {
        assertThatThrownBy(() -> jdbc.update(TRANSACTION, 1, 2)) // B's transaction on A's category
                .hasMessageContaining("fk_transactions_category_owner");
    }

    @Test
    void anIncomeWithoutCategoryIsAccepted() {
        jdbc.update("INSERT INTO transactions (type, amount, currency, date, concept, category_id, user_id,"
                + " created_at, updated_at) VALUES ('INCOME', 5.00, 'EUR', DATE '2026-06-01', 'pay', NULL, 2,"
                + " NOW(), NOW())");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE user_id = 2", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void aBudgetCannotReferenceAnotherUsersCategory() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from,"
                + " monthly_limit, user_id) VALUES (1, 'EUR', DATE '2026-06-01', 10, 2)"))
                .hasMessageContaining("fk_category_budgets_category_owner");
    }

    @Test
    void theSameCategoryNameIsAllowedForDifferentUsersButNotTwiceForOne() {
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Fun', 'fun', 1)");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE normalized_key = 'fun'",
                Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('FUN', 'fun', 1)"))
                .hasMessageContaining("uk_categories_user_key");
    }

    @Test
    void budgetsAreUniquePerUserCategoryCurrencyAndMonth() {
        jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id)"
                + " VALUES (1, 'EUR', DATE '2026-06-01', 10, 1)");
        jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id)"
                + " VALUES (1, 'USD', DATE '2026-06-01', 10, 1)");
        jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id)"
                + " VALUES (1, 'EUR', DATE '2026-07-01', 99, 1)");

        assertThatThrownBy(() -> jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from,"
                + " monthly_limit, user_id) VALUES (1, 'EUR', DATE '2026-06-01', 99, 1)"))
                .hasMessageContaining("uk_category_budgets_user_category_currency_month");
    }

    @Test
    void everyFinancialRowMustHaveAnOwner() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO categories (display_name, normalized_key) VALUES ('NoOwner', 'noowner')"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Ghost', 'ghost', 99)"))
                .hasMessageContaining("fk_categories_user");
    }

    @Test
    void usersGetADefaultToneGuardedByACheck() {
        assertThat(jdbc.queryForObject("SELECT tone FROM users WHERE id = 1", String.class)).isEqualTo("normal");
        jdbc.update("UPDATE users SET tone = 'angry' WHERE id = 1");
        assertThat(jdbc.queryForObject("SELECT tone FROM users WHERE id = 1", String.class)).isEqualTo("angry");
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET tone = 'furious' WHERE id = 1"))
                .hasMessageContaining("ck_users_tone");
    }
}
