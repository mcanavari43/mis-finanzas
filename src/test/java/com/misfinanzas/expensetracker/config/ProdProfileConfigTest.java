package com.misfinanzas.expensetracker.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.Environment;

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
}
