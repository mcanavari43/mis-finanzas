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
 * keeps only the utm_* keys of the page url query (a pure allowlist: any other parameter is dropped, and so is the
 * hash; the tracker itself excludes the whole query string on every page but the allowlisted landing pages), empties a same-origin referrer (it can carry a one-time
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
    void theUrlKeepsOnlyTheStandardCampaignKeysAndLosesTheHash() {
        assertThat(script).contains("payload.url = urlWithCampaignQuery(payload.url)")
                .contains("value.search(/[?#]/)")
                .contains("['utm_source', 'utm_medium', 'utm_campaign', 'utm_term', 'utm_content']")
                .contains("CAMPAIGN_KEYS.indexOf(key) >= 0")
                .doesNotContain("withoutQueryAndHash");
    }

    @Test
    void theCampaignFilterIsAllowlistBasedAndNeverFormsAnUrlWithoutAnAnchoredHashCut() {
        String filter = script.substring(script.indexOf("function urlWithCampaignQuery"),
                script.indexOf("function cleanReferrer"));
        // Cuts at the first ? or # (the hash is never kept), keeps pairs by key, and adds no "?" when none remain.
        assertThat(filter).contains("value.charAt(cut) !== '?'").contains("query.indexOf('#')")
                .contains("kept.length ? base + '?' + kept.join('&') : base")
                .doesNotContain("token").doesNotContain("email");
    }

    @Test
    void aSameOriginReferrerIsEmptiedAndAnExternalOneKeepsOnlyOriginAndPath() {
        assertThat(script).contains("payload.referrer = cleanReferrer(payload.referrer)")
                .contains("ref.origin === window.location.origin")
                .contains("ref.origin + ref.pathname");
    }

    @Test
    void itNeverBlocksTheSendAndTouchesNoStorage() {
        String hook = script.substring(script.indexOf("function urlWithCampaignQuery"),
                script.indexOf("window.mfAnalyticsBeforeSend"));
        assertThat(hook).doesNotContain("document.cookie").doesNotContain("localStorage")
                .doesNotContain("sessionStorage");
        assertThat(script).contains("return payload;");
    }
}
