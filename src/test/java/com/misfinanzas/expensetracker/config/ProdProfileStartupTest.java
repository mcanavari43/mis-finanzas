package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.Application;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The real application under the {@code prod} profile, pointed at an in-memory H2 in place of
 * PostgreSQL (the engine does not matter here: the PostgreSQL suite proves the migrations), proves the
 * startup guards a production rollout depends on: no master key, no public address or no owner
 * account means the process aborts instead of running half-configured.
 */
class ProdProfileStartupTest {

    private static final String MASTER_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    private static final String PASSWORD = "correct-horse-battery";

    /** The complete, valid configuration; a "--name=value" override replaces the default of that name. */
    private static String[] arguments(String... overrides) {
        Map<String, String> args = new LinkedHashMap<>();
        args.put("DB_URL", "jdbc:h2:mem:prod-startup-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        args.put("DB_USER", "sa");
        args.put("DB_PASSWORD", "");
        args.put("spring.datasource.driver-class-name", "org.h2.Driver");
        args.put("app.master-key", MASTER_KEY);
        args.put("app.public-base-url", "https://finanzas.example.org");
        args.put("app.admin.email", "owner@example.org");
        args.put("app.admin.password", PASSWORD);
        for (String override : overrides) {
            int eq = override.indexOf('=');
            args.put(override.substring(2, eq), override.substring(eq + 1));
        }
        return args.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new);
    }

    private static SpringApplicationBuilder prod() {
        return new SpringApplicationBuilder(Application.class).web(WebApplicationType.NONE).profiles("prod");
    }

    @Test
    void aCompleteConfigurationStartsAndCreatesTheOwner() {
        try (ConfigurableApplicationContext context = prod().run(arguments())) {
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("SELECT email FROM users WHERE role = 'ADMIN'", String.class))
                    .isEqualTo("owner@example.org");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '8' AND success",
                    Integer.class)).isEqualTo(1);
        }
    }

    @Test
    void withoutTheMasterKeyTheApplicationAbortsNamingTheVariable() {
        assertThatThrownBy(() -> prod().run(arguments("--app.master-key=")))
                .hasStackTraceContaining("APP_MASTER_KEY")
                .hasStackTraceContaining("13.10");
    }

    @Test
    void withoutThePublicAddressTheApplicationAbortsNamingTheVariable() {
        assertThatThrownBy(() -> prod().run(arguments("--app.public-base-url=")))
                .hasStackTraceContaining("APP_PUBLIC_BASE_URL")
                .hasStackTraceContaining("13.11");
    }

    @Test
    void anInsecurePublicAddressAbortsTheApplication() {
        assertThatThrownBy(() -> prod().run(arguments("--app.public-base-url=http://finanzas.example.org")))
                .hasStackTraceContaining("https");
    }

    @Test
    void anEmptyDatabaseWithoutTheOwnerVariablesAbortsTheApplication() {
        assertThatThrownBy(() -> prod().run(arguments("--app.admin.email=", "--app.admin.password=")))
                .hasStackTraceContaining("APP_ADMIN_EMAIL")
                .hasStackTraceContaining("APP_ADMIN_PASSWORD");
    }

    @Test
    void aWeakOwnerPasswordAbortsTheApplication() {
        assertThatThrownBy(() -> prod().run(arguments("--app.admin.password=short")))
                .hasStackTraceContaining("APP_ADMIN_PASSWORD");
    }
}
