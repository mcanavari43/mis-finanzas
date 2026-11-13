package com.misfinanzas.expensetracker.migration;

import org.junit.jupiter.api.BeforeEach;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.ContactChannel;
import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountAuditRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.ContactRequestRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.PostgresContainerConfig;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The same portable-schema guarantees as {@link EnumMappingTest}, proven on a real
 * PostgreSQL. Skipped (not failed) when Docker is not available; run with
 * {@code ./mvnw verify} or {@code ./mvnw verify -Dgroups=postgres}.
 */
@Tag("postgres")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(PostgresContainerConfig.class)
@Transactional
class PortableSchemaPostgresIT {

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private UserRepository users;

    @Autowired
    private UserRepository userRepository;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "owner@example.com");
    }

    @Test
    void runsOnRealPostgresqlWithEveryMigrationApplied() {
        assertThat(jdbc.queryForObject("SELECT version()", String.class)).startsWith("PostgreSQL");

        MigrationInfo[] applied = flyway.info().applied();
        assertThat(applied).extracting(info -> info.getVersion().getVersion())
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17", "18",
                        "19");
        assertThat(Arrays.stream(applied).allMatch(info -> info.getState().isApplied())).isTrue();
    }

    @Test
    void transactionTypeIsVarcharGuardedByACheckConstraint() {
        assertThat(jdbc.queryForObject("""
                SELECT data_type FROM information_schema.columns
                WHERE table_name = 'transactions' AND column_name = 'type'
                """, String.class)).isEqualTo("character varying");

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO transactions (type, amount, currency, date, concept, user_id, created_at, updated_at)
                VALUES ('BOGUS', 1.00, 'EUR', DATE '2026-06-01', 'x', ?, now(), now())
                """, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transactions_type");
    }

    @Test
    void everyEnumValueRoundTripsAndJpqlLiteralsFilter() {
        Category groceries = categories.save(new Category(userId, "Supermercado", "supermercado"));
        Long expenseId = transactions.save(new Transaction(userId, TransactionType.EXPENSE, new BigDecimal("40.00"),
                "EUR", LocalDate.of(2026, 6, 10), "Mercadona", groceries)).getId();
        Long incomeId = transactions.save(new Transaction(userId, TransactionType.INCOME, new BigDecimal("900.00"),
                "EUR", LocalDate.of(2026, 6, 11), "Salary", null)).getId();
        entityManager.flush();

        assertThat(jdbc.queryForObject("SELECT type FROM transactions WHERE id = ?", String.class, expenseId))
                .isEqualTo("EXPENSE");
        assertThat(jdbc.queryForObject("SELECT type FROM transactions WHERE id = ?", String.class, incomeId))
                .isEqualTo("INCOME");
        assertThat(transactions.findByIdAndUserId(incomeId, userId).orElseThrow().getType()).isEqualTo(TransactionType.INCOME);

        var breakdown = transactions.sumAmountByCategoryAndPeriod(
                userId, "EUR", LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));
        assertThat(breakdown).hasSize(1);
        assertThat(breakdown.get(0).getTotal()).isEqualByComparingTo("40.00");
    }

    @Test
    void usersRoundTripThroughJpa() {
        users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.ADMIN, Instant.parse("2026-10-08T10:00:00Z")));

        assertThat(users.findByEmail("ana@example.com").orElseThrow().getRole()).isEqualTo(UserRole.ADMIN);
    }

    // One violation per test: PostgreSQL aborts the surrounding transaction on the first error.
    @Test
    void usersEmailIsUnique() {
        users.saveAndFlush(new User("ana@example.com", "$2a$hash", UserRole.USER, Instant.parse("2026-10-08T10:00:00Z")));

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO users (email, password_hash, role, enabled, created_at)
                VALUES ('ana@example.com', 'h', 'USER', TRUE, now())
                """))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_users_email");
    }

    @Test
    void usersRoleIsGuardedByACheckConstraint() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO users (email, password_hash, role, enabled, created_at)
                VALUES ('x@example.com', 'h', 'ROOT', TRUE, now())
                """))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_users_role");
    }

    // ---------- V5 tenant ownership on a real PostgreSQL (one violation per test) ----------

    private long secondUserId() {
        return Owners.create(userRepository, "second@example.com");
    }

    private long categoryOf(long owner, String key) {
        jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES (?, ?, ?)", key, key, owner);
        return jdbc.queryForObject("SELECT id FROM categories WHERE user_id = ? AND normalized_key = ?", Long.class,
                owner, key);
    }

    @Test
    void aTransactionMayReferenceACategoryOfItsOwnUser() {
        long category = categoryOf(userId, "food");

        jdbc.update("""
                INSERT INTO transactions (type, amount, currency, date, concept, category_id, user_id, created_at,
                                          updated_at)
                VALUES ('EXPENSE', 1.00, 'EUR', DATE '2026-06-01', 'x', ?, ?, now(), now())
                """, category, userId);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE user_id = ?", Integer.class, userId))
                .isEqualTo(1);
    }

    @Test
    void aTransactionCannotReferenceAnotherUsersCategory() {
        long theirCategory = categoryOf(secondUserId(), "food");

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO transactions (type, amount, currency, date, concept, category_id, user_id, created_at,
                                          updated_at)
                VALUES ('EXPENSE', 1.00, 'EUR', DATE '2026-06-01', 'x', ?, ?, now(), now())
                """, theirCategory, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_transactions_category_owner");
    }

    @Test
    void aBudgetCannotReferenceAnotherUsersCategory() {
        long theirCategory = categoryOf(secondUserId(), "food");

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id)
                VALUES (?, 'EUR', DATE '2026-06-01', 10, ?)
                """, theirCategory, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_category_budgets_category_owner");
    }

    @Test
    void theSameCategoryNameIsAllowedForDifferentUsers() {
        categoryOf(userId, "food");
        categoryOf(secondUserId(), "food");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE normalized_key = 'food'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void aCategoryNameIsUniquePerUser() {
        categoryOf(userId, "food");

        assertThatThrownBy(() -> categoryOf(userId, "food"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_categories_user_key");
    }

    @Test
    void budgetsAreUniquePerUserCategoryCurrencyAndMonth() {
        long category = categoryOf(userId, "food");
        jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id)"
                + " VALUES (?, 'EUR', DATE '2026-06-01', 10, ?)", category, userId);
        jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id)"
                + " VALUES (?, 'EUR', DATE '2026-07-01', 20, ?)", category, userId);

        assertThatThrownBy(() -> jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from,"
                + " monthly_limit, user_id) VALUES (?, 'EUR', DATE '2026-06-01', 30, ?)", category, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_category_budgets_user_category_currency_month");
    }

    @Test
    void aBudgetVersionMayHaveNoLimitButNeverAZeroOrNegativeOne() {
        long category = categoryOf(userId, "food");
        jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from, monthly_limit, user_id)"
                + " VALUES (?, 'EUR', DATE '2026-06-01', NULL, ?)", category, userId);

        assertThatThrownBy(() -> jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from,"
                + " monthly_limit, user_id) VALUES (?, 'EUR', DATE '2026-07-01', 0, ?)", category, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_category_budgets_positive_limit");
    }

    @Test
    void aBudgetVersionStartsOnTheFirstDayOfAMonth() {
        long category = categoryOf(userId, "food");

        assertThatThrownBy(() -> jdbc.update("INSERT INTO category_budgets (category_id, currency, effective_from,"
                + " monthly_limit, user_id) VALUES (?, 'EUR', DATE '2026-06-15', 10, ?)", category, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_category_budgets_month_start");
    }

    // ---------- V9 category colour slots on a real PostgreSQL ----------

    @Test
    void categoryColorSlotIsASmallintThatDefaultsToOne() {
        long category = categoryOf(userId, "colour-default");

        assertThat(jdbc.queryForObject("""
                SELECT data_type FROM information_schema.columns
                WHERE table_name = 'categories' AND column_name = 'color_slot'
                """, String.class)).isEqualTo("smallint");
        assertThat(jdbc.queryForObject("SELECT color_slot FROM categories WHERE id = ?", Integer.class, category))
                .isEqualTo(1);
    }

    @Test
    void categoryColorSlotAboveTwelveIsRejected() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id,"
                + " color_slot) VALUES ('High', 'high', ?, 13)", userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_categories_color_slot");
    }

    @Test
    void categoryColorSlotBelowOneIsRejected() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO categories (display_name, normalized_key, user_id,"
                + " color_slot) VALUES ('Low', 'low', ?, 0)", userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_categories_color_slot");
    }

    /** The V9 backfill statement itself, run again on PostgreSQL: per user, id order, cycling 1..12. */
    @Test
    void theV9BackfillCyclesPerUserInIdOrder() throws Exception {
        long other = Owners.create(userRepository, "colour-other@example.com");
        for (int i = 1; i <= 13; i++) {
            categoryOf(userId, "colour-a" + i);
            if (i == 2) {
                categoryOf(other, "colour-b" + i);
            }
        }
        String migration = new String(getClass().getResourceAsStream(
                "/db/migration/V9__category_color_slot.sql").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        String backfill = java.util.Arrays.stream(migration.split(";"))
                .map(String::strip)
                .map(statement -> statement.replaceAll("(?m)^--.*$", "").strip())
                .filter(statement -> statement.startsWith("UPDATE categories"))
                .findFirst().orElseThrow();

        jdbc.update(backfill);

        assertThat(jdbc.queryForList("SELECT color_slot FROM categories WHERE user_id = ? ORDER BY id", Integer.class,
                userId)).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 1);
        assertThat(jdbc.queryForList("SELECT color_slot FROM categories WHERE user_id = ? ORDER BY id", Integer.class,
                other)).containsExactly(1);
    }

    // ---------- V14 transaction series on a real PostgreSQL ----------

    private long seriesOf(long owner) {
        jdbc.update("""
                INSERT INTO transaction_series (user_id, kind, total_amount, installment_count, start_date, created_at)
                VALUES (?, 'INSTALLMENT', 100.00, 3, DATE '2026-06-10', now())
                """, owner);
        return jdbc.queryForObject("SELECT MAX(id) FROM transaction_series WHERE user_id = ?", Long.class, owner);
    }

    private void insertInstallment(long owner, long series, int number) {
        jdbc.update("""
                INSERT INTO transactions (type, amount, currency, date, concept, user_id, series_id,
                                          installment_number, created_at, updated_at)
                VALUES ('EXPENSE', 33.33, 'EUR', DATE '2026-06-10', 'TV', ?, ?, ?, now(), now())
                """, owner, series, number);
    }

    @Test
    void aTransactionMayJoinASeriesOfItsOwnUser() {
        long series = seriesOf(userId);

        insertInstallment(userId, series, 1);
        insertInstallment(userId, series, 2);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE series_id = ?", Integer.class, series))
                .isEqualTo(2);
    }

    @Test
    void aTransactionCannotJoinAnotherUsersSeries() {
        long theirSeries = seriesOf(secondUserId());

        assertThatThrownBy(() -> insertInstallment(userId, theirSeries, 1))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_transactions_series_owner");
    }

    @Test
    void anInstallmentPositionIsUniqueWithinItsSeries() {
        long series = seriesOf(userId);
        insertInstallment(userId, series, 1);

        assertThatThrownBy(() -> insertInstallment(userId, series, 1))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_transactions_series_installment");
    }

    @Test
    void anUnknownSeriesKindIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO transaction_series (user_id, kind, total_amount, installment_count, start_date, created_at)
                VALUES (?, 'BOGUS', 100.00, 3, DATE '2026-06-10', now())
                """, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transaction_series_kind");
    }

    @Test
    void everyFinancialRowMustHaveAnOwner() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO categories (display_name, normalized_key) VALUES ('NoOwner', 'noowner')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void usersToneDefaultsToNormalAndIsGuardedByACheck() {
        assertThat(jdbc.queryForObject("SELECT tone FROM users WHERE id = ?", String.class, userId))
                .isEqualTo("normal");

        assertThatThrownBy(() -> jdbc.update("UPDATE users SET tone = 'furious' WHERE id = ?", userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_users_tone");
    }

    // ---------- V6 user_ai_settings on a real PostgreSQL ----------

    private static final String AI_SETTINGS = "INSERT INTO user_ai_settings (user_id, provider, api_key_ciphertext,"
            + " key_hint, updated_at) VALUES (?, ?, 'v1:x', 'abcd', now())";

    @Test
    void bothAiProvidersAreAccepted() {
        jdbc.update(AI_SETTINGS, userId, "GEMINI");

        assertThat(jdbc.queryForObject("SELECT provider FROM user_ai_settings WHERE user_id = ?", String.class,
                userId)).isEqualTo("GEMINI");
    }

    @Test
    void anUnknownAiProviderIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update(AI_SETTINGS, userId, "CLAUDE"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_user_ai_settings_provider");
    }

    @Test
    void aUserHasAtMostOneAiSettingsRow() {
        jdbc.update(AI_SETTINGS, userId, "OPENROUTER");

        assertThatThrownBy(() -> jdbc.update(AI_SETTINGS, userId, "GEMINI"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aiSettingsMustBelongToAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(AI_SETTINGS, 987654321L, "GEMINI"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_user_ai_settings_user");
    }

    @Test
    void deletingTheUserDeletesTheStoredAiKey() {
        long other = secondUserId();
        jdbc.update(AI_SETTINGS, other, "OPENROUTER");

        jdbc.update("DELETE FROM users WHERE id = ?", other);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_ai_settings WHERE user_id = ?", Integer.class,
                other)).isZero();
    }

    // ---------- V7 account_token on a real PostgreSQL ----------

    private static final String ACCOUNT_TOKEN = "INSERT INTO account_token (purpose, token_hash, user_id, created_by,"
            + " created_at, expires_at) VALUES (?, ?, ?, ?, now(), now())";

    @Test
    void anInvitationHasNoTargetUserAndAResetHasOne() {
        jdbc.update(ACCOUNT_TOKEN, "INVITATION", "h1", null, userId);
        jdbc.update(ACCOUNT_TOKEN, "PASSWORD_RESET", "h2", userId, userId);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_token", Integer.class)).isEqualTo(2);
    }

    @Test
    void anUnknownTokenPurposeIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_TOKEN, "SIGNUP", "h1", null, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_account_token_purpose");
    }

    @Test
    void anInvitationWithATargetUserIsRejected() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_TOKEN, "INVITATION", "h1", userId, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_account_token_target");
    }

    @Test
    void aResetWithoutATargetUserIsRejected() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_TOKEN, "PASSWORD_RESET", "h1", null, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_account_token_target");
    }

    @Test
    void aTokenHashIsUnique() {
        jdbc.update(ACCOUNT_TOKEN, "INVITATION", "same", null, userId);

        assertThatThrownBy(() -> jdbc.update(ACCOUNT_TOKEN, "INVITATION", "same", null, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_account_token_hash");
    }

    @Test
    void aTokenCreatorMustBeAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_TOKEN, "INVITATION", "h1", null, 987654321L))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_account_token_creator");
    }

    @Test
    void aTokenTargetMustBeAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_TOKEN, "PASSWORD_RESET", "h1", 987654321L, userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_account_token_user");
    }

    @Test
    void aMixedCaseEmailIsRejectedByTheLowercaseCheck() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO users (email, password_hash, role, enabled, created_at)
                VALUES ('Mixed@Example.com', 'h', 'USER', TRUE, now())
                """))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_users_email_lowercase");
    }

    @Test
    void anEmailCannotBeUpdatedToMixedCase() {
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET email = upper(email) WHERE id = ?", userId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_users_email_lowercase");
    }

    // ---------- V8 account_audit on a real PostgreSQL ----------

    private static final String ACCOUNT_AUDIT = "INSERT INTO account_audit (actor_user_id, target_user_id, action,"
            + " created_at) VALUES (?, ?, ?, now())";

    @Test
    void everyAuditedActionIsAccepted() {
        for (String action : new String[] {"INVITATION_ISSUED", "INVITATION_REVOKED", "RESET_ISSUED", "RESET_REVOKED",
                "USER_ENABLED", "USER_DISABLED", "INVITATION_USED", "RESET_USED", "REQUEST_RECEIVED",
                "INVITATION_SHARED", "RESET_REQUESTED", "RESET_EMAIL_SENT"}) {
            jdbc.update(ACCOUNT_AUDIT, userId, userId, action);
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_audit", Integer.class)).isEqualTo(12);
    }

    // ---------- V12 account_audit.detail and the nullable actor ----------

    private static final String ACCOUNT_AUDIT_DETAIL = "INSERT INTO account_audit (actor_user_id, target_user_id,"
            + " action, detail, created_at) VALUES (?, ?, ?, ?, now())";

    @Test
    void anAnonymousEventHasNoActorAndKeepsItsDetail() {
        jdbc.update(ACCOUNT_AUDIT_DETAIL, null, null, "REQUEST_RECEIVED", "Lucía");

        assertThat(jdbc.queryForObject("SELECT actor_user_id IS NULL AND detail = 'Lucía' FROM account_audit",
                Boolean.class)).isTrue();
    }

    // One rejected statement per test: PostgreSQL aborts the test transaction after the first error (25P02).
    @Test
    void anAuditDetailLongerThan200CharactersIsRejected() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_AUDIT_DETAIL, userId, null, "INVITATION_ISSUED",
                "d".repeat(201))).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anUnknownAuditActionIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_AUDIT, userId, userId, "PASSWORD_CHANGED"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_account_audit_action");
    }

    // One violation per test: PostgreSQL aborts the test transaction after the first error.
    @Test
    void anAuditActorMustBeAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_AUDIT, 987654321L, userId, "USER_DISABLED"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_account_audit_actor");
    }

    @Test
    void anAuditTargetMustBeAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(ACCOUNT_AUDIT, userId, 987654321L, "USER_DISABLED"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_account_audit_target");
    }

    @Test
    void theActivitySearchRunsOnPostgresqlWithEscapedWildcards(@Autowired AccountAuditRepository audit) {
        jdbc.update(ACCOUNT_AUDIT, userId, userId, "USER_DISABLED");
        var page = org.springframework.data.domain.PageRequest.of(0, 50);

        assertThat(audit.searchByUserId(userId, page)).hasSize(1);
        assertThat(audit.searchByEmail("%owner@%", page)).hasSize(1);
        assertThat(audit.searchByEmail("%!%%", page)).isEmpty(); // an escaped percent is literal
        assertThat(audit.searchByEmail("%!_%", page)).isEmpty();
    }

    @Test
    void usersHaveANullablePasswordResetByAdminMarker() {
        assertThat(jdbc.queryForObject("SELECT password_reset_by_admin_at IS NULL FROM users WHERE id = ?",
                Boolean.class, userId)).isTrue();
    }

    // ---------- V10 contact_request on a real PostgreSQL ----------

    @Test
    void everyContactMethodIsAcceptedAndARequestStartsOpen() {
        for (String method : new String[] {"NONE", "SPREADSHEET", "BANK_APP", "OTHER_APP", "PAPER"}) {
            jdbc.update(ContactRequestMigrationTest.INSERT, "Ana", "ana@example.com", method, null, null, "y", "es");
        }

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contact_request WHERE handled_at IS NULL",
                Integer.class)).isEqualTo(5);
    }

    // One rejected insert per test: on PostgreSQL a failed statement aborts the test transaction (25P02),
    // so a second insert in the same test would never reach its check constraint.
    @Test
    void contactMethodsAreAListInOneColumnAndTheSingleMethodColumnIsGone() {
        jdbc.update(ContactRequestMigrationTest.INSERT, "Ana", "x", "SPREADSHEET,BANK_APP,PAPER", null, null, "y",
                "es");

        assertThat(jdbc.queryForObject("SELECT current_methods FROM contact_request", String.class))
                .isEqualTo("SPREADSHEET,BANK_APP,PAPER");
        assertThat(jdbc.queryForList("SELECT column_name FROM information_schema.columns"
                + " WHERE table_name = 'contact_request' AND column_name = 'current_method'", String.class))
                .isEmpty();
    }

    @Test
    void anUnknownLanguageIsRejectedByTheCheck() {
        assertThatThrownBy(() -> jdbc.update(ContactRequestMigrationTest.INSERT, "Ana", "x", "NONE", null, null,
                "y", "fr")).hasMessageContaining("ck_contact_request_locale");
    }

    // ---------- V11 contact_request.contact_channel ----------

    @Test
    void aContactRequestStartsWithoutAChannelAndBothChannelsAreAccepted() {
        jdbc.update(ContactRequestMigrationTest.INSERT, "Ana", "WhatsApp", "NONE", null, null, "y", "es");

        assertThat(jdbc.queryForObject("SELECT contact_channel IS NULL FROM contact_request", Boolean.class))
                .isTrue();
        jdbc.update(ContactRequestMigrationTest.SET_CHANNEL, "WHATSAPP");
        jdbc.update(ContactRequestMigrationTest.SET_CHANNEL, "EMAIL");
        assertThat(jdbc.queryForObject("SELECT contact_channel FROM contact_request", String.class))
                .isEqualTo("EMAIL");
    }

    // Exactly one rejected statement here: see the note on the V10 checks above (25P02).
    @Test
    void anUnknownContactChannelIsRejectedByTheCheck() {
        jdbc.update(ContactRequestMigrationTest.INSERT, "Ana", "x", "NONE", null, null, "y", "es");

        assertThatThrownBy(() -> jdbc.update(ContactRequestMigrationTest.SET_CHANNEL, "SMS"))
                .hasMessageContaining("ck_contact_request_channel");
    }

    @Test
    void contactRequestTextsAreBoundedByTheirColumns() {
        jdbc.update(ContactRequestMigrationTest.INSERT, "n".repeat(100), "c".repeat(200), "OTHER_APP",
                "o".repeat(100), "f".repeat(2000), "w".repeat(2000), "it");

        assertThatThrownBy(() -> jdbc.update(ContactRequestMigrationTest.INSERT, "Ana", "x", "NONE", null, null,
                "w".repeat(2001), "es")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingAnInvitationDropsItsLinkFromTheContactRequest() {
        jdbc.update("INSERT INTO account_token (purpose, token_hash, created_by, created_at, expires_at)"
                + " VALUES ('INVITATION', 'contact-request-hash', ?, NOW(), NOW())", userId);
        long invitation = jdbc.queryForObject("SELECT id FROM account_token WHERE token_hash = 'contact-request-hash'",
                Long.class);
        jdbc.update(ContactRequestMigrationTest.INSERT, "Ana", "x", "NONE", null, null, "y", "es");
        jdbc.update("UPDATE contact_request SET invitation_id = ?", invitation);

        jdbc.update("DELETE FROM account_token WHERE id = ?", invitation);

        assertThat(jdbc.queryForObject("SELECT invitation_id IS NULL FROM contact_request", Boolean.class)).isTrue();
    }

    @Test
    void contactRequestsRoundTripThroughJpaNewestFirst(@Autowired ContactRequestRepository requests) {
        Instant earlier = Instant.parse("2026-10-13T08:00:00Z");
        requests.save(new ContactRequest("Ana", "ana@example.com", ContactChannel.EMAIL, Set.of(ContactMethod.OTHER_APP), "Fintonic", null, "y",
                "es", earlier));
        requests.save(new ContactRequest("Ben", "+39 333", ContactChannel.EMAIL, Set.of(ContactMethod.NONE), null, null, "z", "it",
                earlier.plusSeconds(60)));
        entityManager.flush();
        entityManager.clear();

        assertThat(requests.findTop200ByOrderByCreatedAtDescIdDesc()).extracting(ContactRequest::getName)
                .containsExactly("Ben", "Ana");
        assertThat(requests.findTop200ByOrderByCreatedAtDescIdDesc()).extracting(ContactRequest::getContactChannel)
                .containsExactly(ContactChannel.EMAIL, ContactChannel.EMAIL);
        assertThat(requests.findTop200ByOrderByCreatedAtDescIdDesc()).extracting(ContactRequest::getCurrentMethods)
                .containsExactly(java.util.EnumSet.of(ContactMethod.NONE), java.util.EnumSet.of(ContactMethod.OTHER_APP));
        assertThat(requests.countOpen()).isEqualTo(2);
    }

    // ---------- V18 ingest tokens and transaction review/source on a real PostgreSQL ----------

    private static final String INGEST_TOKEN = "INSERT INTO ingest_token (user_id, token_hash, label, lang, zone_id,"
            + " created_at) VALUES (?, ?, 'iPhone', ?, 'Europe/Rome', now())";

    private static final String INGESTED = "INSERT INTO transactions (type, amount, currency, date, concept, user_id,"
            + " source, ingest_key, ingest_merchant, created_at, updated_at)"
            + " VALUES ('EXPENSE', 1.00, 'EUR', DATE '2026-06-01', 'x', ?, ?, ?, ?, now(), now())";

    @Test
    void aTransactionDefaultsToManualUnflaggedWithoutIngestFields() {
        jdbc.update("""
                INSERT INTO transactions (type, amount, currency, date, concept, user_id, created_at, updated_at)
                VALUES ('EXPENSE', 1.00, 'EUR', DATE '2026-06-01', 'x', ?, now(), now())
                """, userId);

        assertThat(jdbc.queryForObject("""
                SELECT source = 'MANUAL' AND needs_review = FALSE AND ingest_key IS NULL AND ingest_merchant IS NULL
                FROM transactions WHERE user_id = ?
                """, Boolean.class, userId)).isTrue();
    }

    @Test
    void aTransactionSourceOutsideTheListIsRejected() {
        assertThatThrownBy(() -> jdbc.update(INGESTED, userId, "BOGUS", null, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transactions_source");
    }

    @Test
    void aManualTransactionCannotCarryAnIngestKey() {
        assertThatThrownBy(() -> jdbc.update(INGESTED, userId, "MANUAL", "key", null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transactions_ingest_fields");
    }

    @Test
    void aManualTransactionCannotCarryAnIngestMerchant() {
        assertThatThrownBy(() -> jdbc.update(INGESTED, userId, "MANUAL", null, "mercadona"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_transactions_ingest_fields");
    }

    @Test
    void anIngestKeyIsUniquePerUserButNotAcrossUsers() {
        jdbc.update(INGESTED, userId, "INGEST", "same", "m");
        jdbc.update(INGESTED, secondUserId(), "INGEST", "same", "m");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE ingest_key = 'same'", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void aRepeatedIngestKeyOfOneUserIsRejected() {
        jdbc.update(INGESTED, userId, "INGEST", "same", "m");

        assertThatThrownBy(() -> jdbc.update(INGESTED, userId, "INGEST", "same", "m"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_transactions_user_ingest_key");
    }

    @Test
    void manyTransactionsOfOneUserMayHaveNoIngestKey() {
        jdbc.update(INGESTED, userId, "INGEST", null, null);
        jdbc.update(INGESTED, userId, "INGEST", null, null);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE ingest_key IS NULL", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void anIngestTokenLanguageOutsideEsAndItIsRejected() {
        assertThatThrownBy(() -> jdbc.update(INGEST_TOKEN, userId, "h1", "fr"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_ingest_token_lang");
    }

    @Test
    void anIngestTokenHashIsUnique() {
        jdbc.update(INGEST_TOKEN, userId, "same", "es");

        assertThatThrownBy(() -> jdbc.update(INGEST_TOKEN, userId, "same", "it"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_ingest_token_hash");
    }

    @Test
    void anIngestTokenMustBelongToAnExistingUser() {
        assertThatThrownBy(() -> jdbc.update(INGEST_TOKEN, 987654321L, "h1", "es"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_ingest_token_user");
    }

    @Test
    void deletingTheUserDeletesTheirIngestTokens() {
        long other = secondUserId();
        jdbc.update(INGEST_TOKEN, other, "gone", "es");
        jdbc.update(INGEST_TOKEN, userId, "kept", "it");

        jdbc.update("DELETE FROM users WHERE id = ?", other);

        assertThat(jdbc.queryForList("SELECT token_hash FROM ingest_token", String.class)).containsExactly("kept");
    }

    @Test
    void ingestTokenTimestampsRoundTripWithTheirInstant() {
        jdbc.update("INSERT INTO ingest_token (user_id, token_hash, label, lang, zone_id, created_at, last_used_at)"
                + " VALUES (?, 'h1', 'iPhone', 'es', 'Europe/Rome', TIMESTAMP WITH TIME ZONE '2026-10-27 10:15:30.123456+00',"
                + " TIMESTAMP WITH TIME ZONE '2026-10-27 11:00:00+00')", userId);

        assertThat(jdbc.queryForObject("SELECT created_at FROM ingest_token", java.sql.Timestamp.class).toInstant())
                .isEqualTo(Instant.parse("2026-10-27T10:15:30.123456Z"));
        assertThat(jdbc.queryForObject("SELECT data_type FROM information_schema.columns"
                + " WHERE table_name = 'ingest_token' AND column_name = 'revoked_at'", String.class))
                .isEqualTo("timestamp with time zone");
    }
}
