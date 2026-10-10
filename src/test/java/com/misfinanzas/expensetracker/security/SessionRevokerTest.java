package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class SessionRevokerTest {

    private final SessionRegistryImpl registry = new SessionRegistryImpl();
    private final PersistentTokenRepository tokens = mock(PersistentTokenRepository.class);
    private final SessionRevoker revoker = new SessionRevoker(registry, tokens);
    private final AppUserPrincipal ana = TestUsers.principal(1);
    private final AppUserPrincipal ben = TestUsers.principal(2);

    private boolean expired(String sessionId) {
        return registry.getSessionInformation(sessionId).isExpired();
    }

    @Test
    void expiresEverySessionOfTheUserAndDeletesItsRememberMeTokens() {
        registry.registerNewSession("ana-1", ana);
        registry.registerNewSession("ana-2", TestUsers.principal(1)); // another login, equal principal
        registry.registerNewSession("ben-1", ben);

        revoker.revokeAll(ana.getUserId(), ana.getUsername(), null);

        assertThat(expired("ana-1")).isTrue();
        assertThat(expired("ana-2")).isTrue();
        assertThat(expired("ben-1")).isFalse();
        verify(tokens, times(2)).removeUserTokens(ana.getUsername());
        verify(tokens, never()).removeUserTokens(ben.getUsername());
    }

    @Test
    void keepsTheSessionItIsToldToKeep() {
        registry.registerNewSession("ana-1", ana);
        registry.registerNewSession("ana-2", ana);

        revoker.revokeAll(ana.getUserId(), ana.getUsername(), "ana-2");

        assertThat(expired("ana-1")).isTrue();
        assertThat(expired("ana-2")).isFalse();
        verify(tokens, times(2)).removeUserTokens(ana.getUsername());
    }

    @Test
    void aUserWithoutSessionsStillLosesItsRememberMeTokens() {
        revoker.revokeAll(ana.getUserId(), ana.getUsername(), null);

        verify(tokens, times(2)).removeUserTokens(ana.getUsername());
    }

    @Test
    void aSessionThatAppearsWhileRevokingIsCaughtBySecondPass() {
        AtomicBoolean raced = new AtomicBoolean();
        SessionRegistryImpl racy = new SessionRegistryImpl() {
            @Override
            public List<SessionInformation> getAllSessions(Object principal, boolean includeExpired) {
                List<SessionInformation> sessions = super.getAllSessions(principal, includeExpired);
                if (raced.compareAndSet(false, true)) {
                    registerNewSession("late", ana); // a login that was in flight while the account was disabled
                }
                return sessions;
            }
        };
        racy.registerNewSession("ana-1", ana);

        new SessionRevoker(racy, tokens).revokeAll(ana.getUserId(), ana.getUsername(), null);

        assertThat(racy.getSessionInformation("ana-1").isExpired()).isTrue();
        assertThat(racy.getSessionInformation("late").isExpired()).isTrue();
        verify(tokens, times(2)).removeUserTokens(ana.getUsername());
    }
}
