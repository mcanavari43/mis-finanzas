package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;

/**
 * Tells the owner of an account, by email, that its password was just changed: after the signed-in user's own change
 * and after a reset link was redeemed (self-service or admin-issued). It is the safety net for the case where it was
 * not the owner.
 *
 * <p>The mail goes out on the executor, so a slow mail server never delays the request, and nothing about it reaches
 * the caller: a failure is logged by class name only (the address and the text are personal). It carries the time of
 * the change and a link to the "forgot password" page, never a token. With no mail server configured it does nothing.
 */
public class PasswordChangedNoticeService {

    static final String FORGOT_PASSWORD_PATH = "/forgot-password";

    private static final Logger log = LoggerFactory.getLogger(PasswordChangedNoticeService.class);

    private final UserRepository users;
    private final EmailSender emails;
    private final MessageSource messages;
    private final EmailComposer composer;
    private final PublicBaseUrl baseUrl;
    private final Clock clock;
    private final ZoneId zone;
    private final Executor executor;

    /** @param zone the zone the time of the change is written in (the application's default zone) */
    public PasswordChangedNoticeService(UserRepository users, EmailSender emails, MessageSource messages,
                                        EmailComposer composer, PublicBaseUrl baseUrl, Clock clock, String zone,
                                        Executor executor) {
        this.users = users;
        this.emails = emails;
        this.messages = messages;
        this.composer = composer;
        this.baseUrl = baseUrl;
        this.clock = clock;
        this.zone = ZoneId.of(zone);
        this.executor = executor;
    }

    /**
     * Queues the notice for the account. Returns at once.
     *
     * @param locale the language of the request that changed the password: Italian, or Spanish for anything else
     */
    public void notifyChanged(long userId, Locale locale) {
        if (!emails.enabled()) {
            return;
        }
        Instant changedAt = clock.instant();
        Locale language = EmailComposer.languageOf(locale);
        executor.execute(() -> process(userId, language, changedAt));
    }

    private void process(long userId, Locale language, Instant changedAt) {
        try {
            User user = users.findById(userId).orElse(null);
            if (user == null) {
                return;
            }
            emails.send(composer.compose(user.getEmail(), language, content(language, changedAt)));
        } catch (RuntimeException e) {
            // Class name only: provider and driver messages can echo the address.
            log.warn("A password-changed notice could not be sent ({})", e.getClass().getSimpleName());
        }
    }

    private EmailContent content(Locale language, Instant changedAt) {
        String pattern = messages.getMessage("date.patternFull", null, language);
        String when = DateTimeFormatter.ofPattern(pattern, language).withZone(zone).format(changedAt);
        return new EmailContent(text("subject", language), text("greeting", language),
                messages.getMessage("mail.passwordChanged.message", new Object[] {when}, language),
                text("cta", language), baseUrl.absolute(FORGOT_PASSWORD_PATH),
                List.of(text("note.wasYou", language), text("note.notYou", language)));
    }

    private String text(String key, Locale language) {
        return messages.getMessage("mail.passwordChanged." + key, null, language);
    }
}
