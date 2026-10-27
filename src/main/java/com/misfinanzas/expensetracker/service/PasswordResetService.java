package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.repository.UserRepository;

import java.util.Optional;

/**
 * Redeems a password-reset link: the account named by the link gets the chosen password, the link
 * is spent, the account's other pending links are revoked and every session and remember-me token
 * of the account ends. Nobody is signed in afterwards (the user goes to the login page).
 *
 * <p>Everything the user can get wrong (the password policy) is checked before any write, so a
 * mistake never costs them the link. An unknown, used, revoked, expired or foreign-purpose link, and
 * the link of a disabled account, are one and the same {@code reset.token.invalid} rejection.
 *
 * <p>A link an administrator issued flags the account on redemption ({@code users.password_reset_by_admin_at});
 * the user is told on their next sign-in (decision #119). A link the user asked for themselves
 * ({@link PasswordResetRequestService}, created by the account itself) does not: nobody else changed anything.
 */
public class PasswordResetService {

    private final AccountTokenService tokens;
    private final UserRepository users;
    private final PasswordChangeService passwordChange;
    private final AccountAuditRecorder audit;

    public PasswordResetService(AccountTokenService tokens, UserRepository users,
                                PasswordChangeService passwordChange, AccountAuditRecorder audit) {
        this.tokens = tokens;
        this.users = users;
        this.passwordChange = passwordChange;
        this.audit = audit;
    }

    /** Read-only check, for rendering the form; does not consume the link. */
    public boolean isRedeemable(String rawToken) {
        return usableTarget(rawToken).isPresent();
    }

    /**
     * The email of the account a usable link belongs to, for the username field of the form (so a password
     * manager files the new password under the right account). Read-only; empty when the link is unusable.
     */
    public Optional<String> accountEmail(String rawToken) {
        return usableTarget(rawToken).map(User::getEmail);
    }

    /**
     * @return the id of the account whose password changed
     * @throws PasswordRejectedException with field {@code token} when the link is unusable, or
     *                                   {@code newPassword} when the password breaks the policy (the link stays usable)
     */
    public long reset(String rawToken, String newPassword) {
        User user = usableTarget(rawToken).orElseThrow(PasswordResetService::invalidLink);
        boolean byAdmin = tokens.find(rawToken).map(token -> token.getCreatedBy() != user.getId()).orElse(true);
        // The claim runs inside the password change's transaction, so RESET_USED is recorded (actor: the user)
        // only together with the new password and rolls back with it.
        passwordChange.apply(user, newPassword, null, () -> {
            boolean claimed = tokens.redeem(rawToken, TokenPurpose.PASSWORD_RESET);
            if (claimed) {
                audit.record(user.getId(), null, AuditAction.RESET_USED);
            }
            return claimed;
        }, byAdmin);
        return user.getId();
    }

    private Optional<User> usableTarget(String rawToken) {
        return tokens.redeemableTarget(rawToken, TokenPurpose.PASSWORD_RESET)
                .flatMap(users::findById)
                .filter(User::isEnabled);
    }

    private static PasswordRejectedException invalidLink() {
        return new PasswordRejectedException("token", "reset.token.invalid");
    }
}
