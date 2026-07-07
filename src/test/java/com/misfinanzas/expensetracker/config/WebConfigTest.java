package com.misfinanzas.expensetracker.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class WebConfigTest {

    private final WebConfig webConfig = new WebConfig();

    @Test
    void localeResolver_defaultsToSpanish_whenNoSessionLocaleSet() {
        LocaleResolver resolver = webConfig.localeResolver();

        Locale resolved = resolver.resolveLocale(new MockHttpServletRequest());

        assertThat(resolved).isEqualTo(Locale.forLanguageTag("es"));
    }

    @Test
    void localeChangeInterceptor_usesLangRequestParam() {
        LocaleChangeInterceptor interceptor = webConfig.localeChangeInterceptor();

        assertThat(interceptor.getParamName()).isEqualTo("lang");
    }
}
