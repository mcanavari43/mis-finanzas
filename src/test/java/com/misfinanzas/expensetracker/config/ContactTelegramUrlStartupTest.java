package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.Application;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A contact link that is not an https://t.me/ address stops the application at startup. */
class ContactTelegramUrlStartupTest {

    private static final String H2 = "--spring.datasource.url=jdbc:h2:mem:ContactTelegramUrlStartup;MODE=PostgreSQL;"
            + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";

    @ParameterizedTest
    @ValueSource(strings = {"http://t.me/someone", "https://evil.example.com/someone", "https://t.me.evil.example/x",
            "https://t.me/", "javascript:alert(1)", "https://user@t.me/someone", "https://t.me/some one"})
    void anInvalidTelegramUrlStopsTheApplicationAndNamesTheProperty(String url) {
        SpringApplicationBuilder application = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE);

        assertThatThrownBy(() -> application.run("--app.contact-telegram-url=" + url, H2))
                .hasStackTraceContaining("app.contact-telegram-url")
                .hasStackTraceContaining("https://t.me/");
    }
}
