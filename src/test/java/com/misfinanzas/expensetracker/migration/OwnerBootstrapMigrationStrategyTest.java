package com.misfinanzas.expensetracker.migration;

import com.misfinanzas.expensetracker.config.OwnerBootstrapMigrationStrategy;
import com.misfinanzas.expensetracker.config.UserBootstrap;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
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
}
