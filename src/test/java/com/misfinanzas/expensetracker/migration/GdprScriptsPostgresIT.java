package com.misfinanzas.expensetracker.migration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ops/gdpr/export-user.sql and ops/gdpr/delete-user.sql against a real PostgreSQL with the Flyway schema
 * (V1..V18), run with the same psql command as ops/gdpr/export-user.sh and delete-user.sh: the export holds
 * one account's data and no credential, and the deletion removes exactly that account's rows, or nothing
 * when it refuses. Each refusal is its own test (PostgreSQL aborts a transaction at its first error).
 * Skipped when Docker is not available, run in CI.
 */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
class GdprScriptsPostgresIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse(
                    // The image deploy/prod/compose.yml runs, so the psql tested is the production one.
                    "postgres:16.15-alpine@sha256:721873c34ceb9f8d8fc265984940dc982404c105f19ad51be9fdc5970a6080ea")
                    .asCompatibleSubstituteFor("postgres"));

    private static final long OWNER = 1;
    private static final long A = 2;
    private static final long B = 3;
    private static final long FORMER_ADMIN = 4;

    /** The wrappers' psql command; $1 and $2 are the email and the confirmation. */
    private static final String PSQL = "psql --username=\"$POSTGRES_USER\" --dbname=\"$POSTGRES_DB\" --no-psqlrc --quiet";

    @BeforeEach
    void freshSchemaWithTwoUsers() throws Exception {
        for (String script : new String[] {"export-user.sql", "delete-user.sql"}) {
            POSTGRES.copyFileToContainer(MountableFile.forHostPath(Path.of("ops", "gdpr", script).toAbsolutePath()),
                    "/tmp/" + script);
        }
        sql("DROP SCHEMA public CASCADE; CREATE SCHEMA public;");
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        sql("""
                INSERT INTO users (id, email, password_hash, role, enabled, created_at, last_login_at, tone)
                VALUES (1, 'owner@example.org', 'hash-of-owner', 'ADMIN', TRUE, now(), now(), 'normal'),
                       (2, 'a@example.org', 'hash-of-a', 'USER', TRUE, '2026-01-02T10:00:00Z', now(), 'angry'),
                       (3, 'b@example.org', 'hash-of-b', 'USER', TRUE, now(), now(), 'passive'),
                       (4, 'former-admin@example.org', 'hash-of-former', 'ADMIN', FALSE, now(), NULL, 'normal');
                """);
        seedFinances(A, "a", 10);
        seedFinances(B, "b", 20);
        sql("""
                -- The owner's invitation, still pending: no account yet.
                INSERT INTO account_token (purpose, token_hash, user_id, created_by, label, created_at, expires_at)
                VALUES ('INVITATION', md5('owner-invite') || md5('1'), NULL, 1, 'for a friend', now(), now() + interval '1 day');
                INSERT INTO account_audit (actor_user_id, target_user_id, action, created_at)
                VALUES (1, NULL, 'INVITATION_ISSUED', now());
                -- The former admin issued a reset link for B (used) and an invitation (expired).
                INSERT INTO account_token (purpose, token_hash, user_id, created_by, label, created_at, expires_at, used_at)
                VALUES ('PASSWORD_RESET', md5('former-reset-b') || md5('1'), 3, 4, NULL, now() - interval '3 days',
                        now() - interval '2 days', now() - interval '3 days');
                INSERT INTO account_token (purpose, token_hash, user_id, created_by, label, created_at, expires_at)
                VALUES ('INVITATION', md5('former-invite') || md5('1'), NULL, 4, NULL, now() - interval '5 days',
                        now() - interval '3 days');
                INSERT INTO account_audit (actor_user_id, target_user_id, action, created_at)
                VALUES (4, 3, 'RESET_ISSUED', now() - interval '3 days');
                """);
    }

    /**
     * Categories, transactions (two of them installments of a series), a budget, AI settings, a remember-me
     * login, a reset link, an ingest token, one transaction posted by the ingest endpoint and audit rows.
     * The token hash is 64 hex characters, so the export's "no hash" pattern check catches a leak; the labels
     * and the ingest key are deliberately not 32-hex strings.
     */
    private static void seedFinances(long userId, String tag, long categoryId) throws Exception {
        String email = tag + "@example.org";
        sql("INSERT INTO categories (id, display_name, normalized_key, user_id) VALUES "
                + "(" + categoryId + ", 'Food " + tag + "', 'food " + tag + "', " + userId + "), "
                + "(" + (categoryId + 1) + ", 'Rent " + tag + "', 'rent " + tag + "', " + userId + ");"
                + "INSERT INTO transactions (type, amount, currency, date, concept, category_id, created_at, updated_at, user_id) VALUES "
                + "('EXPENSE', 12.50, 'EUR', '2026-03-01', 'Lunch " + tag + "', " + categoryId + ", now(), now(), " + userId + "), "
                + "('EXPENSE', 700.00, 'EUR', '2026-03-02', 'Flat " + tag + "', " + (categoryId + 1) + ", now(), now(), " + userId + "), "
                + "('INCOME', 2000.00, 'EUR', '2026-03-03', 'Salary " + tag + "', NULL, now(), now(), " + userId + ");"
                + "INSERT INTO transaction_series (id, user_id, kind, total_amount, installment_count, start_date, created_at)"
                + " VALUES (" + categoryId + ", " + userId + ", 'INSTALLMENT', 90.00, 2, '2026-04-05', now());"
                + "INSERT INTO transactions (type, amount, currency, date, concept, category_id, created_at, updated_at,"
                + " user_id, series_id, installment_number) VALUES "
                + "('EXPENSE', 45.00, 'EUR', '2026-04-05', 'Phone " + tag + "', " + categoryId + ", now(), now(), "
                + userId + ", " + categoryId + ", 1), "
                + "('EXPENSE', 45.00, 'EUR', '2026-05-05', 'Phone " + tag + "', " + categoryId + ", now(), now(), "
                + userId + ", " + categoryId + ", 2);"
                + "INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id) VALUES "
                + "(" + categoryId + ", 'EUR', '1900-01-01', 300.00, " + userId + "), "
                + "(" + categoryId + ", 'EUR', '2026-11-01', NULL, " + userId + ");"
                + "INSERT INTO user_ai_settings (user_id, provider, api_key_ciphertext, key_hint, updated_at) VALUES "
                + "(" + userId + ", 'GEMINI', 'ciphertext-of-" + tag + "', 'k" + tag + "42', now());"
                + "INSERT INTO persistent_logins (series, username, token, last_used) VALUES "
                + "('series-of-" + tag + "', '" + email + "', 'remember-token-of-" + tag + "', now());"
                + "INSERT INTO account_token (purpose, token_hash, user_id, created_by, created_at, expires_at, revoked_at) VALUES "
                + "('PASSWORD_RESET', md5('reset-" + tag + "') || md5('2'), " + userId + ", 1, now(), now() + interval '1 day', now());"
                + "INSERT INTO ingest_token (user_id, token_hash, label, lang, zone_id, created_at, last_used_at) VALUES "
                + "(" + userId + ", md5('ingest-" + tag + "') || md5('3'), 'iPhone " + tag + "', 'es', 'Europe/Rome',"
                + " '2026-02-01T09:00:00Z', '2026-02-02T09:30:00Z');"
                + "UPDATE transactions SET source = 'INGEST', needs_review = TRUE, ingest_key = 'key-" + tag + "',"
                + " ingest_merchant = 'lunch' WHERE user_id = " + userId + " AND concept = 'Lunch " + tag + "';"
                + "INSERT INTO account_audit (actor_user_id, target_user_id, action, created_at) VALUES "
                + "(1, " + userId + ", 'RESET_ISSUED', now()), (1, " + userId + ", 'RESET_REVOKED', now()), "
                + "(1, " + userId + ", 'USER_DISABLED', now());");
    }

    private static void sql(String statements) throws Exception {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute(statements);
        }
    }

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static long count(String query) throws Exception {
        try (Connection connection = connect(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(query)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    /** Every row that belongs to (or points at) one account, per table. */
    private static Map<String, Long> rowsOf(long userId, String email) throws Exception {
        Map<String, Long> rows = new LinkedHashMap<>();
        rows.put("users", count("SELECT COUNT(*) FROM users WHERE id = " + userId));
        for (String table : new String[] {"categories", "transactions", "transaction_series", "category_budgets",
                "user_ai_settings", "ingest_token"}) {
            rows.put(table, count("SELECT COUNT(*) FROM " + table + " WHERE user_id = " + userId));
        }
        rows.put("persistent_logins", count("SELECT COUNT(*) FROM persistent_logins WHERE username = '" + email + "'"));
        rows.put("account_token", count("SELECT COUNT(*) FROM account_token WHERE user_id = " + userId
                + " OR created_by = " + userId));
        rows.put("account_audit", count("SELECT COUNT(*) FROM account_audit WHERE target_user_id = " + userId
                + " OR actor_user_id = " + userId));
        return rows;
    }

    /** Row counts of every table, to prove a refused deletion changed nothing. */
    private static Map<String, Long> allRows() throws Exception {
        Map<String, Long> rows = new LinkedHashMap<>();
        for (String table : new String[] {"users", "categories", "transactions", "transaction_series",
                "category_budgets", "user_ai_settings", "ingest_token", "persistent_logins", "account_token", "account_audit"}) {
            rows.put(table, count("SELECT COUNT(*) FROM " + table));
        }
        rows.put("audit_without_target", count("SELECT COUNT(*) FROM account_audit WHERE target_user_id IS NULL"));
        return rows;
    }

    private static ExecResult export(String email) throws Exception {
        return POSTGRES.execInContainer("sh", "-c", PSQL + " --set=email=\"$1\" < /tmp/export-user.sql", "sh", email);
    }

    private static ExecResult delete(String email, String confirm) throws Exception {
        return POSTGRES.execInContainer("sh", "-c",
                PSQL + " --set=email=\"$1\" --set=confirm=\"$2\" < /tmp/delete-user.sql", "sh", email, confirm);
    }

    @Test
    void theExportIsOneJsonDocumentWithOnlyThatAccountsDataAndNoCredential() throws Exception {
        ExecResult result = export("A@Example.org ");

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        String out = result.getStdout();
        JsonNode json = new ObjectMapper().readTree(out);
        assertThat(json.path("account").path("email").asText()).isEqualTo("a@example.org");
        assertThat(json.path("account").path("role").asText()).isEqualTo("USER");
        assertThat(json.path("account").path("enabled").asBoolean()).isTrue();
        assertThat(json.path("account").path("tone").asText()).isEqualTo("angry");
        assertThat(json.path("account").has("created_at")).isTrue();
        assertThat(json.path("account").has("last_login_at")).isTrue();
        assertThat(json.path("account").has("password_reset_by_admin_at")).isTrue();
        assertThat(json.path("categories")).hasSize(2);
        assertThat(json.path("transactions")).hasSize(5);
        assertThat(json.path("transactions").get(0).path("concept").asText()).isEqualTo("Lunch a");
        assertThat(json.path("transactions").get(0).path("category").asText()).isEqualTo("Food a");
        assertThat(json.path("transactions").get(0).path("series_id").isNull()).isTrue();
        assertThat(json.path("transactions").get(0).path("source").asText()).isEqualTo("INGEST");
        assertThat(json.path("transactions").get(0).path("needs_review").asBoolean()).isTrue();
        assertThat(json.path("transactions").get(0).path("ingest_key").asText()).isEqualTo("key-a");
        assertThat(json.path("transactions").get(1).path("source").asText()).isEqualTo("MANUAL");
        assertThat(json.path("transactions").get(1).path("needs_review").asBoolean()).isFalse();
        assertThat(json.path("transactions").get(1).path("ingest_key").isNull()).isTrue();
        assertThat(json.path("ingest_tokens")).hasSize(1);
        assertThat(json.path("ingest_tokens").get(0).path("label").asText()).isEqualTo("iPhone a");
        assertThat(json.path("transactions").get(4).path("concept").asText()).isEqualTo("Phone a");
        assertThat(json.path("transactions").get(4).path("series_id").asLong()).isEqualTo(10);
        assertThat(json.path("transactions").get(4).path("installment_number").asInt()).isEqualTo(2);
        assertThat(json.path("transaction_series")).hasSize(1);
        assertThat(json.path("transaction_series").get(0).path("kind").asText()).isEqualTo("INSTALLMENT");
        assertThat(json.path("transaction_series").get(0).path("total_amount").decimalValue())
                .isEqualByComparingTo("90.00");
        assertThat(json.path("transaction_series").get(0).path("installment_count").asInt()).isEqualTo(2);
        assertThat(json.path("transaction_series").get(0).path("start_date").asText()).isEqualTo("2026-04-05");
        assertThat(json.path("category_budgets")).hasSize(2);
        assertThat(json.path("category_budgets").get(0).path("effective_from").asText()).isEqualTo("1900-01-01");
        assertThat(json.path("category_budgets").get(0).path("monthly_limit").decimalValue())
                .isEqualByComparingTo("300.00");
        assertThat(json.path("category_budgets").get(0).path("no_budget").asBoolean()).isFalse();
        assertThat(json.path("category_budgets").get(1).path("effective_from").asText()).isEqualTo("2026-11-01");
        assertThat(json.path("category_budgets").get(1).path("monthly_limit").isNull()).isTrue();
        assertThat(json.path("category_budgets").get(1).path("no_budget").asBoolean()).isTrue();
        assertThat(json.path("ai_settings").path("provider").asText()).isEqualTo("GEMINI");
        assertThat(json.path("ai_settings").path("key_last_4").asText()).isEqualTo("ka42");
        assertThat(json.path("remember_me_logins")).hasSize(1);
        assertThat(json.path("password_reset_links")).hasSize(1);
        assertThat(json.path("account_audit")).hasSize(3);
        assertThat(json.path("account_audit").get(0).path("action").asText()).isEqualTo("RESET_ISSUED");

        assertThat(out).doesNotContain("hash-of-", "ciphertext-of-", "series-of-", "remember-token-of-")
                .doesNotContain("b@example.org", "Food b", "Lunch b", "Phone b", "kb42")
                .doesNotContain("owner@example.org", "former-admin@example.org")
                // No token hash (md5 hex) of any link.
                .doesNotContainPattern("[0-9a-f]{32}");
        assertThat(out.strip().lines()).hasSize(1);
        assertThat(allRows().get("users")).isEqualTo(4);
    }

    @Test
    void theExportListsEveryIngestTokenOfTheAccountWithoutItsHash() throws Exception {
        // A revoked token that was never used, next to the seeded active and used one.
        sql("INSERT INTO ingest_token (user_id, token_hash, label, lang, zone_id, created_at, revoked_at)"
                + " VALUES (2, md5('ingest-old') || md5('4'), 'Old phone', 'it', 'America/Argentina/Buenos_Aires',"
                + " '2026-03-01T09:00:00Z', '2026-03-05T09:00:00Z')");

        ExecResult result = export("a@example.org");

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        JsonNode tokens = new ObjectMapper().readTree(result.getStdout()).path("ingest_tokens");
        assertThat(tokens).hasSize(2);
        JsonNode active = tokens.get(0);
        assertThat(active.path("label").asText()).isEqualTo("iPhone a");
        assertThat(active.path("lang").asText()).isEqualTo("es");
        assertThat(active.path("zone_id").asText()).isEqualTo("Europe/Rome");
        assertThat(active.path("created_at").isNull()).isFalse();
        assertThat(active.path("last_used_at").isNull()).isFalse();
        assertThat(active.path("revoked_at").isNull()).isTrue();
        JsonNode revoked = tokens.get(1);
        assertThat(revoked.path("label").asText()).isEqualTo("Old phone");
        assertThat(revoked.path("lang").asText()).isEqualTo("it");
        assertThat(revoked.path("zone_id").asText()).isEqualTo("America/Argentina/Buenos_Aires");
        assertThat(revoked.path("last_used_at").isNull()).isTrue();
        assertThat(revoked.path("revoked_at").isNull()).isFalse();
        assertThat(result.getStdout()).doesNotContain("token_hash", "iPhone b").doesNotContainPattern("[0-9a-f]{32}");
    }

    @Test
    void theExportOfAnUnknownEmailFailsAndPrintsNoDocument() throws Exception {
        ExecResult result = export("nobody@example.org");

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStdout()).isBlank();
        assertThat(result.getStderr()).contains("no account has that email");
    }

    @Test
    void theExportAlsoHoldsTheEntriesThePersonCausedThemselvesWithTheirDetail() throws Exception {
        sql("""
                INSERT INTO account_audit (actor_user_id, target_user_id, action, detail, created_at)
                VALUES (2, NULL, 'INVITATION_USED', 'invitation:11', now() - interval '2 days'),
                       (2, NULL, 'RESET_USED', NULL, now() - interval '1 day'),
                       (3, NULL, 'INVITATION_USED', 'invitation:12', now());
                """);

        JsonNode json = new ObjectMapper().readTree(export("a@example.org").getStdout());

        // The 3 entries by the administrator about A, plus the 2 A caused; none of B's.
        JsonNode audit = json.path("account_audit");
        assertThat(audit).hasSize(5);
        assertThat(audit.get(0).path("action").asText()).isEqualTo("INVITATION_USED");
        assertThat(audit.get(0).path("as_actor").asBoolean()).isTrue();
        // A reference, never a copy of a name: the export stays correct however the invitation's note changes.
        assertThat(audit.get(0).path("detail").asText()).isEqualTo("invitation:11");
        assertThat(audit.get(1).path("action").asText()).isEqualTo("RESET_USED");
        assertThat(audit.get(1).path("detail").isNull()).isTrue();
        for (int i = 2; i < 5; i++) {
            assertThat(audit.get(i).path("as_actor").asBoolean()).isFalse();
            assertThat(audit.get(i).path("detail").isNull()).isTrue();
        }
        assertThat(audit.toString()).doesNotContain("invitation:12");
    }

    @Test
    void theDeletionStillRemovesTheEntriesThePersonCausedAndKeepsOthers() throws Exception {
        sql("""
                INSERT INTO account_audit (actor_user_id, target_user_id, action, detail, created_at)
                VALUES (2, NULL, 'INVITATION_USED', 'invitation:11', now()),
                       (3, NULL, 'INVITATION_USED', 'invitation:12', now());
                """);

        ExecResult result = delete("a@example.org", "a@example.org");

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(result.getStderr()).contains("deleted account_audit (actions by this account): 1",
                "anonymised account_audit (actions on this account): 3");
        assertThat(count("SELECT COUNT(*) FROM account_audit WHERE detail = 'invitation:11'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM account_audit WHERE detail = 'invitation:12'")).isEqualTo(1);
    }

    @Test
    void erasingAnAccountLeavesNoNameInTheActivityLog() throws Exception {
        // The log keeps references only, so no name can outlive the account: what remains is ids and codes.
        sql("""
                INSERT INTO account_audit (actor_user_id, target_user_id, action, detail, created_at)
                VALUES (2, NULL, 'INVITATION_USED', 'invitation:11', now()),
                       (1, NULL, 'INVITATION_SHARED', 'invitation:11:WHATSAPP', now()),
                       (NULL, NULL, 'REQUEST_RECEIVED', 'request:5', now());
                """);

        ExecResult result = delete("a@example.org", "a@example.org");

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(count("SELECT COUNT(*) FROM account_audit WHERE actor_user_id = 2")).isZero();
        assertThat(count("SELECT COUNT(*) FROM account_audit WHERE detail IS NOT NULL"
                + " AND detail !~ '^(invitation|request):[0-9]+(:[A-Z]+)?$'")).isZero();
    }

    @Test
    void theDeletionRemovesEveryRowOfTheAccountAndNoRowOfAnotherAccount() throws Exception {
        Map<String, Long> bBefore = rowsOf(B, "b@example.org");
        Map<String, Long> ownerBefore = rowsOf(OWNER, "owner@example.org");
        long auditBefore = count("SELECT COUNT(*) FROM account_audit");
        long anonymousBefore = count("SELECT COUNT(*) FROM account_audit WHERE target_user_id IS NULL");

        ExecResult result = delete("a@example.org", "A@example.org");

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(result.getStderr()).contains("deleted transactions: 5", "deleted transaction_series: 1",
                "deleted categories: 2",
                "deleted category_budgets: 2", "deleted user_ai_settings: 1", "deleted persistent_logins: 1",
                "deleted account_token: 1", "deleted ingest_token: 1", "anonymised account_audit (actions on this account): 3",
                "deleted users: 1");
        assertThat(result.getStdout()).contains("Committed");
        assertThat(rowsOf(A, "a@example.org")).allSatisfy((table, rows) -> assertThat(rows).as(table).isZero());
        assertThat(rowsOf(B, "b@example.org")).isEqualTo(bBefore);
        assertThat(bBefore.get("transactions")).isEqualTo(5);
        assertThat(bBefore.get("transaction_series")).isEqualTo(1);
        assertThat(bBefore.get("ingest_token")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM transactions WHERE source = 'INGEST' AND user_id = " + B)).isEqualTo(1);
        // The owner's own log keeps its three entries about A, without pointing at A.
        assertThat(count("SELECT COUNT(*) FROM account_audit")).isEqualTo(auditBefore);
        assertThat(count("SELECT COUNT(*) FROM account_audit WHERE target_user_id IS NULL"))
                .isEqualTo(anonymousBefore + 3);
        assertThat(rowsOf(OWNER, "owner@example.org"))
                .containsEntry("users", 1L)
                .containsEntry("account_token", ownerBefore.get("account_token") - 1); // A's reset link
        assertThat(count("SELECT COUNT(*) FROM users")).isEqualTo(3);
    }

    @Test
    void theDeletionOfAFormerAdminRemovesTheSpentLinksItIssuedAndItsOwnActions() throws Exception {
        Map<String, Long> bBefore = rowsOf(B, "b@example.org");

        ExecResult result = delete("former-admin@example.org", "former-admin@example.org");

        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        assertThat(result.getStderr()).contains("deleted account_token: 2",
                "deleted account_audit (actions by this account): 1", "deleted users: 1");
        assertThat(rowsOf(FORMER_ADMIN, "former-admin@example.org"))
                .allSatisfy((table, rows) -> assertThat(rows).as(table).isZero());
        // B's financial data is untouched; only the used reset link and the log entry by that admin are gone.
        Map<String, Long> bAfter = rowsOf(B, "b@example.org");
        assertThat(bAfter).containsEntry("transactions", bBefore.get("transactions"))
                .containsEntry("categories", bBefore.get("categories"))
                .containsEntry("users", 1L)
                .containsEntry("account_token", bBefore.get("account_token") - 1)
                .containsEntry("account_audit", bBefore.get("account_audit") - 1);
    }

    @Test
    void theDeletionRefusesTheLastEnabledAdmin() throws Exception {
        Map<String, Long> before = allRows();

        ExecResult result = delete("owner@example.org", "owner@example.org");

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("last enabled admin");
        assertThat(allRows()).isEqualTo(before);
    }

    @Test
    void theDeletionRefusesAConfirmationThatIsAnotherEmail() throws Exception {
        Map<String, Long> before = allRows();

        ExecResult result = delete("a@example.org", "b@example.org");

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("confirm does not match email");
        assertThat(allRows()).isEqualTo(before);
    }

    @Test
    void theDeletionRefusesWithoutAConfirmation() throws Exception {
        Map<String, Long> before = allRows();

        ExecResult result = POSTGRES.execInContainer("sh", "-c",
                PSQL + " --set=email=a@example.org < /tmp/delete-user.sql");

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("-v confirm=");
        assertThat(allRows()).isEqualTo(before);
    }

    @Test
    void theDeletionRefusesAnUnknownEmail() throws Exception {
        Map<String, Long> before = allRows();

        ExecResult result = delete("nobody@example.org", "nobody@example.org");

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("no account has that email");
        assertThat(allRows()).isEqualTo(before);
    }

    @Test
    void theDeletionRefusesAnAdminWhoseIssuedLinkIsStillUsable() throws Exception {
        sql("INSERT INTO account_token (purpose, token_hash, user_id, created_by, created_at, expires_at) "
                + "VALUES ('INVITATION', md5('former-pending') || md5('1'), NULL, 4, now(), now() + interval '1 day')");
        Map<String, Long> before = allRows();

        ExecResult result = delete("former-admin@example.org", "former-admin@example.org");

        assertThat(result.getExitCode()).isNotZero();
        assertThat(result.getStderr()).contains("still usable");
        assertThat(allRows()).isEqualTo(before);
    }
}
