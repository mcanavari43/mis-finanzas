package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.RegisterSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

import java.time.Clock;
import java.util.List;

/**
 * Signs a freshly registered account in, so the visitor lands on the app instead of typing the same email and
 * password again. It does what a form login does on success: a new session id (fixation), the session registered
 * (so revoking the account's sessions reaches it), a new CSRF token, the context stored in the session, and the
 * login time recorded. The account is read back by email, so only an existing, enabled account is signed in.
 */
public final class RegistrationSignIn {

    private final UserDetailsService accounts;
    private final UserRepository users;
    private final Clock clock;
    private final SessionAuthenticationStrategy sessionStrategy;
    private final SecurityContextRepository contextRepository = new HttpSessionSecurityContextRepository();
    private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

    public RegistrationSignIn(UserDetailsService accounts, SessionRegistry sessionRegistry, UserRepository users,
                              Clock clock) {
        this.accounts = accounts;
        this.users = users;
        this.clock = clock;
        this.sessionStrategy = new CompositeSessionAuthenticationStrategy(List.of(
                new ChangeSessionIdAuthenticationStrategy(),
                new RegisterSessionAuthenticationStrategy(sessionRegistry),
                new CsrfAuthenticationStrategy(new HttpSessionCsrfTokenRepository())));
    }

    /** Signs in the account just registered with {@code email}; it must exist and be enabled. */
    public void signIn(String email, HttpServletRequest request, HttpServletResponse response) {
        if (!(accounts.loadUserByUsername(email) instanceof AppUserPrincipal principal) || !principal.isEnabled()) {
            throw new IllegalStateException("The registered account cannot be signed in");
        }
        principal.eraseCredentials();
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null,
                principal.getAuthorities());
        request.getSession(); // a session to rotate: the anonymous visitor may not have one yet
        sessionStrategy.onAuthentication(authentication, request, response);
        SecurityContext context = holder.createEmptyContext();
        context.setAuthentication(authentication);
        holder.setContext(context);
        contextRepository.saveContext(context, request, response);
        users.recordLogin(principal.getUserId(), clock.instant());
    }
}
