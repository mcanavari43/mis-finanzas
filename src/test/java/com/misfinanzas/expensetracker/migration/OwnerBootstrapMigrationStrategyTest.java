package com.misfinanzas.expensetracker.migration;

import com.misfinanzas.expensetracker.config.OwnerBootstrapMigrationStrategy;
import com.misfinanzas.expensetracker.config.UserBootstrap;
import com.misfinanzas.expensetracker.service.DefaultCategories;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The strategy runs the migrations and then creates the first account: the
 * admin from the environment (normal profiles) or the demo user (demo
 * profile), only into an empty table. Each test gets its own in-memory H2.
 */
@ExtendWith(OutputCaptureExtension.class)
class OwnerBootstrapMigrationStrategyTest {

    private static final String PASSWORD = "correct-horse-battery";
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);

    private record Db(Flyway flyway, JdbcTemplate jdbc) {
    }

    private Db freshDatabase() {
        String url = "jdbc:h2:mem:bootstrap-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        return new Db(Flyway.configure().dataSource(dataSource).load(), new JdbcTemplate(dataSource));
    }

    /** A database left by the previous release: migrated to V4, with the three tables holding rows. */
    private Db databaseAtV4WithData() {
        Db db = freshDatabase();
        Flyway.configure().configuration(db.flyway().getConfiguration()).target("4").load().migrate();
        db.jdbc().update("INSERT INTO categories (display_name, normalized_key) VALUES ('Food', 'food')");
        db.jdbc().update("INSERT INTO categories (display_name, normalized_key) VALUES ('Fun', 'fun')");
        db.jdbc().update("INSERT INTO transactions (type, amount, currency, date, concept, category_id, created_at,"
                + " updated_at) VALUES ('EXPENSE', 12.50, 'EUR', DATE '2026-01-05', 'Lunch', 1, NOW(), NOW())");
        db.jdbc().update("INSERT INTO transactions (type, amount, currency, date, concept, category_id, created_at,"
                + " updated_at) VALUES ('INCOME', 900.00, 'EUR', DATE '2026-01-01', 'Salary', NULL, NOW(), NOW())");
        db.jdbc().update("INSERT INTO category_budgets (category_id, currency, monthly_limit) VALUES (2, 'EUR', 50)");
        return db;
    }

    private static int count(Db db, String table) {
        return db.jdbc().queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private static int countOwnedBy(Db db, String table, long userId) {
        return db.jdbc().queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", Integer.class, userId);
    }

    private OwnerBootstrapMigrationStrategy strategy(String email, String password, boolean demo) {
        return new OwnerBootstrapMigrationStrategy(new UserBootstrap(email, password, demo, encoder,
                PinnedClockConfig.clockAt(PinnedClockConfig.TODAY)));
    }

    private static List<Map<String, Object>> users(Db db) {
        return db.jdbc().queryForList("SELECT email, password_hash, role, enabled FROM users ORDER BY id");
    }

    @Test
    void anEmptyDatabaseWithTheEnvironmentGetsAnAdmin() {
        Db db = freshDatabase();

        strategy("  Owner@Example.com ", PASSWORD, false).migrate(db.flyway());

        List<Map<String, Object>> users = users(db);
        assertThat(users).hasSize(1);
        assertThat(users.get(0)).containsEntry("email", "owner@example.com").containsEntry("role", "ADMIN")
                .containsEntry("enabled", true);
        assertThat(encoder.matches(PASSWORD, (String) users.get(0).get("password_hash"))).isTrue();
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM transactions", Integer.class)).isZero(); // migrated too
    }

    private static List<String> categoryNames(Db db, String email) {
        return db.jdbc().queryForList("SELECT c.display_name FROM categories c JOIN users u ON u.id = c.user_id"
                + " WHERE u.email = ? ORDER BY c.id", String.class, email);
    }

    @Test
    void theFirstAdminGetsTheSpanishDefaultCategories() {
        Db db = freshDatabase();

        strategy("owner@example.com", PASSWORD, false).migrate(db.flyway());

        assertThat(categoryNames(db, "owner@example.com"))
                .isEqualTo(DefaultCategories.namesFor(Locale.forLanguageTag("es")));
        assertThat(db.jdbc().queryForList("SELECT normalized_key FROM categories ORDER BY id", String.class))
                .contains("vivienda", "educacion", "otros");
        assertThat(db.jdbc().queryForList("SELECT color_slot FROM categories ORDER BY id", Integer.class))
                .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
    }

    @Test
    void aRestartDoesNotSeedTheAdminAgain() {
        Db db = freshDatabase();
        strategy("owner@example.com", PASSWORD, false).migrate(db.flyway());
        db.jdbc().update("DELETE FROM categories WHERE normalized_key = 'ocio'");

        strategy("owner@example.com", PASSWORD, false).migrate(db.flyway());

        assertThat(categoryNames(db, "owner@example.com")).hasSize(11).doesNotContain("Ocio");
    }

    @Test
    void anAdminAdoptingLegacyDataKeepsOnlyThoseCategories() {
        Db db = databaseAtV4WithData();

        strategy("owner@example.com", PASSWORD, false).migrate(db.flyway());

        assertThat(categoryNames(db, "owner@example.com")).containsExactly("Food", "Fun");
    }

    @Test
    void theDemoUserGetsNoDefaultCategories() {
        Db db = freshDatabase();

        strategy("", "", true).migrate(db.flyway());

        assertThat(count(db, "categories")).isZero();
    }

    @Test
    void existingUsersMakeTheEnvironmentIrrelevant() {
        Db db = freshDatabase();
        strategy("first@example.com", PASSWORD, false).migrate(db.flyway());

        strategy("second@example.com", "another-long-password", false).migrate(db.flyway());

        assertThat(users(db)).hasSize(1).first().satisfies(user -> assertThat(user).containsEntry("email", "first@example.com"));
    }

    @Test
    void withoutTheEnvironmentNoUserIsCreatedAndStartupContinues() {
        Db db = freshDatabase();

        strategy("", "", false).migrate(db.flyway());

        assertThat(users(db)).isEmpty();
        assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM flyway_schema_history", Integer.class)).isPositive();
    }

    @Test
    void anIncompleteEnvironmentCreatesNothing() {
        Db onlyEmail = freshDatabase();
        Db onlyPassword = freshDatabase();

        strategy("owner@example.com", "", false).migrate(onlyEmail.flyway());
        strategy("", PASSWORD, false).migrate(onlyPassword.flyway());

        assertThat(users(onlyEmail)).isEmpty();
        assertThat(users(onlyPassword)).isEmpty();
    }

    @Test
    void aPasswordBreakingThePolicyFailsStartupWithoutEchoingIt() {
        Db db = freshDatabase();

        assertThatThrownBy(() -> strategy("owner@example.com", "short", false).migrate(db.flyway()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_ADMIN_PASSWORD")
                .hasMessageNotContaining("short");
        assertThat(users(db)).isEmpty();
    }

    @Test
    void anInvalidEmailFailsStartup() {
        Db db = freshDatabase();

        assertThatThrownBy(() -> strategy("not-an-email", PASSWORD, false).migrate(db.flyway()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_ADMIN_EMAIL");
        assertThat(users(db)).isEmpty();
    }

    /** The sign-in field is type=email and registration wants name@domain.tld: anything else could never sign in. */
    @ParameterizedTest
    @ValueSource(strings = {"mcanavari43", "owner@localhost", "owner@@example.com", "owner @example.com"})
    void anAdminEmailThatCouldNeverSignInFailsStartupNamingTheVariable(String email) {
        Db db = freshDatabase();

        assertThatThrownBy(() -> strictStrategy(email, PASSWORD).migrate(db.flyway()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_ADMIN_EMAIL")
                .hasMessageContaining("name@example.com")
                .hasMessageNotContaining(PASSWORD);
        assertThat(users(db)).isEmpty();
    }

    @Test
    void theDemoProfileCreatesTheDemoUserAndIgnoresTheAdminEnvironment() {
        Db db = freshDatabase();

        strategy("owner@example.com", PASSWORD, true).migrate(db.flyway());

        List<Map<String, Object>> users = users(db);
        assertThat(users).hasSize(1);
        assertThat(users.get(0)).containsEntry("email", UserBootstrap.DEMO_EMAIL).containsEntry("role", "USER")
                .containsEntry("enabled", true);
        assertThat(encoder.matches(PASSWORD, (String) users.get(0).get("password_hash"))).isFalse();
    }

    @Test
    void theDemoUserIsCreatedOnceAcrossRestartsAndAlsoNextToOtherUsers() {
        Db db = freshDatabase();
        strategy("", "", true).migrate(db.flyway());
        strategy("", "", true).migrate(db.flyway());
        assertThat(users(db)).hasSize(1);

        Db other = freshDatabase();
        strategy("owner@example.com", PASSWORD, false).migrate(other.flyway());
        strategy("", "", true).migrate(other.flyway());
        assertThat(users(other)).extracting(user -> user.get("email"))
                .containsExactly("owner@example.com", UserBootstrap.DEMO_EMAIL);
    }

    @Test
    void aDatabaseHoldingOnlyTheDemoUserStillGetsItsAdmin() {
        Db db = freshDatabase();
        strategy("", "", true).migrate(db.flyway()); // leaves just the demo row, e.g. a profile switch

        strategy("owner@example.com", PASSWORD, false).migrate(db.flyway());

        assertThat(users(db)).extracting(user -> user.get("email"))
                .containsExactly(UserBootstrap.DEMO_EMAIL, "owner@example.com");
        assertThat(users(db).get(1)).containsEntry("role", "ADMIN");
    }

    @Test
    void settingTheAdminVariablesWhenAccountsExistWarnsWithoutLeakingValues(CapturedOutput output) {
        Db db = freshDatabase();
        strategy("first@example.com", PASSWORD, false).migrate(db.flyway());

        strategy("second@example.com", "another-long-password", false).migrate(db.flyway());

        assertThat(output.getAll()).contains("APP_ADMIN_EMAIL").contains("ignored")
                .doesNotContain("second@example.com").doesNotContain("another-long-password");
    }

    @Test
    void noWarningAboutIgnoredVariablesWhenTheyAreNotSet(CapturedOutput output) {
        Db db = freshDatabase();
        strategy("first@example.com", PASSWORD, false).migrate(db.flyway());

        strategy("", "", false).migrate(db.flyway());

        assertThat(output.getAll()).doesNotContain("ignored");
    }

    // ---------- staged bootstrap (the owner must exist before the tenant-ownership migration) ----------

    @Test
    void aFreshDatabaseGetsItsAdminAndReachesTheLatestSchema() {
        Db db = freshDatabase();

        strategy("owner@example.com", PASSWORD, false).migrate(db.flyway());

        assertThat(users(db)).hasSize(1);
        assertThat(db.flyway().info().pending()).isEmpty();
        assertThat(db.flyway().info().current().getVersion().isNewerThan("4")).isTrue();
    }

    @Test
    void aV4DatabaseWithDataAndNoUsersGetsTheOwnerBeforeTheBackfill() {
        Db db = databaseAtV4WithData();

        strategy("owner@example.com", PASSWORD, false).migrate(db.flyway());

        long ownerId = db.jdbc().queryForObject("SELECT id FROM users WHERE role = 'ADMIN'", Long.class);
        assertThat(countOwnedBy(db, "categories", ownerId)).isEqualTo(2);
        assertThat(countOwnedBy(db, "transactions", ownerId)).isEqualTo(2);
        assertThat(countOwnedBy(db, "category_budgets", ownerId)).isEqualTo(1);
        assertThat(db.jdbc().queryForObject("SELECT SUM(amount) FROM transactions", java.math.BigDecimal.class))
                .isEqualByComparingTo("912.50");
    }

    @Test
    void aV4DatabaseWithDataAndAnExistingAdminAssignsEverythingToIt() {
        Db db = databaseAtV4WithData();
        db.jdbc().update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('old@example.com', 'x', 'ADMIN', TRUE, NOW())");

        strategy("ignored@example.com", PASSWORD, false).migrate(db.flyway());

        assertThat(users(db)).hasSize(1);
        long ownerId = db.jdbc().queryForObject("SELECT id FROM users", Long.class);
        assertThat(countOwnedBy(db, "transactions", ownerId)).isEqualTo(2);
    }

    @Test
    void aV4DatabaseWithDataAndNoOwnerFailsBeforeTouchingTheSchemaAndPointsAtTheRunbook() {
        Db db = databaseAtV4WithData();

        assertThatThrownBy(() -> strategy("", "", false).migrate(db.flyway()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("deploy/README.md")
                .hasMessageContaining("13.2")
                .hasMessageContaining("APP_ADMIN_EMAIL");
        // Nothing was migrated: H2 DDL is not transactional, so the check must run first.
        assertThat(db.flyway().info().current().getVersion().getVersion()).isEqualTo("4");
        assertThat(count(db, "transactions")).isEqualTo(2);
    }

    @Test
    void aV4DatabaseWithDataHoldingOnlyTheDemoRowRefusesToGiveItsDataToTheDemoUser() {
        Db db = databaseAtV4WithData();
        db.jdbc().update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES (?, 'x', 'USER', TRUE, NOW())", UserBootstrap.DEMO_EMAIL);

        assertThatThrownBy(() -> strategy("", "", false).migrate(db.flyway()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("13.2");
        assertThat(db.flyway().info().current().getVersion().getVersion()).isEqualTo("4");
    }

    @Test
    void aMigratedDatabaseWithoutUsersStillBootstrapsTheAdminAfterMigrating() {
        Db db = freshDatabase();
        strategy("", "", false).migrate(db.flyway()); // reaches the latest schema with no users
        assertThat(users(db)).isEmpty();

        strategy("owner@example.com", PASSWORD, false).migrate(db.flyway());

        assertThat(users(db)).hasSize(1).first().satisfies(user -> assertThat(user).containsEntry("role", "ADMIN"));
    }

    @Test
    void aMigratedDatabaseWithUsersIsNotStagedAndGetsNoNewUser() {
        Db db = freshDatabase();
        strategy("first@example.com", PASSWORD, false).migrate(db.flyway());
        db.jdbc().update("INSERT INTO categories (display_name, normalized_key, user_id) VALUES ('Food', 'food', 1)");
        int categories = count(db, "categories"); // the admin's defaults plus Food

        strategy("second@example.com", "another-long-password", false).migrate(db.flyway());

        assertThat(users(db)).hasSize(1);
        assertThat(count(db, "categories")).isEqualTo(categories);
    }

    @Test
    void theDemoProfileDiscardsTheDisposableRowsOfAV4DatabaseInsteadOfFailing() {
        Db db = databaseAtV4WithData();

        strategy("", "", true).migrate(db.flyway());

        assertThat(users(db)).extracting(user -> user.get("email")).containsExactly(UserBootstrap.DEMO_EMAIL);
        assertThat(count(db, "transactions")).isZero();
        assertThat(count(db, "categories")).isZero();
        assertThat(count(db, "category_budgets")).isZero();
        assertThat(db.flyway().info().pending()).isEmpty();
    }

    @Test
    void theDemoProfileNeverWipesADatabaseThatHoldsARealAccount() {
        Db db = databaseAtV4WithData();
        db.jdbc().update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('real@example.com', 'x', 'ADMIN', TRUE, NOW())");

        assertThatThrownBy(() -> strategy("", "", true).migrate(db.flyway()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("demo")
                .hasMessageContaining("real account");
        assertThat(count(db, "transactions")).isEqualTo(2);
        assertThat(count(db, "categories")).isEqualTo(2);
        assertThat(count(db, "category_budgets")).isEqualTo(1);
        assertThat(db.flyway().info().current().getVersion().getVersion()).isEqualTo("4");
    }

    @Test
    void aV4DatabaseWhoseOnlyAdminIsDisabledHasNoOwnerAndRefusesToMigrate() {
        Db db = databaseAtV4WithData();
        db.jdbc().update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('off@example.com', 'x', 'ADMIN', FALSE, NOW())");

        assertThatThrownBy(() -> strategy("", "", false).migrate(db.flyway()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("enabled admin")
                .hasMessageContaining("13.2");
        assertThat(db.flyway().info().current().getVersion().getVersion()).isEqualTo("4");
    }

    @Test
    void theChosenOwnerIsLoggedByEmailOnly(CapturedOutput output) {
        Db db = databaseAtV4WithData();
        db.jdbc().update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('off@example.com', 'secret-hash', 'ADMIN', FALSE, NOW())");
        db.jdbc().update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('on@example.com', 'secret-hash', 'ADMIN', TRUE, NOW())");

        strategy("", "", false).migrate(db.flyway());

        assertThat(output.getAll()).contains("on@example.com").doesNotContain("secret-hash")
                .doesNotContain("off@example.com");
    }

    @Test
    void aDisabledLowestIdAdminDoesNotOwnTheData() {
        Db db = databaseAtV4WithData();
        db.jdbc().update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('off@example.com', 'x', 'ADMIN', FALSE, NOW())");
        db.jdbc().update("INSERT INTO users (email, password_hash, role, enabled, created_at)"
                + " VALUES ('on@example.com', 'x', 'ADMIN', TRUE, NOW())");

        strategy("", "", false).migrate(db.flyway());

        long enabledId = db.jdbc().queryForObject("SELECT id FROM users WHERE email = 'on@example.com'", Long.class);
        assertThat(countOwnedBy(db, "transactions", enabledId)).isEqualTo(2);
        assertThat(countOwnedBy(db, "categories", enabledId)).isEqualTo(2);
        assertThat(countOwnedBy(db, "category_budgets", enabledId)).isEqualTo(1);
    }

    private OwnerBootstrapMigrationStrategy strictStrategy(String email, String password) {
        return new OwnerBootstrapMigrationStrategy(new UserBootstrap(email, password, false, true, encoder,
                PinnedClockConfig.clockAt(PinnedClockConfig.TODAY)));
    }

    @Test
    void whenAnAdminIsRequiredAnEmptyDatabaseWithoutTheEnvironmentFailsStartupAndPointsAtTheRunbook() {
        Db db = freshDatabase();

        assertThatThrownBy(() -> strictStrategy("", "").migrate(db.flyway()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_ADMIN_EMAIL")
                .hasMessageContaining("APP_ADMIN_PASSWORD")
                .hasMessageContaining("13.2");
        assertThat(users(db)).isEmpty();
    }

    @Test
    void whenAnAdminIsRequiredHalfTheEnvironmentFailsStartupToo() {
        assertThatThrownBy(() -> strictStrategy("owner@example.com", "").migrate(freshDatabase().flyway()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("APP_ADMIN_PASSWORD");
        assertThatThrownBy(() -> strictStrategy("", PASSWORD).migrate(freshDatabase().flyway()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("APP_ADMIN_EMAIL");
    }

    @Test
    void whenAnAdminIsRequiredACompleteEnvironmentStillCreatesIt() {
        Db db = freshDatabase();

        strictStrategy("owner@example.com", PASSWORD).migrate(db.flyway());

        assertThat(users(db)).hasSize(1);
    }

    @Test
    void whenAnAdminIsRequiredARestartOnADatabaseWithAccountsNeedsNoEnvironment() {
        Db db = freshDatabase();
        strictStrategy("owner@example.com", PASSWORD).migrate(db.flyway());

        strictStrategy("", "").migrate(db.flyway());

        assertThat(users(db)).hasSize(1);
    }
}
