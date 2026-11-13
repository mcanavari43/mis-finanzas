package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.AccountTokenService.IssuedToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Executor;

/**
 * Email verification for accounts whose address nobody has vouched for (open sign-up, issue #183). Invitation and
 * admin accounts are created verified and never come here.
 *
 * <p>An unverified account works normally, sees a banner asking to verify, and gets no "forgot password" email.
 * The link is an {@code EMAIL_VERIFICATION} account token: single use, expiring
 * ({@code app.tokens.verification-ttl}), only its hash stored. Opening it marks the address verified.
 *
 * <p>Entry points:
 * <ul>
 *   <li>{@link #startVerification} — right after an unverified account is created (or, later, when a guest
 *       account gets an address): revokes earlier pending links and sends a fresh one.</li>
 *   <li>{@link #resend} — the banner's button; at most {@value #RESEND_LIMIT} links per
 *       {@link #RESEND_WINDOW} and one per {@link #RESEND_COOLDOWN}, the first one included.</li>
 *   <li>{@link #verify} — the link itself.</li>
 * </ul>
 *
 * <p>The email leaves on the mail executor, after the surrounding transaction commits, so a rolled-back sign-up
 * sends nothing and the request does not wait for SMTP. Neither the address nor the link is ever logged.
 */
public class EmailVerificationService {

    public static final String VERIFY_PATH = "/verify-email";
    static final int RESEND_LIMIT = 3;
    static final Duration RESEND_WINDOW = Duration.ofHours(1);
    static final Duration RESEND_COOLDOWN = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(EmailVerificationService.class);

    /** What {@link #verify} did with a link. */
    public enum Outcome {
        /** This call verified the address. */
        VERIFIED,
        /** The link cannot be used any more but its account is verified (a second click, or a mail scanner first). */
        ALREADY_VERIFIED,
        /** A genuine verification link that is past its expiry and was never used. */
        EXPIRED,
        /** Unknown, revoked, of another purpose, or used without the account being verified. */
        INVALID
    }

    /** What {@link #resend} did. */
    public enum ResendOutcome {
        SENT,
        ALREADY_VERIFIED,
        RATE_LIMITED,
        /** No mail server is configured: nothing can be sent. */
        UNAVAILABLE
    }

    private final UserRepository users;
    private final AccountTokenService tokens;
    private final EmailSender emails;
    private final MessageSource messages;
    private final EmailComposer composer;
    private final PublicBaseUrl baseUrl;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Executor executor;

    public EmailVerificationService(UserRepository users, AccountTokenService tokens, EmailSender emails,
                                    MessageSource messages, EmailComposer composer, PublicBaseUrl baseUrl,
                                    PlatformTransactionManager transactionManager, Clock clock, Executor executor) {
        this.users = users;
        this.tokens = tokens;
        this.emails = emails;
        this.messages = messages;
        this.composer = composer;
        this.baseUrl = baseUrl;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.executor = executor;
    }

    /**
     * Starts verifying the address of a freshly created (or freshly addressed) unverified account: earlier
     * pending links stop working and a new one is emailed. Call it inside the transaction that created the
     * account; the link is stored in that transaction and the email leaves only once it commits.
     * With no mail server configured nothing happens and the account stays unverified.
     *
     * @param user   a saved account created with {@link User#unverified}
     * @param locale the visitor's language: Italian, or Spanish for anything else
     * @throws IllegalStateException when the account is unsaved or already verified (a wrong constructor)
     */
    public void startVerification(User user, Locale locale) {
        if (user.getId() == null) {
            throw new IllegalStateException("Save the account before starting its email verification");
        }
        if (user.isEmailVerified()) {
            throw new IllegalStateException("The account's email is already verified; create it with User.unverified");
        }
        if (!emails.enabled()) {
            log.info("No mail server configured: account {} stays unverified", user.getId());
            return;
        }
        transaction.executeWithoutResult(status -> {
            tokens.revokePendingVerifications(user.getId());
            IssuedToken token = tokens.issueEmailVerification(user.getId());
            sendAfterCommit(user.getEmail(), token, EmailComposer.languageOf(locale));
        });
    }

