package com.misfinanzas.expensetracker.security;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;

/**
 * Ends every way a user can come back without a password: their remember-me
 * tokens are deleted and their live sessions are expired (the concurrency
 * filter logs them out on their next request). Used when an account is
 * disabled or its password changes.
 *
 * <p>Limitations: the session registry is in memory, so this holds for a
 * single instance only (sessions do not survive a restart anyway, while the
 * remember-me tokens are in the database and are always removed). A login that
 * was already in flight when the account changed could register a session
 * while the first pass runs, so the pass is repeated once; the account status
 * check already refuses any login that starts after the change is committed.
 * A persistent per-user "sessions valid after" marker would close the window
 * completely but needs a migration, which is not worth it for one instance.
 */
public class SessionRevoker {

    private static final int PASSES = 2;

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
        for (int pass = 0; pass < PASSES; pass++) {
            rememberMeTokens.removeUserTokens(email); // first, so an expired session cannot be re-created from a token
            expireSessions(userId, keepSessionId);
        }
    }

    private void expireSessions(long userId, String keepSessionId) {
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
