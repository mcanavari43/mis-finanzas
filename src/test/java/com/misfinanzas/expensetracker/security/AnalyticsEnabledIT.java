package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * With analytics configured the public pages carry the tracker and the administration never does, not even when
 * its hidden 404 is rendered for someone who may not open it. The policy header is pinned by
 * {@link AnalyticsEnabledCspIT}.
 */
@SpringBootTest(properties = {
        "app.public-base-url=https://finanzas.example.org",
        "app.analytics.host=https://analytics.example.org",
        "app.analytics.website-id=123e4567-e89b-12d3-a456-426614174000"})
@AutoConfigureMockMvc
class AnalyticsEnabledIT {

    private static final String TRACKER = "https://analytics.example.org/script.js";

    @Autowired
    private MockMvc mockMvc;

    private String body(String path, boolean admin) throws Exception {
        var request = get(path);
        if (admin) {
            request = request.with(user(TestUsers.admin(1)));
        }
        return mockMvc.perform(request).andReturn().getResponse().getContentAsString();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/login", "/privacidad", "/register?token=abc", "/reset?token=abc", "/register", "/reset",
            "/%72egister?token=abc", "/forgot-password"})
    void publicPagesCarryTheTrackerAndNeverTheQueryString(String path) throws Exception {
        String html = body(path, false);

        assertThat(html).contains(TRACKER)
                .contains("data-domains=\"finanzas.example.org\"")
                .contains("data-exclude-search=\"true\"")
                .contains("data-before-send=\"mfAnalyticsBeforeSend\"")
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/?utm_source=whatsapp&utm_campaign=video1", "/contacto", "/contacto?utm_source=x"})
    void theCampaignLandingPagesDropTheSearchExclusionButKeepTheOtherGuards(String path) throws Exception {
        String html = body(path, false);
        String tag = html.substring(html.lastIndexOf("<script", html.indexOf(TRACKER)),
                html.indexOf("</script>", html.indexOf(TRACKER)));

        assertThat(tag).doesNotContain("data-exclude-search").contains("data-exclude-hash=\"true\"")
                .contains("data-do-not-track=\"true\"").contains("data-before-send=\"mfAnalyticsBeforeSend\"");
        assertThat(html).doesNotContainPattern("<script(?![^>]*\ssrc=)[^>]*>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/users", "/admin/invitations", "/admin/activity", "/admin/requests"})
    void administrationPagesNeverRenderTheTracker(String path) throws Exception {
        mockMvc.perform(get(path).with(user(TestUsers.admin(1)))).andExpect(status().isOk());

        assertThat(body(path, true)).doesNotContain("script.js").doesNotContain("data-website-id");
    }

    @Test
    void theCspStillAllowsOnlyTheConfiguredOrigin() throws Exception {
        assertThat(mockMvc.perform(get("/")).andReturn().getResponse().getHeader("Content-Security-Policy"))
                .isEqualTo(AnalyticsEnabledCspIT.EXPECTED_ENABLED_CSP);
    }

    /**
     * The hidden admin 404 is a forward, and an unmapped path is a plain 404: the page head is rendered for both,
     * and neither may carry the tracker. NOTE: the error pages are not tracked at all in v1 (accepted), so a visit
     * that ends in a 404 produces no pageview.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/users", "/admin/requests", "/landing/nope"})
    void aNotFoundPageNeverRendersTheTrackerForAnonymousVisitors(String path) throws Exception {
        var result = mockMvc.perform(get(path)).andExpect(status().isNotFound()).andReturn();

        assertThat(result.getResponse().getContentAsString()).doesNotContain("script.js")
                .doesNotContain("data-website-id");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/users", "/admin/invitations", "/nothing-here"})
    void aNotFoundPageNeverRendersTheTrackerForASignedInUser(String path) throws Exception {
        var result = mockMvc.perform(get(path).with(user(TestUsers.principal(1)))).andExpect(status().isNotFound())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).doesNotContain("script.js")
                .doesNotContain("data-website-id");
    }

    /** Whatever the stack does with an encoded spelling of the administration, the tracker is never rendered. */
    @ParameterizedTest
    @ValueSource(strings = {"/%61dmin/users", "/%61dmin", "/admin%2Fusers", "/admin;x=1/users"})
    void anEncodedAdminPathNeverRendersTheTracker(String path) throws Exception {
        assertThat(body(path, true)).doesNotContain("script.js").doesNotContain("data-website-id");
    }
}
