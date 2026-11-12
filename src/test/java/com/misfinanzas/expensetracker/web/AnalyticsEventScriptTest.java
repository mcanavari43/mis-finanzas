package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code app.js} reports the funnel event the page carries in {@code <meta name="analytics-event">}. The repository has
 * no JavaScript runner, so this pins the contract: the name is validated, the tracker is waited for a bounded time
 * (it is a deferred script that runs after app.js), the call carries no data and every failure is swallowed.
 */
class AnalyticsEventScriptTest {

    private static String fire;

    @BeforeAll
    static void load() throws IOException {
        String script = new String(new ClassPathResource("static/js/app.js").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        int start = script.indexOf("function fireAnalyticsEvent");
        assertThat(start).as("fireAnalyticsEvent is defined").isNotNegative();
        fire = script.substring(start, script.indexOf("window.mfAnalyticsBeforeSend"));
    }

    @Test
    void itReadsTheMetaAndOnlySendsAWellFormedName() {
        assertThat(fire).contains("meta[name=\"analytics-event\"]").contains("/^[a-z0-9-]{1,40}$/");
    }

    @Test
    void itWaitsABoundedTimeForTheTrackerAndGivesUpSilently() {
        assertThat(fire).contains("window.umami").contains("setTimeout").contains("MAX_TRACKER_WAIT_TRIES")
                .contains("catch");
    }

    @Test
    void itSendsTheNameAloneOnceWithNoDataIdentifyCookieOrStorage() {
        assertThat(fire).contains("window.umami.track(name)").doesNotContain("identify")
                .doesNotContain("document.cookie").doesNotContain("localStorage")
                .doesNotContain("sessionStorage");
    }

    @Test
    void itRunsWhenThePageIsReady() throws IOException {
        String script = new String(new ClassPathResource("static/js/app.js").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        assertThat(script).contains("document.addEventListener('DOMContentLoaded', fireAnalyticsEvent)");
    }
}
