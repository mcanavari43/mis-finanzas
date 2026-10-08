package com.misfinanzas.expensetracker.security;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;

/**
 * Ends every way a user can come back without a password: their remember-me
 * tokens are deleted and their live sessions are expired (the concurrency
 * filter logs them out on their next request). Used when an account is
 * disabled or its password changes. The session registry is in memory, so
 * this holds for a single instance.
 */
public class SessionRevoker {

    private final SessionRegistry sessionRegistry;
    private final PersistentTokenRepository rememberMeTokens;

    public SessionRevoker(SessionRegistry sessionRegistry, PersistentTokenRepository rememberMeTokens) {
        this.sessionRegistry = sessionRegistry;
        this.rememberMeTokens = rememberMeTokens;
    }

    /**
     * @param email         the account's login name (immutable), the key of its remember-me tokens
     * @param keepSessionId a session to leave alone (the one making the change), or null for none
     */
    public void revokeAll(long userId, String email, String keepSessionId) {
        rememberMeTokens.removeUserTokens(email);
        for (Object principal : sessionRegistry.getAllPrincipals()) {
            if (principal instanceof AppUserPrincipal account && account.getUserId() == userId) {
                for (SessionInformation session : sessionRegistry.getAllSessions(principal, false)) {
                    if (!session.getSessionId().equals(keepSessionId)) {
                        session.expireNow();
                    }
                }
            }
        }
    }
}
