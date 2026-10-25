package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V15 gives every category a kind: existing rows become VARIABLE (nothing is classified automatically), a raw
 * insert without the column gets the same DEFAULT, and a CHECK keeps it FIXED or VARIABLE. H2 in PostgreSQL mode.
 */
class CategoryKindMigrationTest {

    private static JdbcTemplate databaseAt(String version, DriverManagerDataSource[] holder) {
        String url = "jdbc:h2:mem:kind-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        holder[0] = dataSource;
        Flyway.configure().dataSource(dataSource).target(version).load().migrate();
        return new JdbcTemplate(dataSource);
    }

    private static void insertUser(JdbcTemplate jdbc) {
        jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('a@example.com', 'x', 'USER', TRUE, NOW())");
    }

    @Test
    void existingCategoriesBecomeVariable() {
        DriverManagerDataSource[] dataSource = new DriverManagerDataSource[1];
        JdbcTemplate jdbc = databaseAt("14", dataSource);
        insertUser(jdbc);
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Alquiler', 'alquiler', 1)");
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Ocio', 'ocio', 1)");

        Flyway.configure().dataSource(dataSource[0]).load().migrate();

        assertThat(jdbc.queryForList("SELECT kind FROM categories ORDER BY id", String.class))
                .containsExactly("VARIABLE", "VARIABLE");
    }

    @Test
    void aRawInsertDefaultsToVariable_andTheKindIsRequiredAndChecked() {
        JdbcTemplate jdbc = databaseAt("latest", new DriverManagerDataSource[1]);
        insertUser(jdbc);

        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Ocio', 'ocio', 1)");
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id, kind)"
                + " VALUES ('Alquiler', 'alquiler', 1, 'FIXED')");
        assertThat(jdbc.queryForList("SELECT kind FROM categories ORDER BY id", String.class))
                .containsExactly("VARIABLE", "FIXED");

        String insert = "INSERT INTO categories (display_name, normalized_key, user_id, kind) VALUES (?, ?, 1, ?)";
        assertThatThrownBy(() -> jdbc.update(insert, "Other", "other", "OTHER"))
                .hasMessageContaining("ck_categories_kind");
        assertThatThrownBy(() -> jdbc.update(insert, "Null", "null", null)).isNotNull();
    }
}
