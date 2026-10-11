package com.misfinanzas.expensetracker.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V9 gives every category a colour slot (1-12): existing rows are backfilled per user in id order, cycling
 * through the twelve slots, and a CHECK keeps the value in range. H2 in PostgreSQL mode; the backfill statement
 * and the CHECK also run on a real PostgreSQL in {@code PortableSchemaPostgresIT}.
 */
class CategoryColorSlotMigrationTest {

    private static JdbcTemplate databaseAt(String version, DriverManagerDataSource[] holder) {
        String url = "jdbc:h2:mem:color-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        holder[0] = dataSource;
        Flyway.configure().dataSource(dataSource).target(version).load().migrate();
        return new JdbcTemplate(dataSource);
    }

    @Test
    void existingCategoriesAreBackfilledPerUserInIdOrder_cyclingThroughTheTwelveSlots() {
        DriverManagerDataSource[] dataSource = new DriverManagerDataSource[1];
        JdbcTemplate jdbc = databaseAt("8", dataSource);
        for (String email : new String[] {"a@example.com", "b@example.com"}) {
            jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                    + " VALUES (?, 'x', 'USER', TRUE, NOW())", email);
        }
        // Interleaved ids: A owns 13 categories, B owns 2 in between.
        for (int i = 1; i <= 13; i++) {
            jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES (?, ?, 1)",
                    "A" + i, "a" + i);
            if (i == 3 || i == 7) {
                jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES (?, ?, 2)",
                        "B" + i, "b" + i);
            }
        }

        Flyway.configure().dataSource(dataSource[0]).load().migrate();

        List<Integer> aSlots = jdbc.queryForList("SELECT color_slot FROM categories WHERE user_id = 1 ORDER BY id",
                Integer.class);
        List<Integer> bSlots = jdbc.queryForList("SELECT color_slot FROM categories WHERE user_id = 2 ORDER BY id",
                Integer.class);
        assertThat(aSlots).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 1);
        assertThat(bSlots).containsExactly(1, 2);
    }

    @Test
    void theSlotIsRequiredAndKeptBetweenOneAndTwelve() {
        JdbcTemplate jdbc = databaseAt("latest", new DriverManagerDataSource[1]);
        jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('a@example.com', 'x', 'USER', TRUE, NOW())");
        String insert = "INSERT INTO categories (display_name, normalized_key, user_id, color_slot) VALUES (?, ?, 1, ?)";

        jdbc.update(insert, "One", "one", 1);
        jdbc.update(insert, "Twelve", "twelve", 12);
        assertThatThrownBy(() -> jdbc.update(insert, "Zero", "zero", 0)).hasMessageContaining("ck_categories_color_slot");
        assertThatThrownBy(() -> jdbc.update(insert, "Thirteen", "thirteen", 13))
                .hasMessageContaining("ck_categories_color_slot");
        assertThatThrownBy(() -> jdbc.update(insert, "Null", "null", null)).isNotNull();
    }
}
