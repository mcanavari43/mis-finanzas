package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.TestUsers;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserTonePreferenceResolverTest {

    private final UserRepository users = mock(UserRepository.class);
    private final MockEnvironment environment = new MockEnvironment();
    private final UserTonePreferenceResolver resolver =
            new UserTonePreferenceResolver(users, new CookieTonePreferenceResolver(), environment);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @BeforeEach
    void signIn() {
        signInAs(7);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void signInAs(long userId) {
        var principal = TestUsers.principal(userId);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    @Test
    void readsTheToneOfTheAuthenticatedUser_andIgnoresTheCookie() {
        when(users.findToneById(7)).thenReturn(Optional.of("angry"));
        request.setCookies(new Cookie("tone", "passive"));

        assertThat(resolver.resolve(request)).isEqualTo(Tone.ANGRY);
    }

    @Test
    void storesTheToneOnTheAuthenticatedUser_withoutSettingACookie() {
        resolver.store(request, response, Tone.PASSIVE);

        verify(users).updateTone(7, "passive");
        assertThat(response.getHeaders("Set-Cookie")).isEmpty();
    }

    @Test
    void theUserIsTakenFromThePrincipalNeverFromTheRequest() {
        request.setParameter("userId", "8");
        request.setParameter("id", "8");
        request.addHeader("X-User-Id", "8");
        when(users.findToneById(7)).thenReturn(Optional.of("passive"));

        assertThat(resolver.resolve(request)).isEqualTo(Tone.PASSIVE);
        resolver.store(request, response, Tone.ANGRY);

        verify(users).findToneById(7);
        verify(users).updateTone(7, "angry");
        verify(users, never()).findToneById(8);
        verify(users, never()).updateTone(8, "angry");
    }

    @Test
    void aMissingRowOrAnInvalidStoredValueMeansNormal() {
        when(users.findToneById(7)).thenReturn(Optional.empty());
        assertThat(resolver.resolve(request)).isEqualTo(Tone.NORMAL);

        when(users.findToneById(7)).thenReturn(Optional.of("<script>"));
        assertThat(resolver.resolve(request)).isEqualTo(Tone.NORMAL);
    }

    @Test
    void withoutAnAppUserTheCookieIsUsed() {
        SecurityContextHolder.clearContext();
        request.setCookies(new Cookie("tone", "angry"));

        assertThat(resolver.resolve(request)).isEqualTo(Tone.ANGRY);
        resolver.store(request, response, Tone.PASSIVE);

        assertThat(response.getHeader("Set-Cookie")).contains("tone=passive");
        verifyNoInteractions(users);
    }

    @Test
    void anAnonymousAuthenticationIsNotAnAppUser() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
                AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        request.setCookies(new Cookie("tone", "passive"));

        assertThat(resolver.resolve(request)).isEqualTo(Tone.PASSIVE);
        verifyNoInteractions(users);
    }

    @Test
    void inTheDemoEveryVisitorIsTheSameUser_soTheToneStaysInTheVisitorsCookie() {
        environment.setActiveProfiles("demo");
        request.setCookies(new Cookie("tone", "angry"));

        assertThat(resolver.resolve(request)).isEqualTo(Tone.ANGRY);
        resolver.store(request, response, Tone.PASSIVE);

        assertThat(response.getHeader("Set-Cookie")).contains("tone=passive");
        verify(users, never()).updateTone(anyLong(), anyString());
        verify(users, never()).findToneById(anyLong());
    }
}
