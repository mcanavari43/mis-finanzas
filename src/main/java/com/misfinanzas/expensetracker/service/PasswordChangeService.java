package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.PasswordPolicy;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.SessionRevoker;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.BooleanSupplier;

/**
 * The only path that changes an existing account's password: the signed-in user's own change
 * ({@link #change}) and the redemption of a reset link ({@link PasswordResetService}) both end in
 * {@link #apply}. In one transaction it stores the BCrypt hash and revokes every pending reset
 * link of the account; after the commit it ends the account's remember-me tokens and its sessions
 * (all but the one making the change, if any), so a stolen session or cookie dies with the old password.
 *
 * <p>Registration sets the first password through the same {@link PasswordPolicy} instead.
 */
public class PasswordChangeService {

    static final int ATTEMPT_LIMIT = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final UserRepository users;
    private final AccountTokenService tokens;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final SessionRevoker sessionRevoker;
    private final RateLimiter limiter;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public PasswordChangeService(UserRepository users, AccountTokenService tokens, PasswordEncoder encoder,
                                 PasswordPolicy policy, SessionRevoker sessionRevoker, RateLimiter limiter,
                                 PlatformTransactionManager transactionManager, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.encoder = encoder;
        this.policy = policy;
        this.sessionRevoker = sessionRevoker;
        this.limiter = limiter;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /**
     * Changes the password of a signed-in user. Every attempt counts against
     * {@value #ATTEMPT_LIMIT} per 15 minutes for that user, right or wrong.
     *
     * @param keepSessionId the session making the change (it stays signed in), or null for none
     * @throws PasswordRejectedException when throttled, when the current password is wrong or when the new one
     *                                   violates the policy
     * @throws NoSuchElementException    when the user does not exist
     */
    public void change(long userId, String currentPassword, String newPassword, String keepSessionId) {
        if (!limiter.tryAcquire("password:" + userId, ATTEMPT_LIMIT, WINDOW)) {
            throw new PasswordRejectedException("throttle", "settings.password.throttled");
        }
        User user = users.findById(userId).orElseThrow(() -> new NoSuchElementException("No such user"));
        if (currentPassword == null || currentPassword.isEmpty()
                || !encoder.matches(currentPassword, user.getPasswordHash())) {
            throw new PasswordRejectedException("currentPassword", "settings.password.current.invalid");
        }
        apply(user, newPassword, keepSessionId, null, false);
    }

    /**
     * Validates, stores and revokes (see the class comment).
     *
     * @param claim       run first, inside the transaction; when it returns false nothing is changed (a reset link
     *                    redeems itself here), or null for none
     * @param markByAdmin whether the account is flagged as reset through an admin-issued link
     */
    void apply(User user, String newPassword, String keepSessionId, BooleanSupplier claim, boolean markByAdmin) {
        List<PasswordPolicy.Violation> violations = policy.check(newPassword, user.getEmail());
        if (!violations.isEmpty()) {
            throw PasswordRejectedException.of(violations.get(0));
        }
        long userId = user.getId();
        String hash = encoder.encode(newPassword); // outside the transaction: no row lock is held while hashing
        transaction.executeWithoutResult(status -> {
            if (claim != null && !claim.getAsBoolean()) {
                throw new PasswordRejectedException("token", "reset.token.invalid");
            }
            if (markByAdmin) {
                users.updatePasswordHashByAdminReset(userId, hash, clock.instant());
            } else {
                users.updatePasswordHash(userId, hash);
            }
            tokens.revokePendingPasswordResets(userId);
        });
        sessionRevoker.revokeAll(userId, user.getEmail(), keepSessionId);
    }
}
