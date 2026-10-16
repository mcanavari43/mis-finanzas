package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The browser side of the viewer time zone is plain script in {@code app.js} (no inline code, strict CSP), and the
 * repository has no JavaScript runner, so this pins the cookie contract the server relies on: the name, the scope,
 * the one-year lifetime, SameSite=Lax, and "write only when it differs". The behaviour was also exercised against
 * a stubbed browser when the feature was written. {@code ViewerZoneResolverTest} covers the server half.
 */
class TimeZoneCookieScriptTest {

    private static String script;

    @BeforeAll
    static void load() throws IOException {
        script = new String(new ClassPathResource("static/js/app.js").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
    }

    @Test
    void theCookieIsNamedLikeTheServerExpectsAndTakenFromTheBrowsersZone() {
        assertThat(script).contains("var TZ_COOKIE = '" + ViewerZoneResolver.COOKIE_NAME + "'")
                .contains("Intl.DateTimeFormat().resolvedOptions().timeZone");
    }

    @Test
    void itIsScopedToTheWholeSiteLastsAYearAndIsSameSiteLax() {
        assertThat(script).contains("Path=/").contains("SameSite=Lax").contains("365 * 24 * 60 * 60")
                .contains("Max-Age=' + TZ_MAX_AGE_SECONDS");
    }

    @Test
    void itIsWrittenOnlyWhenTheZoneDiffersFromTheCurrentValue() {
        assertThat(script).contains("zone === readCookie(TZ_COOKIE)");
    }
}
