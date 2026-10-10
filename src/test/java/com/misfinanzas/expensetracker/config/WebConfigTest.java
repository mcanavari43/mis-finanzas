package com.misfinanzas.expensetracker.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;

import com.misfinanzas.expensetracker.security.CurrentUserIdArgumentResolver;
import com.misfinanzas.expensetracker.web.LanguageCookieLocaleResolver;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class WebConfigTest {

    private final WebConfig webConfig = new WebConfig();

    @Test
    void localeResolver_followsTheBrowserAndTheLangCookie_andDefaultsToSpanish() {
        LocaleResolver resolver = webConfig.localeResolver();

        Locale resolved = resolver.resolveLocale(new MockHttpServletRequest());

        assertThat(resolver).isInstanceOf(LanguageCookieLocaleResolver.class);
        assertThat(resolved).isEqualTo(Locale.forLanguageTag("es"));
    }

    @Test
    void localeChangeInterceptor_usesLangRequestParam() {
        LocaleChangeInterceptor interceptor = webConfig.localeChangeInterceptor();

        assertThat(interceptor.getParamName()).isEqualTo("lang");
    }

    @Test
    void webManifestMimeMapping_registersManifestMediaTypeAndKeepsDefaults() {
        TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory();

        webConfig.webManifestMimeMapping().customize(factory);

        assertThat(factory.getMimeMappings().get("webmanifest")).isEqualTo("application/manifest+json");
        assertThat(factory.getMimeMappings().get("css")).isEqualTo("text/css");
        assertThat(factory.getMimeMappings().get("png")).isEqualTo("image/png");
    }

    @Test
    void registersTheCurrentUserIdArgumentResolver() {
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();

        webConfig.addArgumentResolvers(resolvers);

        assertThat(resolvers).hasSize(1).hasOnlyElementsOfType(CurrentUserIdArgumentResolver.class);
    }
}
