package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.misfinanzas.expensetracker.security.DefaultCategoriesOnLanguageSwitch;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.LocaleResolver;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class LocaleControllerTest {

    @Mock
    private LocaleResolver localeResolver;

    /** Without the language-switch hook, as in the demo profile. */
    private LocaleController controller() {
        return new LocaleController(localeResolver, new StaticListableBeanFactory()
                .getBeanProvider(DefaultCategoriesOnLanguageSwitch.class));
    }

    private static ObjectProvider<DefaultCategoriesOnLanguageSwitch> provider(DefaultCategoriesOnLanguageSwitch hook) {
        return new StaticListableBeanFactory(java.util.Map.of("hook", hook))
                .getBeanProvider(DefaultCategoriesOnLanguageSwitch.class);
    }

    @Test
    void switchLocale_translatesTheDefaultCategoriesIntoTheChosenLanguage() {
        DefaultCategoriesOnLanguageSwitch hook = mock(DefaultCategoriesOnLanguageSwitch.class);
        LocaleController controller = new LocaleController(localeResolver, provider(hook));
        MockHttpServletRequest request = new MockHttpServletRequest();

        controller.switchLocale("es", request, new MockHttpServletResponse());

        verify(hook).accept(Locale.forLanguageTag("es"));
    }

    @Test
    void switchLocale_setsResolvedLocaleAndRedirectsBackToReferer() {
        LocaleController controller = controller();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", "/dashboard?period=2026-06");
        MockHttpServletResponse response = new MockHttpServletResponse();

        String view = controller.switchLocale("it", request, response).getUrl();

        verify(localeResolver).setLocale(request, response, Locale.forLanguageTag("it"));
        assertThat(view).isEqualTo("/dashboard?period=2026-06");
    }

    @Test
    void switchLocale_fallsBackToDashboard_whenRefererIsAbsoluteExternalUrl() {
        LocaleController controller = controller();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", "https://evil.example.com/steal");
        MockHttpServletResponse response = new MockHttpServletResponse();

        String view = controller.switchLocale("it", request, response).getUrl();

        assertThat(view).isEqualTo("/dashboard");
    }

    @Test
    void switchLocale_fallsBackToDashboard_whenRefererIsProtocolRelativeUrl() {
        LocaleController controller = controller();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", "//evil.example.com/steal");
        MockHttpServletResponse response = new MockHttpServletResponse();

        String view = controller.switchLocale("it", request, response).getUrl();

        assertThat(view).isEqualTo("/dashboard");
    }

    @Test
    void switchLocale_redirectsToDashboard_whenNoRefererHeader() {
        LocaleController controller = controller();
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        String view = controller.switchLocale("es", request, response).getUrl();

        verify(localeResolver).setLocale(request, response, Locale.forLanguageTag("es"));
        assertThat(view).isEqualTo("/dashboard");
    }

    private String switchWithReferer(String referer) {
        LocaleController controller = controller();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setScheme("http");
        request.setServerName("finanzas.tailnet.ts.net");
        request.setServerPort(8080);
        request.addHeader("Referer", referer);
        return controller.switchLocale("it", request, new MockHttpServletResponse()).getUrl();
    }

    @Test
    void switchLocale_redirectsToPathAndQuery_whenAbsoluteRefererMatchesRequestHostAndPort() {
        assertThat(switchWithReferer("http://finanzas.tailnet.ts.net:8080/dashboard?period=2026-06&currency=USD"))
                .isEqualTo("/dashboard?period=2026-06&currency=USD");
    }

    @Test
    void switchLocale_redirectsToRoot_whenAbsoluteRefererHasNoPath() {
        assertThat(switchWithReferer("http://FINANZAS.tailnet.ts.net:8080")).isEqualTo("/");
    }

    @Test
    void switchLocale_rejectsAbsoluteReferer_withDifferentPort() {
        assertThat(switchWithReferer("http://finanzas.tailnet.ts.net:9090/transactions"))
                .isEqualTo("/dashboard");
    }

    @Test
    void switchLocale_rejectsAbsoluteReferer_withDefaultPortWhenServerRunsOn8080() {
        assertThat(switchWithReferer("http://finanzas.tailnet.ts.net/transactions"))
                .isEqualTo("/dashboard");
    }

    @Test
    void switchLocale_rejectsAbsoluteReferer_withForeignHost() {
        assertThat(switchWithReferer("http://evil.example.com:8080/transactions"))
                .isEqualTo("/dashboard");
    }

    @Test
    void switchLocale_rejectsAbsoluteReferer_withUserInfoTrick() {
        assertThat(switchWithReferer("http://finanzas.tailnet.ts.net:8080@evil.example.com/x"))
                .isEqualTo("/dashboard");
    }

    @Test
    void switchLocale_rejectsReferer_withBackslashTricks() {
        assertThat(switchWithReferer("/\\evil.example.com/steal")).isEqualTo("/dashboard");
        assertThat(switchWithReferer("http://finanzas.tailnet.ts.net:8080/\\evil.example.com"))
                .isEqualTo("/dashboard");
    }

    @Test
    void switchLocale_rejectsNonHttpScheme() {
        assertThat(switchWithReferer("javascript:alert(1)")).isEqualTo("/dashboard");
    }

    @Test
    void switchLocale_redirectsVerbatim_whenRefererQueryContainsBraces() throws Exception {
        LocaleController controller = controller();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", "/transactions?a={y}");
        MockHttpServletResponse response = new MockHttpServletResponse();

        controller.switchLocale("it", request, response).render(java.util.Map.of(), request, response);

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl()).isEqualTo("/transactions?a={y}");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
            "/register?token=SECRET|/register",
            "http://localhost/register?token=SECRET|/register",
            "http://localhost/reset?token=SECRET|/reset",
            "/register/?token=SECRET&x=1|/register/",
            "/reset/abc?token=SECRET|/reset/abc",
            "/registered?token=keep|/registered?token=keep",
            "/dashboard?token=keep|/dashboard?token=keep"})
    void switchLocale_dropsTheQueryOfTokenBearingPages(String referer, String expected) {
        LocaleController controller = controller();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", referer);
        MockHttpServletResponse response = new MockHttpServletResponse();

        String target = controller.switchLocale("it", request, response).getUrl();

        assertThat(target).isEqualTo(expected).doesNotContain("SECRET");
    }
}
