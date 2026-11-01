package com.misfinanzas.expensetracker.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Emails an invitation link an admin has just created to the address they typed. The link is the one the admin panel
 * issued, not a new one. Unlike the notices sent behind a request, this one is sent while the admin waits: they
 * asked for it, and the answer ("sent" or "could not be sent") is the point. Neither the address nor the link is
 * ever logged, and the answer never says why a send failed.
 */
public class InvitationEmailService {

    private static final Logger log = LoggerFactory.getLogger(InvitationEmailService.class);

    private final EmailSender emails;
    private final MessageSource messages;
    private final EmailComposer composer;
    private final Clock clock;

    public InvitationEmailService(EmailSender emails, MessageSource messages, EmailComposer composer, Clock clock) {
        this.emails = emails;
        this.messages = messages;
        this.composer = composer;
        this.clock = clock;
    }

    /** False when no mail server is configured: the admin panel then does not offer to send by email. */
    public boolean enabled() {
        return emails.enabled();
    }

    /**
     * @param language Italian, or Spanish for anything else
     * @return whether the mail provider accepted the message
     */
    public boolean send(String to, String link, Instant expiresAt, Locale language) {
        if (!emails.enabled()) {
            return false;
        }
        Locale written = EmailComposer.languageOf(language);
        try {
            emails.send(composer.compose(to, written, content(link, expiresAt, written)));
            return true;
        } catch (RuntimeException e) {
            // Class name only: provider and driver messages can echo the address.
            log.warn("An invitation email could not be sent ({})", e.getClass().getSimpleName());
            return false;
        }
    }

    private EmailContent content(String link, Instant expiresAt, Locale language) {
        long hours = Math.max(1, (Duration.between(clock.instant(), expiresAt).toSeconds() + 3599) / 3600);
        return new EmailContent(text("subject", language), text("greeting", language), text("message", language),
                text("cta", language), link,
                List.of(messages.getMessage("mail.invitation.note.expiry", new Object[] {hours}, language),
                        text("note.ignore", language)));
    }

    private String text(String key, Locale language) {
        return messages.getMessage("mail.invitation." + key, null, language);
    }
}
