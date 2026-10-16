package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.PasswordPolicy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Turns an invitation into an account. Everything the visitor can get wrong
 * (email shape, password policy) is checked before any write, so a mistake
 * never costs them the invitation. The redemption and the user insert share one
 * transaction: a duplicate email violates {@code uk_users_email}, the
 * transaction rolls back, and the token stays usable.
 *
 * <p>Accepted by design (review item, spec Q1): whoever holds a valid invitation can learn that an
 * email is already registered. Invitees are trusted; the throttle bounds probing.
 */
public class RegistrationService {

    static final int MAX_EMAIL_LENGTH = 254;
    private static final Pattern EMAIL_SHAPE = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

    private final AccountTokenService tokens;
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final CategoryNormalizer categories;
    private final AccountAuditRecorder audit;

    public RegistrationService(AccountTokenService tokens, UserRepository users, PasswordEncoder encoder,
                               PasswordPolicy policy, PlatformTransactionManager transactionManager, Clock clock,
                               CategoryNormalizer categories, AccountAuditRecorder audit) {
        this.tokens = tokens;
        this.users = users;
        this.encoder = encoder;
        this.policy = policy;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.categories = categories;
        this.audit = audit;
    }

    /** Registers a USER account for the invitation, with the default categories of the default language. */
    public void register(String rawToken, String email, String password) {
        register(rawToken, email, password, DefaultCategories.DEFAULT_LOCALE);
    }

    /**
     * Registers a USER account for the invitation. In the same transaction the account gets the default
     * categories of {@code locale} (the language the visitor is using), so a failed registration seeds nothing.
     *
     * @throws RegistrationRejectedException when the email or password is unacceptable, the email is taken, or the
     *                                       invitation is unknown, used, revoked or expired
     */
    public void register(String rawToken, String email, String password, Locale locale) {
        String normalized = normalize(email);
        if (!validEmail(normalized)) {
            throw new RegistrationRejectedException("email", "register.email.invalid");
        }
        List<PasswordPolicy.Violation> violations = policy.check(password, normalized);
        if (!violations.isEmpty()) {
            throw new RegistrationRejectedException("password", passwordKey(violations.get(0)));
        }
        // Cheap read-only gate so a request without a usable invitation never pays for BCrypt.
        // The atomic redeem below stays authoritative (the link may be spent in between).
        if (!tokens.isRedeemable(rawToken, TokenPurpose.INVITATION)) {
            throw new RegistrationRejectedException("token", "register.token.invalid");
        }
        String hash = encoder.encode(password);
        try {
            transaction.executeWithoutResult(status -> {
                if (!tokens.redeem(rawToken, TokenPurpose.INVITATION)) {
                    throw new RegistrationRejectedException("token", "register.token.invalid");
                }
                User user = users.saveAndFlush(new User(normalized, hash, UserRole.USER, clock.instant()));
                categories.seedDefaults(user.getId(), locale);
                // Same transaction: the entry exists only if the account does. The actor is the new user and the
                // detail a reference to the invitation (its note is read from the invitation, not copied).
                String invitation = tokens.find(rawToken).map(AccountToken::getId)
                        .map(AccountAuditRecorder::invitationRef).orElse(null);
                audit.record(user.getId(), null, AuditAction.INVITATION_USED, invitation);
            });
        } catch (DataIntegrityViolationException e) {
            // uk_users_email: the transaction has rolled back, so the invitation was not consumed.
            throw new RegistrationRejectedException("email", "register.email.taken");
        }
    }

    private static String normalize(String email) {
        return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    }

    private static boolean validEmail(String email) {
        return isPlausibleEmail(email);
    }

    /**
     * The email shape every account must have (name@domain.tld, at most 254 characters), shared with
     * the admin bootstrap so no account is ever created that the type=email sign-in field would refuse.
     *
     * @param email an already stripped and lower-cased address
     */
    public static boolean isPlausibleEmail(String email) {
        return email != null && email.length() <= MAX_EMAIL_LENGTH && EMAIL_SHAPE.matcher(email).matches();
    }

    private static String passwordKey(PasswordPolicy.Violation violation) {
        return switch (violation) {
            case TOO_SHORT -> "register.password.tooShort";
            case TOO_LONG, TOO_MANY_BYTES -> "register.password.tooLong";
            case EQUALS_EMAIL -> "register.password.equalsEmail";
            case COMMON -> "register.password.common";
        };
    }
}
