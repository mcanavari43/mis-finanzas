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

    private static final String H2 = "--spring.datasource.url=jdbc:h2:mem:AdminWiringStartup;MODE=PostgreSQL;"
            + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";

    @Test
    void aMissingBaseUrlStopsTheDefaultProfileWithAClearMessage() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE);

        assertThatThrownBy(() -> application.run("--app.public-base-url=", H2))
                .hasStackTraceContaining("APP_PUBLIC_BASE_URL")
                .hasStackTraceContaining("13.11");
    }

    @Test
    void plainHttpToAPublicHostStopsTheApplication() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE);

        assertThatThrownBy(() -> application.run("--app.public-base-url=http://finanzas.example.org", H2))
                .hasStackTraceContaining("https");
    }

    @Test
    void theProdProfileRequiresHttpsEvenForLocalhost() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE).profiles("prod");

        assertThatThrownBy(() -> application.run("--app.public-base-url=http://localhost:8080", H2,
                "--spring.datasource.driver-class-name=org.h2.Driver", "--spring.datasource.username=sa",
                "--spring.datasource.password=", "--DB_URL=x", "--DB_USER=x", "--DB_PASSWORD=x",
                // The prod profile also insists on an owner for an empty database.
                "--app.admin.email=owner@example.org", "--app.admin.password=correct-horse-battery"))
                .hasStackTraceContaining("https");
    }
}
