package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.Application;
import com.misfinanzas.expensetracker.web.AnalyticsSettings;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The analytics settings bound from {@code app.analytics.*}: empty means off, half-set stops the application. */
class AnalyticsStartupTest {

    private static final String ID = "123e4567-e89b-12d3-a456-426614174000";

    private static ConfigurableApplicationContext run(String... arguments) {
        String[] all = new String[arguments.length + 1];
        all[0] = "--spring.datasource.url=jdbc:h2:mem:analytics-startup-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";
        System.arraycopy(arguments, 0, all, 1, arguments.length);
        return new SpringApplicationBuilder(Application.class).web(WebApplicationType.NONE).run(all);
    }

    @Test
    void emptyValuesYieldADisabledBean() {
        try (ConfigurableApplicationContext context = run("--app.analytics.host=", "--app.analytics.website-id=")) {
            assertThat(context.getBean(AnalyticsSettings.class).enabled()).isFalse();
        }
    }

    @Test
    void bothValuesYieldAnEnabledBeanScopedToThePublicHost() {
        try (ConfigurableApplicationContext context = run("--app.analytics.host=https://analytics.example.org",
                "--app.analytics.website-id=" + ID)) {
            AnalyticsSettings settings = context.getBean(AnalyticsSettings.class);
            assertThat(settings.origin()).isEqualTo("https://analytics.example.org");
            assertThat(settings.tag().domains()).isEqualTo("localhost");
        }
    }

    @Test
    void exactlyOneValueStopsTheApplication() {
        assertThatThrownBy(() -> run("--app.analytics.host=https://analytics.example.org", "--app.analytics.website-id="))
                .hasStackTraceContaining("APP_ANALYTICS_HOST");
    }
}
