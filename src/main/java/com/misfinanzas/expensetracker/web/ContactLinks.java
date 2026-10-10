package com.misfinanzas.expensetracker.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * The optional contact link shown on the public landing page
 * ({@code app.contact-telegram-url}, env {@code APP_CONTACT_TELEGRAM_URL}).
 * Empty means no contact button. Anything else must be a plain
 * {@code https://t.me/<name>} link (a username, a bot or a {@code +} invite):
 * the application refuses to start otherwise, so a typo never ships a broken
 * or foreign link. The message never echoes the configured value.
 */
@Component
public class ContactLinks {

    private static final Pattern TELEGRAM = Pattern.compile("https://t\\.me/\\+?[A-Za-z0-9_]{1,64}");

    private final String telegramUrl;

    public ContactLinks(@Value("${app.contact-telegram-url:}") String telegramUrl) {
        String value = telegramUrl == null ? "" : telegramUrl.trim();
        if (!value.isEmpty() && !TELEGRAM.matcher(value).matches()) {
            throw new IllegalStateException("app.contact-telegram-url (APP_CONTACT_TELEGRAM_URL) must be empty or a "
                    + "Telegram link of the form https://t.me/<username>, with no query string or fragment. "
                    + "See deploy/README.md, section 13.12.");
        }
        this.telegramUrl = value;
    }

    /** The Telegram link, or an empty string when none is configured. */
    public String telegramUrl() {
        return telegramUrl;
    }
}
