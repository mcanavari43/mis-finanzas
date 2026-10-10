package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.Application;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A link lifetime above 48 hours stops the application at startup with a message naming the setting. */
class TokenTtlStartupTest {

    private static final String H2 = "--spring.datasource.url=jdbc:h2:mem:TokenTtlStartup;MODE=PostgreSQL;"
            + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";

    @Test
    void anInvitationTtlAboveFortyEightHoursStopsTheApplication() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE);

        assertThatThrownBy(() -> application.run("--app.public-base-url=http://localhost:8080",
                "--app.tokens.invitation-ttl=7d", H2))
                .hasStackTraceContaining("app.tokens.invitation-ttl")
                .hasStackTraceContaining("APP_INVITATION_TTL")
                .hasStackTraceContaining("48 hours");
    }

    @Test
    void aResetTtlAboveFortyEightHoursStopsTheApplication() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE);

        assertThatThrownBy(() -> application.run("--app.public-base-url=http://localhost:8080",
                "--app.tokens.reset-ttl=49h", H2))
                .hasStackTraceContaining("app.tokens.reset-ttl")
                .hasStackTraceContaining("48 hours");
    }
}
