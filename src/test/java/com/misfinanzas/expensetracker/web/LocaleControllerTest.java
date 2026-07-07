package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.LocaleResolver;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class LocaleControllerTest {

    @Mock
    private LocaleResolver localeResolver;

    @Test
    void switchLocale_setsResolvedLocaleAndRedirectsBackToReferer() {
        LocaleController controller = new LocaleController(localeResolver);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", "/dashboard?period=2026-06");
        MockHttpServletResponse response = new MockHttpServletResponse();

        String view = controller.switchLocale("it", request, response);

        verify(localeResolver).setLocale(request, response, Locale.forLanguageTag("it"));
        assertThat(view).isEqualTo("redirect:/dashboard?period=2026-06");
    }

    @Test
    void switchLocale_fallsBackToDashboard_whenRefererIsAbsoluteExternalUrl() {
        LocaleController controller = new LocaleController(localeResolver);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", "https://evil.example.com/steal");
        MockHttpServletResponse response = new MockHttpServletResponse();

        String view = controller.switchLocale("it", request, response);

        assertThat(view).isEqualTo("redirect:/dashboard");
    }

    @Test
    void switchLocale_fallsBackToDashboard_whenRefererIsProtocolRelativeUrl() {
        LocaleController controller = new LocaleController(localeResolver);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Referer", "//evil.example.com/steal");
        MockHttpServletResponse response = new MockHttpServletResponse();

        String view = controller.switchLocale("it", request, response);

        assertThat(view).isEqualTo("redirect:/dashboard");
    }

    @Test
    void switchLocale_redirectsToDashboard_whenNoRefererHeader() {
        LocaleController controller = new LocaleController(localeResolver);
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        String view = controller.switchLocale("es", request, response);

        verify(localeResolver).setLocale(request, response, Locale.forLanguageTag("es"));
        assertThat(view).isEqualTo("redirect:/dashboard");
    }
}
