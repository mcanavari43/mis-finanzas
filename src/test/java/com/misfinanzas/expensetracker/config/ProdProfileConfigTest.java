package com.misfinanzas.expensetracker.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.Environment;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Binds the real application.yml + application-prod.yml (no application context beans). */
class ProdProfileConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    void prodProfileTakesPostgresqlSettingsFromTheEnvironment() {
        runner.withPropertyValues("spring.profiles.active=prod",
                        "DB_URL=jdbc:postgresql://db:5432/finanzas", "DB_USER=app", "DB_PASSWORD=s3cret")
                .run(context -> {
                    Environment env = context.getEnvironment();
                    assertThat(env.getProperty("spring.datasource.url")).isEqualTo("jdbc:postgresql://db:5432/finanzas");
                    assertThat(env.getProperty("spring.datasource.username")).isEqualTo("app");
                    assertThat(env.getProperty("spring.datasource.password")).isEqualTo("s3cret");
                    assertThat(env.getProperty("spring.datasource.driver-class-name")).isEqualTo("org.postgresql.Driver");
                });
    }

    @Test
    void prodProfileNeverBaselinesAndForbidsOutOfOrderMigrations() {
        runner.withPropertyValues("spring.profiles.active=prod").run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getProperty("spring.flyway.baseline-on-migrate", Boolean.class)).isFalse();
            assertThat(env.getProperty("spring.flyway.out-of-order", Boolean.class)).isFalse();
            assertThat(env.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        });
    }

    @Test
    void withoutTheProdProfileTheDatabaseStaysH2() {
        runner.run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getProperty("spring.datasource.url")).startsWith("jdbc:h2:");
            assertThat(env.getProperty("spring.datasource.driver-class-name")).isEqualTo("org.h2.Driver");
        });
    }

    @Test
    void prodProfileKeepsSessionCookiesSecureEvenWhenTheOverrideIsSet() {
        runner.withPropertyValues("spring.profiles.active=prod", "SESSION_COOKIE_SECURE=false").run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getProperty("server.servlet.session.cookie.secure", Boolean.class)).isTrue();
            assertThat(env.getProperty("server.servlet.session.cookie.http-only", Boolean.class)).isTrue();
            assertThat(env.getProperty("server.servlet.session.cookie.same-site")).isEqualTo("lax");
        });
    }

    @Test
    void withoutTheProdProfileTheSecureCookieOverrideStillWorksForLocalLanRuns() {
        runner.withPropertyValues("SESSION_COOKIE_SECURE=false").run(context ->
                assertThat(context.getEnvironment().getProperty("server.servlet.session.cookie.secure", Boolean.class))
                        .isFalse());
    }

    @Test
    void prodProfilePinsNativeForwardedHeadersSoClientAddressesStayDistinct() {
        runner.withPropertyValues("spring.profiles.active=prod", "FORWARD_HEADERS_STRATEGY=framework").run(context ->
                assertThat(context.getEnvironment().getProperty("server.forward-headers-strategy")).isEqualTo("native"));
    }

    @Test
    void sessionsAreNeverPersistedSoAFlashedIngestTokenSecretCannotReachDisk() {
        runner.withPropertyValues("spring.profiles.active=prod").run(context ->
                assertThat(context.getEnvironment().getProperty("server.servlet.session.persistent", Boolean.class, false))
                        .isFalse());
        runner.run(context ->
                assertThat(context.getEnvironment().getProperty("server.servlet.session.persistent", Boolean.class, false))
                        .isFalse());
    }

    @Test
    void prodProfileDoesNotSwitchOnTheH2BackupJob() {
        runner.withPropertyValues("spring.profiles.active=prod").run(context ->
                assertThat(context.getEnvironment().getProperty("app.backup.enabled", Boolean.class, false)).isFalse());
    }

    @Test
    void prodProfileLinkLifetimesStayWithinTheFortyEightHourCeiling() {
        runner.withPropertyValues("spring.profiles.active=prod").run(context -> {
            Environment env = context.getEnvironment();
            assertThat(Duration.parse("PT" + env.getProperty("app.tokens.invitation-ttl").toUpperCase())).isLessThanOrEqualTo(Duration.ofHours(48));
            assertThat(Duration.parse("PT" + env.getProperty("app.tokens.reset-ttl").toUpperCase())).isLessThanOrEqualTo(Duration.ofHours(48));
        });
    }

    @Test
    void secretsHaveNoDefaultInTheSharedConfiguration() throws Exception {
        // The test configuration injects throwaway values, so read the shipped file itself.
        String yaml = new String(new org.springframework.core.io.ClassPathResource("application.yml")
                .getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(yaml).contains("master-key: ${APP_MASTER_KEY:}")
                .contains("public-base-url: ${APP_PUBLIC_BASE_URL:}")
                .contains("email: ${APP_ADMIN_EMAIL:}")
                .contains("password: ${APP_ADMIN_PASSWORD:}");
    }
}
