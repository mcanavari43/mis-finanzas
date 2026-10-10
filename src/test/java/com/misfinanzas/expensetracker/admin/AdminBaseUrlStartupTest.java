package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.Application;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** An unusable {@code app.public-base-url} stops the application at startup instead of minting broken links. */
class AdminBaseUrlStartupTest {

    @Test
    void anInvalidBaseUrlStopsTheApplicationFromStartingAndNamesTheProperty() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE);

        assertThatThrownBy(() -> application.run("--app.public-base-url=not a url",
                "--spring.datasource.url=jdbc:h2:mem:AdminWiringInvalid;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                        + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"))
                .hasStackTraceContaining("app.public-base-url")
                .hasStackTraceContaining("absolute http or https URL");
    }
}
