package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Runs the migrations up to V3 on a fresh in-memory H2 database and probes V3's constraints. */
class CategoryBudgetsMigrationTest {

    private static final String URL = "jdbc:h2:mem:CategoryBudgetsMigrationTest;DB_CLOSE_DELAY=-1";

    @Test
    void v3_createsCategoryBudgetsWithForeignKeyUniquePairAndPositiveLimit() throws Exception {
        var result = Flyway.configure().dataSource(URL, "sa", "").target("3").load().migrate();
        assertThat(result.targetSchemaVersion).isEqualTo("3");

        try (Connection connection = DriverManager.getConnection(URL, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                    "INSERT INTO categories (id, display_name, normalized_key) VALUES (1, 'Ocio', 'ocio')");
            statement.executeUpdate(
                    "INSERT INTO category_budgets (category_id, currency, monthly_limit) VALUES (1, 'EUR', 150.00)");
            statement.executeUpdate(
                    "INSERT INTO category_budgets (category_id, currency, monthly_limit) VALUES (1, 'USD', 100.00)");

            try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM category_budgets")) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(2);
            }
            // Duplicate (category, currency) pair.
            assertThatThrownBy(() -> statement.executeUpdate(
                    "INSERT INTO category_budgets (category_id, currency, monthly_limit) VALUES (1, 'EUR', 9.00)"))
                    .isInstanceOf(SQLException.class);
            // Non-positive limit.
            assertThatThrownBy(() -> statement.executeUpdate(
                    "INSERT INTO category_budgets (category_id, currency, monthly_limit) VALUES (1, 'GBP', 0)"))
                    .isInstanceOf(SQLException.class);
            // Unknown category.
            assertThatThrownBy(() -> statement.executeUpdate(
                    "INSERT INTO category_budgets (category_id, currency, monthly_limit) VALUES (99, 'EUR', 5.00)"))
                    .isInstanceOf(SQLException.class);
        }
    }
}
