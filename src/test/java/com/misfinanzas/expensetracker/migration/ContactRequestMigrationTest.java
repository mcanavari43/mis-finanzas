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
 * V10 (contact_request) probed with plain SQL on H2 in PostgreSQL mode. The same assertions run on a real
 * PostgreSQL in {@code PortableSchemaPostgresIT}.
 */
class ContactRequestMigrationTest {

    static final String INSERT = "INSERT INTO contact_request (name, contact, current_method, other_app,"
            + " other_apps_feedback, wish, locale, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, NOW())";

    private JdbcTemplate jdbc;

    @BeforeEach
    void migrateToLatest() {
        String url = "jdbc:h2:mem:contactrequest-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void everyCurrentMethodIsAcceptedAndARequestStartsOpen() {
        for (String method : List.of("NONE", "SPREADSHEET", "BANK_APP", "OTHER_APP", "PAPER")) {
            jdbc.update(INSERT, "Ana", "ana@example.com", method, null, null, "Algo simple", "es");
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contact_request WHERE handled_at IS NULL",
                Integer.class)).isEqualTo(5);
    }

    @Test
    void anUnknownMethodOrLanguageIsRejectedByTheChecks() {
        assertThatThrownBy(() -> jdbc.update(INSERT, "Ana", "x", "CRYPTO", null, null, "y", "es"))
                .hasMessageContaining("ck_contact_request_method");
        assertThatThrownBy(() -> jdbc.update(INSERT, "Ana", "x", "NONE", null, null, "y", "fr"))
                .hasMessageContaining("ck_contact_request_locale");
    }

    @Test
    void theRequiredAnswersCannotBeNull() {
        assertThatThrownBy(() -> jdbc.update(INSERT, null, "x", "NONE", null, null, "y", "es"))
                .isInstanceOf(Exception.class);
        assertThatThrownBy(() -> jdbc.update(INSERT, "Ana", null, "NONE", null, null, "y", "es"))
                .isInstanceOf(Exception.class);
        assertThatThrownBy(() -> jdbc.update(INSERT, "Ana", "x", null, null, null, "y", "es"))
                .isInstanceOf(Exception.class);
        assertThatThrownBy(() -> jdbc.update(INSERT, "Ana", "x", "NONE", null, null, null, "es"))
                .isInstanceOf(Exception.class);
    }

    @Test
    void theLongestAllowedAnswersFitAndLongerOnesDoNot() {
        jdbc.update(INSERT, "n".repeat(100), "c".repeat(200), "OTHER_APP", "o".repeat(100), "f".repeat(2000),
                "w".repeat(2000), "it");

        assertThatThrownBy(() -> jdbc.update(INSERT, "n".repeat(101), "x", "NONE", null, null, "y", "es"))
                .isInstanceOf(Exception.class);
        assertThatThrownBy(() -> jdbc.update(INSERT, "Ana", "x", "NONE", null, null, "w".repeat(2001), "es"))
                .isInstanceOf(Exception.class);
    }

    @Test
    void theTableIsNotLinkedToAccountsAndHasNoPlaceForAnAddress() {
        List<String> columns = jdbc.queryForList("SELECT column_name FROM information_schema.columns"
                + " WHERE table_name = 'contact_request'", String.class);

        assertThat(columns).containsExactlyInAnyOrder("id", "name", "contact", "current_method", "other_app",
                "other_apps_feedback", "wish", "locale", "created_at", "handled_at");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.referential_constraints"
                + " WHERE constraint_name LIKE '%contact_request%'", Integer.class)).isZero();
    }
}
