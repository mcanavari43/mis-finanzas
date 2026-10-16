package com.misfinanzas.expensetracker.domain;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a usable address out of the free-text contact a visitor leaves on the "Quiero usarla" form: a phone
 * number (for WhatsApp) or an email address. The form accepts a contact only when one of them is found, and
 * the admin's invitation links are built from the same detection, so both always agree.
 */
public final class ContactAddress {

    /** Separators people type inside phone numbers: spaces, dashes, dots and parentheses. */
    private static final Pattern PHONE_SEPARATORS = Pattern.compile("[\\s\\-.()]");
    private static final Pattern PHONE = Pattern.compile("\\+?(\\d{8,15})");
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
        if (contact == null) {
            return Optional.empty();
        }
        String compact = PHONE_SEPARATORS.matcher(contact).replaceAll("");
        if (compact.startsWith("00")) {
            compact = "+" + compact.substring(2);
        }
        Matcher matcher = PHONE.matcher(compact);
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** The first email address found in the contact, if any. */
    public static Optional<String> email(String contact) {
        if (contact == null) {
            return Optional.empty();
        }
        Matcher matcher = EMAIL.matcher(contact);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** True when the owner can answer: the contact is a phone number or contains an email address. */
    public static boolean isReachable(String contact) {
        return phoneDigits(contact).isPresent() || email(contact).isPresent();
    }
}
