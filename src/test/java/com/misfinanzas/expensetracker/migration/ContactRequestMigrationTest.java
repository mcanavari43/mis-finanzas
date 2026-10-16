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

    static final String INSERT = "INSERT INTO contact_request (name, contact, current_methods, other_app,"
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
    void anUnknownLanguageIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update(INSERT, "Ana", "x", "NONE", null, null, "y", "fr"))
                .hasMessageContaining("ck_contact_request_locale");
    }

    @Test
    void severalMethodsFitTheColumnAsACommaSeparatedList() {
        jdbc.update(INSERT, "Ana", "x", "SPREADSHEET,BANK_APP,OTHER_APP,PAPER", null, null, "y", "es");

        assertThat(jdbc.queryForObject("SELECT current_methods FROM contact_request", String.class))
                .isEqualTo("SPREADSHEET,BANK_APP,OTHER_APP,PAPER");
    }

    @Test
    void everyExistingRequestKeepsItsSingleAnswerAsItsListAndTheOldColumnIsGone() {
        String url = "jdbc:h2:mem:contactmethods-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        Flyway.configure().dataSource(dataSource).target("10").load().migrate();
        JdbcTemplate old = new JdbcTemplate(dataSource);
        for (String method : List.of("NONE", "SPREADSHEET", "BANK_APP", "OTHER_APP", "PAPER")) {
            old.update("INSERT INTO contact_request (name, contact, current_method, wish, locale, created_at)"
                    + " VALUES (?, 'WhatsApp', ?, 'y', 'es', NOW())", method, method);
        }

        Flyway.configure().dataSource(dataSource).load().migrate();

        assertThat(old.queryForList("SELECT current_methods FROM contact_request ORDER BY id", String.class))
                .containsExactly("NONE", "SPREADSHEET", "BANK_APP", "OTHER_APP", "PAPER");
        assertThat(old.queryForList("SELECT contact_channel FROM contact_request", String.class))
                .containsOnlyNulls();
        assertThat(old.queryForList("SELECT column_name FROM information_schema.columns"
                + " WHERE table_name = 'contact_request' AND column_name = 'current_method'", String.class))
                .isEmpty();
    }

    static final String SET_CHANNEL = "UPDATE contact_request SET contact_channel = ?";

    @Test
    void aRequestStartsWithoutAChannelAndBothChannelsAreAccepted() {
        jdbc.update(INSERT, "Ana", "WhatsApp", "NONE", null, null, "y", "es");

        assertThat(jdbc.queryForObject("SELECT contact_channel IS NULL FROM contact_request", Boolean.class))
                .isTrue();
        jdbc.update(SET_CHANNEL, "WHATSAPP");
        jdbc.update(SET_CHANNEL, "EMAIL");
        assertThat(jdbc.queryForObject("SELECT contact_channel FROM contact_request", String.class))
                .isEqualTo("EMAIL");
    }

    @Test
    void anUnknownChannelIsRejectedByTheCheck() {
        jdbc.update(INSERT, "Ana", "x", "NONE", null, null, "y", "es");

        assertThatThrownBy(() -> jdbc.update(SET_CHANNEL, "SMS")).hasMessageContaining("ck_contact_request_channel");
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

        assertThat(columns).containsExactlyInAnyOrder("id", "name", "contact", "current_methods", "other_app",
                "other_apps_feedback", "wish", "locale", "created_at", "handled_at", "invitation_id",
                "contact_channel");
        assertThat(jdbc.queryForList("SELECT constraint_name FROM information_schema.referential_constraints"
                + " WHERE constraint_name LIKE '%contact_request%'", String.class))
                .containsExactly("fk_contact_request_invitation");
    }

    @Test
    void theInvitationLinkMustExistAndIsDroppedWhenTheInvitationIsDeleted() {
        jdbc.update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('a@example.com', 'x', 'ADMIN', TRUE, NOW())");
        jdbc.update("INSERT INTO account_token (purpose, token_hash, created_by, created_at, expires_at)"
                + " VALUES ('INVITATION', 'h1', 1, NOW(), NOW())");
        long invitation = jdbc.queryForObject("SELECT id FROM account_token", Long.class);
        jdbc.update(INSERT, "Ana", "x", "NONE", null, null, "y", "es");
        jdbc.update("UPDATE contact_request SET invitation_id = ?", invitation);

        assertThatThrownBy(() -> jdbc.update("UPDATE contact_request SET invitation_id = 999"))
                .hasMessageContaining("fk_contact_request_invitation");

        jdbc.update("DELETE FROM account_token");

        assertThat(jdbc.queryForObject("SELECT invitation_id IS NULL FROM contact_request", Boolean.class)).isTrue();
    }
}
