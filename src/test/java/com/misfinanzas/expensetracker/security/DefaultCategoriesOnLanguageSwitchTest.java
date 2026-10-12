package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.service.CategoryService;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultCategoriesOnLanguageSwitchTest {

    private final CategoryService categories = mock(CategoryService.class);
    private final DefaultCategoriesOnLanguageSwitch hook = new DefaultCategoriesOnLanguageSwitch(categories);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(long userId) {
        AppUserPrincipal principal = TestUsers.principal(userId);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    @Test
    void translatesTheSignedInAccountsDefaultCategoriesIntoTheChosenLanguage() {
        signIn(7);

        hook.accept(Locale.forLanguageTag("es"));

        verify(categories).translateDefaults(7L, Locale.forLanguageTag("es"));
    }

    @Test
    void anAnonymousVisitorChangesNothing() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
                AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        hook.accept(Locale.ITALIAN);
        SecurityContextHolder.clearContext();
        hook.accept(Locale.ITALIAN);

        verifyNoInteractions(categories);
    }

    @Test
    void anUnsupportedLanguageChangesNothing() {
        signIn(7);

        hook.accept(Locale.forLanguageTag("fr"));
        hook.accept(null);

        verifyNoInteractions(categories);
    }

    @Test
    void aFailureNeverStopsTheLanguageSwitch() {
        signIn(7);
        when(categories.translateDefaults(anyLong(), any())).thenThrow(new IllegalStateException("database down"));

        assertThatCode(() -> hook.accept(Locale.ITALIAN)).doesNotThrowAnyException();
    }
}
