package com.misfinanzas.expensetracker.domain;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The rules that decide whether a text is a usable phone number (for WhatsApp) or email address. The public
 * contact form validates the channel the visitor chose with {@link #normalizedPhone} and {@link #wholeEmail};
 * the admin's invitation links read older, free-text contacts with {@link #phoneDigits} and {@link #email}.
 * Both share the same patterns, so what the form accepts is what the links can use.
 */
public final class ContactAddress {

    /** Separators people type inside phone numbers: spaces, dashes, dots and parentheses. */
    private static final Pattern PHONE_SEPARATORS = Pattern.compile("[\\s\\-.()]");
    private static final Pattern PHONE = Pattern.compile("(\\+?)(\\d{8,15})");
    /** A plain address inside the text; no quoted local parts, IP literals or percent signs. */
    private static final Pattern EMAIL = Pattern.compile(
            "(?<![A-Za-z0-9._+%-])([A-Za-z0-9._+-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"
                    + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\\.[A-Za-z]{2,})(?![A-Za-z0-9-])");

    private ContactAddress() {
    }

    /**
     * The international number, digits only, when the whole contact is a phone number: separators are
     * ignored, a leading {@code +} or {@code 00} is the international prefix, and 8 to 15 digits must remain.
     */
    public static Optional<String> phoneDigits(String contact) {
        Matcher matcher = phone(contact);
        return matcher != null && matcher.matches() ? Optional.of(matcher.group(2)) : Optional.empty();
    }

    /**
     * The number as it is stored: {@code +<digits>} when the contact had a {@code +} or {@code 00} prefix,
     * otherwise just the digits. Empty when the whole contact is not a phone number (see {@link #phoneDigits}).
     */
    public static Optional<String> normalizedPhone(String contact) {
        Matcher matcher = phone(contact);
        return matcher != null && matcher.matches() ? Optional.of(matcher.group(1) + matcher.group(2))
                : Optional.empty();
    }

    /** The first email address found in the contact, if any. */
    public static Optional<String> email(String contact) {
        if (contact == null) {
            return Optional.empty();
        }
        Matcher matcher = EMAIL.matcher(contact);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** The address when the whole trimmed contact is exactly one email address, with nothing around it. */
    public static Optional<String> wholeEmail(String contact) {
        if (contact == null) {
            return Optional.empty();
        }
        String trimmed = contact.strip();
        return EMAIL.matcher(trimmed).matches() ? Optional.of(trimmed) : Optional.empty();
    }

    private static Matcher phone(String contact) {
        if (contact == null) {
            return null;
        }
        String compact = PHONE_SEPARATORS.matcher(contact).replaceAll("");
        if (compact.startsWith("00")) {
            compact = "+" + compact.substring(2);
        }
        return PHONE.matcher(compact);
    }
}
