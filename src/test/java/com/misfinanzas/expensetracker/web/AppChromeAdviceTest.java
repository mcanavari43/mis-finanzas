package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The {@code analytics} model attribute: the tracker is rendered only when analytics is configured and the page is
 * not part of the administration, judged on the ORIGINAL url (the hidden admin 404 is a forward).
 */
class AppChromeAdviceTest {

    private static final AnalyticsSettings ENABLED = AnalyticsSettings.of("https://analytics.example.org",
            "123e4567-e89b-12d3-a456-426614174000", "finanzas.example.org");

    @SuppressWarnings("unchecked")
    private static AppChromeAdvice advice(AnalyticsSettings settings) {
        ObjectProvider<AnalyticsSettings> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(settings);
        return new AppChromeAdvice(mock(ObjectProvider.class), provider);
    }

    private static MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRequestURI(uri);
        return request;
    }

    @Test
    void isOffWhenAnalyticsIsDisabled() {
        assertThat(advice(AnalyticsSettings.disabled()).analytics(request("/"))).isSameAs(AnalyticsTag.OFF);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/login", "/administrator", "/adminx/y"})
    void isOnOutsideTheAdministration(String uri) {
        assertThat(advice(ENABLED).analytics(request(uri))).isSameAs(ENABLED.tag());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/", "/admin/users", "/admin/contact-requests/3"})
    void isOffOnAdminPages(String uri) {
        assertThat(advice(ENABLED).analytics(request(uri))).isSameAs(AnalyticsTag.OFF);
    }

    @Test
    void isOffWhenTheOriginalUrlWasAdminAndTheRequestWasForwarded() {
        MockHttpServletRequest request = request("/__not-found__");
        request.setAttribute("jakarta.servlet.forward.request_uri", "/admin/users");

        assertThat(advice(ENABLED).analytics(request)).isSameAs(AnalyticsTag.OFF);
    }

    @Test
    void isOffWhenTheErroredUrlWasAdmin() {
        MockHttpServletRequest request = request("/error");
        request.setAttribute("jakarta.servlet.error.request_uri", "/admin/users");

        assertThat(advice(ENABLED).analytics(request)).isSameAs(AnalyticsTag.OFF);
    }

    @Test
    void stripsTheContextPathBeforeLookingForAdmin() {
        MockHttpServletRequest admin = request("/app/admin/users");
        admin.setContextPath("/app");
        MockHttpServletRequest other = request("/app/administrator");
        other.setContextPath("/app");

        assertThat(advice(ENABLED).analytics(admin)).isSameAs(AnalyticsTag.OFF);
        assertThat(advice(ENABLED).analytics(other)).isSameAs(ENABLED.tag());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/contacto", "/;jsessionid=1", "//", "/./contacto", "/x/../contacto"})
    void keepsTheCampaignQueryOnlyOnTheAllowlistedPublicLandingPages(String uri) {
        AnalyticsTag tag = advice(ENABLED).analytics(request(uri));

        assertThat(tag).as(uri).isSameAs(ENABLED.campaignTag());
        assertThat(tag.keepCampaignQuery()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/register", "/reset", "/login", "/privacidad", "/%72egister", "/%72eset", "/regist%65r",
            "/contacto/", "/contacto/x", "/dashboard", "/forgot-password", "/contact%6F/x"})
    void everyOtherPageKeepsTheQueryExcluded(String uri) {
        AnalyticsTag tag = advice(ENABLED).analytics(request(uri));

        assertThat(tag.enabled()).as(uri).isTrue();
        assertThat(tag.keepCampaignQuery()).as(uri).isFalse();
    }

    @Test
    void theAllowlistIsJudgedOnTheOriginalUrlAndTheContextPath() {
        MockHttpServletRequest forwarded = request("/__not-found__");
        forwarded.setAttribute("jakarta.servlet.forward.request_uri", "/register");
        MockHttpServletRequest withContext = request("/app/contacto");
        withContext.setContextPath("/app");

        assertThat(advice(ENABLED).analytics(forwarded).keepCampaignQuery()).isFalse();
        assertThat(advice(ENABLED).analytics(withContext).keepCampaignQuery()).isTrue();
    }

    @Test
    void theAdministrationStillWinsAndAnOffTrackerNeverKeepsAnything() {
        assertThat(advice(ENABLED).analytics(request("/admin")).keepCampaignQuery()).isFalse();
        assertThat(AnalyticsTag.OFF.keepCampaignQuery()).isFalse();
        assertThat(ENABLED.tag().keepCampaignQuery()).isFalse();
    }

    @Test
    void theCurrentUrlStillFollowsTheForwardedRequest() {
        MockHttpServletRequest request = request("/__not-found__");
        request.setAttribute("jakarta.servlet.forward.request_uri", "/admin");
        request.setAttribute("jakarta.servlet.forward.query_string", "a=1");

        assertThat(advice(ENABLED).currentUrl(request)).isEqualTo("/admin?a=1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/%61dmin/users", "/%61dmin", "/admin%2Fusers", "/%41dmin/x", "//admin/users",
            "/./admin/users", "/x/../admin/users", "/admin;jsessionid=1/users", "/admin/;x=1/users"})
    void isOffWhenTheAdminPathIsEncodedOrNotNormalized(String uri) {
        assertThat(advice(ENABLED).analytics(request(uri))).as(uri).isSameAs(AnalyticsTag.OFF);
    }

    @Test
    void decodesTheForwardedUriToo() {
        MockHttpServletRequest request = request("/__not-found__");
        request.setAttribute("jakarta.servlet.forward.request_uri", "/%61dmin/users");

        assertThat(advice(ENABLED).analytics(request)).isSameAs(AnalyticsTag.OFF);
    }

    @Test
    void anEncodedNonAdminPathStaysOn() {
        assertThat(advice(ENABLED).analytics(request("/%61dministrator"))).isSameAs(ENABLED.tag());
    }
}
