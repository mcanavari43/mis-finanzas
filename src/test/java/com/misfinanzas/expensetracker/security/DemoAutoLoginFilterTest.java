package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.support.TestUsers;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class DemoAutoLoginFilterTest {

    private final AppUserPrincipal demo = TestUsers.principal(7);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private AtomicReference<Authentication> run(DemoAutoLoginFilter filter, MockHttpServletRequest request)
            throws Exception {
        AtomicReference<Authentication> seen = new AtomicReference<>();
        FilterChain chain = (req, res) -> seen.set(SecurityContextHolder.getContext().getAuthentication());
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return seen;
    }

    @Test
    void authenticatesTheRequestAsTheDemoUser() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/dashboard");

        Authentication seen = run(new DemoAutoLoginFilter(() -> demo), request).get();

        assertThat(seen).isNotNull();
        assertThat(seen.isAuthenticated()).isTrue();
        assertThat(seen.getPrincipal()).isEqualTo(demo);
        assertThat(seen.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_USER");
    }

    @Test
    void doesNotKeepTheLoginPastTheRequestNorCreateASession() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/dashboard");

        run(new DemoAutoLoginFilter(() -> demo), request);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    void leavesAnExistingAuthenticationAlone() throws Exception {
        AppUserPrincipal other = TestUsers.principal(9);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(other, null, other.getAuthorities()));

        Authentication seen = run(new DemoAutoLoginFilter(() -> demo),
                new MockHttpServletRequest("GET", "/dashboard")).get();

        assertThat(seen.getPrincipal()).isEqualTo(other);
    }

    @Test
    void failsClosedWhenTheDemoUserCannotBeResolved() {
        DemoAutoLoginFilter filter = new DemoAutoLoginFilter(() -> {
            throw new IllegalStateException("no demo user");
        });
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/dashboard");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> filter.doFilter(request,
                new MockHttpServletResponse(), new MockFilterChain())).isInstanceOf(IllegalStateException.class);
    }
}