    /**
     * Sends another link to a signed-in, still unverified account. Earlier links keep working until they expire.
     * Concurrent requests of one account serialize on its row, so the limit cannot be raced.
     */
    public ResendOutcome resend(long userId, Locale locale) {
        if (!emails.enabled()) {
            return ResendOutcome.UNAVAILABLE;
        }
        return transaction.execute(status -> {
            User user = users.findForUpdateById(userId).orElseThrow(
                    () -> new IllegalStateException("No account " + userId));
            if (user.isEmailVerified()) {
                return ResendOutcome.ALREADY_VERIFIED;
            }
            if (tokens.countIssuedWithin(userId, TokenPurpose.EMAIL_VERIFICATION, RESEND_COOLDOWN) > 0
                    || tokens.countIssuedWithin(userId, TokenPurpose.EMAIL_VERIFICATION, RESEND_WINDOW)
                    >= RESEND_LIMIT) {
                return ResendOutcome.RATE_LIMITED;
            }
            IssuedToken token = tokens.issueEmailVerification(userId);
            sendAfterCommit(user.getEmail(), token, EmailComposer.languageOf(locale));
            return ResendOutcome.SENT;
        });
    }

    /** True while the account exists and has not verified its address (for the banner). */
    public boolean isUnverified(long userId) {
        return users.isEmailUnverified(userId);
    }

    /** Redeems a verification link and marks its account verified. */
    public Outcome verify(String rawToken) {
        Optional<AccountToken> found = tokens.find(rawToken)
                .filter(token -> token.getPurpose() == TokenPurpose.EMAIL_VERIFICATION);
        if (found.isEmpty()) {
            return Outcome.INVALID;
        }
        AccountToken token = found.get();
        long userId = token.getUserId();
        return transaction.execute(status -> {
            if (tokens.redeem(rawToken, TokenPurpose.EMAIL_VERIFICATION)) {
                users.markEmailVerified(userId, clock.instant());
                return Outcome.VERIFIED;
            }
            // Not redeemable. Saying so is harmless when the account is verified anyway: the visitor holds a
            // genuine link of it, and a mail scanner may have opened the link first.
            if (users.findById(userId).map(User::isEmailVerified).orElse(false)) {
                return Outcome.ALREADY_VERIFIED;
            }
            boolean expired = token.getUsedAt() == null && token.getRevokedAt() == null
                    && !token.getExpiresAt().isAfter(clock.instant());
            return expired ? Outcome.EXPIRED : Outcome.INVALID;
        });
    }

    private void sendAfterCommit(String to, IssuedToken token, Locale language) {
        Runnable send = () -> executor.execute(() -> send(to, token, language));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }

    private void send(String to, IssuedToken token, Locale language) {
        try {
            emails.send(compose(to, token, language));
        } catch (RuntimeException e) {
            // Class name only: provider and driver messages can echo the address.
            log.warn("An email verification message could not be sent ({})", e.getClass().getSimpleName());
        }
    }

    private OutboundEmail compose(String to, IssuedToken token, Locale language) {
        Instant now = clock.instant();
        long hours = Math.max(1, (Duration.between(now, token.expiresAt()).toSeconds() + 3599) / 3600);
        EmailContent content = new EmailContent(text("subject", language), text("greeting", language),
                text("message", language), text("cta", language), baseUrl.link(VERIFY_PATH, token.rawToken()),
                List.of(messages.getMessage("mail.verify.note.expiry", new Object[] {hours}, language),
                        text("note.ignore", language)));
        return composer.compose(to, language, content);
    }

    private String text(String key, Locale language) {
        return messages.getMessage("mail.verify." + key, null, language);
    }
}
