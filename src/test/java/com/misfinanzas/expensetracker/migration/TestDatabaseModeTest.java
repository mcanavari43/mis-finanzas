package com.misfinanzas.expensetracker.migration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Guards that the fast suite really runs H2 in PostgreSQL compatibility mode. */
@SpringBootTest
class TestDatabaseModeTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void fastSuiteRunsH2InPostgresqlMode() {
        assertThat(setting("MODE")).isEqualTo("PostgreSQL");
        assertThat(setting("DATABASE_TO_LOWER")).isEqualToIgnoringCase("TRUE");
        assertThat(setting("DEFAULT_NULL_ORDERING")).isEqualTo("HIGH");
    }

    private String setting(String name) {
        return jdbc.queryForObject(
                "SELECT setting_value FROM information_schema.settings WHERE setting_name = ?",
                String.class, name);
    }
}
