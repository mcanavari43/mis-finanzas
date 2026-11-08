package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The tracker calls {@code window.mfAnalyticsBeforeSend} (named by {@code data-before-send}) with every payload, and
 * sends what it returns. Like the time zone cookie, this browser code is plain script in {@code app.js} (no inline
 * code, strict CSP) and the repository has no JavaScript runner, so this pins the contract: the function is global,
 * strips the query string and the hash from the page url, empties a same-origin referrer (it can carry a one-time
 * token, for example the {@code /register?token=} page that redirects to the sign-in page) and cuts an external
 * referrer down to its origin and path. It uses no cookie and no storage.
 */
class AnalyticsBeforeSendScriptTest {

    private static String script;

    @BeforeAll
    static void load() throws IOException {
        script = new String(new ClassPathResource("static/js/app.js").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
    }

    @Test
    void theHookIsAGlobalTheTrackerCanFindByTheNameInTheTemplate() {
        assertThat(script).contains("window.mfAnalyticsBeforeSend = function (type, payload)");
    }

    @Test
    void theUrlLosesItsQueryStringAndHash() {
        assertThat(script).contains("payload.url = withoutQueryAndHash(payload.url)")
                .contains("value.search(/[?#]/)");
    }

    @Test
    void aSameOriginReferrerIsEmptiedAndAnExternalOneKeepsOnlyOriginAndPath() {
        assertThat(script).contains("payload.referrer = cleanReferrer(payload.referrer)")
                .contains("ref.origin === window.location.origin")
                .contains("ref.origin + ref.pathname");
    }

    @Test
    void itNeverBlocksTheSendAndTouchesNoStorage() {
        String hook = script.substring(script.indexOf("function withoutQueryAndHash"),
                script.indexOf("window.mfAnalyticsBeforeSend"));
        assertThat(hook).doesNotContain("document.cookie").doesNotContain("localStorage")
                .doesNotContain("sessionStorage");
        assertThat(script).contains("return payload;");
    }
}
