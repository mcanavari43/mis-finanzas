package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.AccountTokenService.IssuedToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;

/**
 * "Forgot password": emails the owner of an account the same single-use reset link the admin panel issues
 * ({@link AccountTokenService#issuePasswordReset}), with the account itself as its creator.
 *
 * <p>The caller must not be able to tell a known address from an unknown one, by the answer or by the time it
 * takes. So {@link #request} only validates the shape of the input and queues the work on the executor; the
 * lookup, the token, the audit entries and the SMTP exchange all happen there, and the caller never hears how it
 * went. An unknown, disabled or unverified account is dropped without a trace. Earlier pending links of the account are left
 * alone: revoking them would let anyone who knows an address cancel the link its owner has just been sent.
 *
 * <p>Neither the address nor the link is ever logged, and the audit entries are references to the account only.
 */
public class PasswordResetRequestService {

    static final String RESET_PATH = "/reset";
    /** The longest address worth looking up ({@code users.email} is 254 characters). */
    static final int MAX_EMAIL_LENGTH = 254;

    private static final Logger log = LoggerFactory.getLogger(PasswordResetRequestService.class);

    private final UserRepository users;
    private final AccountTokenService tokens;
    private final AccountAuditRecorder audit;
    private final EmailSender emails;
    private final MessageSource messages;
    private final EmailComposer composer;
    private final PublicBaseUrl baseUrl;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Executor executor;

    public PasswordResetRequestService(UserRepository users, AccountTokenService tokens, AccountAuditRecorder audit,
                                       EmailSender emails, MessageSource messages, EmailComposer composer,
                                       PublicBaseUrl baseUrl, PlatformTransactionManager transactionManager,
                                       Clock clock, Executor executor) {
        this.users = users;
        this.tokens = tokens;
        this.audit = audit;
        this.emails = emails;
        this.messages = messages;
        this.composer = composer;
        this.baseUrl = baseUrl;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.executor = executor;
    }

    /**
     * Asks for a reset link for the address. Returns at once, whatever the address; with no mail server configured
     * (the same for everybody) nothing is created.
     *
     * @param locale the visitor's language: Italian, or Spanish for anything else
     */
    public void request(String email, Locale locale) {
        if (!emails.enabled() || email == null) {
            return;
        }
        String address = email.strip().toLowerCase(Locale.ROOT);
        if (address.isEmpty() || address.length() > MAX_EMAIL_LENGTH) {
            return;
        }
        Locale language = EmailComposer.languageOf(locale);
        executor.execute(() -> process(address, language));
    }

    private void process(String address, Locale language) {
        try {
            // An unverified address (open sign-up, issue #183) gets nothing: whoever registered it may not own it.
            User user = users.findByEmail(address).filter(User::isEnabled).filter(User::isEmailVerified)
                    .orElse(null);
            if (user == null) {
                return;
            }
            IssuedToken token = transaction.execute(status -> {
                IssuedToken issued = tokens.issuePasswordReset(user.getId(), user.getId());
                audit.record(null, user.getId(), AuditAction.RESET_REQUESTED);
                return issued;
            });
            emails.send(compose(user.getEmail(), token, language));
            audit.record(null, user.getId(), AuditAction.RESET_EMAIL_SENT);
        } catch (RuntimeException e) {
            // Class name only: provider and driver messages can echo the address.
            log.warn("A password reset email could not be sent ({})", e.getClass().getSimpleName());
        }
    }

    private OutboundEmail compose(String to, IssuedToken token, Locale language) {
        long hours = Math.max(1, (Duration.between(clock.instant(), token.expiresAt()).toSeconds() + 3599) / 3600);
        EmailContent content = new EmailContent(text("subject", language), text("greeting", language),
                text("message", language), text("cta", language), baseUrl.link(RESET_PATH, token.rawToken()),
                List.of(messages.getMessage("mail.reset.note.expiry", new Object[] {hours}, language),
                        text("note.ignore", language)));
        return composer.compose(to, language, content);
    }

    private String text(String key, Locale language) {
        return messages.getMessage("mail.reset." + key, null, language);
    }
}
