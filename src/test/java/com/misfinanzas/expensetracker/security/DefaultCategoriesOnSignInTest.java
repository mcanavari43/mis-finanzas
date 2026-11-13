package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.web.LanguageCookieLocaleResolver;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultCategoriesOnSignInTest {

    private final CategoryService categories = mock(CategoryService.class);
    private final DefaultCategoriesOnSignIn hook =
            new DefaultCategoriesOnSignIn(categories, new LanguageCookieLocaleResolver());

    @Test
    void seedsTheSignedInAccountInTheLanguageOfTheBrowser() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Accept-Language", "it-IT,it;q=0.9");

        hook.accept(request, TestUsers.principal(7));

        verify(categories).seedDefaultsIfEmpty(7L, Locale.forLanguageTag("it"));
    }

    @Test
    void theLanguageCookieWinsOverTheBrowser() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Accept-Language", "it");
        request.setCookies(new Cookie(LanguageCookieLocaleResolver.COOKIE_NAME, "es"));

        hook.accept(request, TestUsers.principal(7));

        verify(categories).seedDefaultsIfEmpty(7L, Locale.forLanguageTag("es"));
    }

    @Test
    void anAdminAccountIsNeverSeeded() {
        hook.accept(new MockHttpServletRequest(), TestUsers.admin(7));

        verifyNoInteractions(categories);
    }

    @Test
    void aFailureNeverStopsTheSignIn() {
        when(categories.seedDefaultsIfEmpty(anyLong(), any())).thenThrow(new IllegalStateException("database down"));

        assertThatCode(() -> hook.accept(new MockHttpServletRequest(), TestUsers.principal(7)))
                .doesNotThrowAnyException();
    }
}
