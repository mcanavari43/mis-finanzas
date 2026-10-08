package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.UserRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.ServletWebRequest;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CurrentUserIdArgumentResolverTest {

    @SuppressWarnings("unused")
    void handler(@CurrentUserId long annotated, long plain, @CurrentUserId String wrongType) {
    }

    private final CurrentUserIdArgumentResolver resolver = new CurrentUserIdArgumentResolver();

    private MethodParameter parameter(int index) throws NoSuchMethodException {
        Method method = CurrentUserIdArgumentResolverTest.class.getDeclaredMethod("handler", long.class,
                long.class, String.class);
        return new MethodParameter(method, index);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void supportsOnlyAnnotatedLongParameters() throws Exception {
        assertThat(resolver.supportsParameter(parameter(0))).isTrue();
        assertThat(resolver.supportsParameter(parameter(1))).isFalse();
        assertThat(resolver.supportsParameter(parameter(2))).isFalse();
    }

    @Test
    void resolvesTheUserIdOfTheAuthenticatedPrincipal() throws Exception {
        AppUserPrincipal principal = new AppUserPrincipal(42, "ana@example.com", "h", UserRole.USER, true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

        Object resolved = resolver.resolveArgument(parameter(0), null, new ServletWebRequest(
                new org.springframework.mock.web.MockHttpServletRequest()), null);

        assertThat(resolved).isEqualTo(42L);
    }

    @Test
    void failsClosedWithoutAnyAuthentication() {
        assertThatThrownBy(() -> resolver.resolveArgument(parameter(0), null, null, null))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void failsClosedForAnAnonymousAuthentication() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key",
                "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        assertThatThrownBy(() -> resolver.resolveArgument(parameter(0), null, null, null))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }
}
