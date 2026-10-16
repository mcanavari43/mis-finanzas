package com.misfinanzas.expensetracker.admin;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the free-text contact a visitor left on the "Quiero usarla" form into ready-made links the admin can
 * click to send an invitation: a WhatsApp chat with that number, or an email with subject and body filled in.
 * Nothing here sends anything; the links only open the admin's own WhatsApp or mail app.
 */
final class InvitationShareLinks {

    /** Separators people type inside phone numbers: spaces, dashes, dots and parentheses. */
    private static final Pattern PHONE_SEPARATORS = Pattern.compile("[\\s\\-.()]");
    private static final Pattern PHONE = Pattern.compile("\\+?(\\d{8,15})");
    /** A plain address inside the text; no quoted local parts, IP literals or percent signs. */
    private static final Pattern EMAIL = Pattern.compile(
            "(?<![A-Za-z0-9._+%-])([A-Za-z0-9._+-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"
                    + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\\.[A-Za-z]{2,})(?![A-Za-z0-9-])");

    private InvitationShareLinks() {
    }

    /**
     * The international number, digits only, when the whole contact is a phone number: separators are
     * ignored, a leading {@code +} or {@code 00} is the international prefix, and 8 to 15 digits must remain.
     */
    static Optional<String> phoneDigits(String contact) {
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
    static Optional<String> email(String contact) {
        if (contact == null) {
            return Optional.empty();
        }
        Matcher matcher = EMAIL.matcher(contact);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** A WhatsApp chat with the contact's number when it is one; otherwise WhatsApp asks which chat. */
    static String whatsApp(String contact, String text) {
        return "https://wa.me/" + phoneDigits(contact).orElse("") + "?text=" + encode(text);
    }

    /** A {@code mailto:} link with subject and body, when the contact contains an email address. */
    static Optional<String> mailto(String contact, String subject, String body) {
        return email(contact).map(address -> "mailto:" + address + "?subject=" + encode(subject)
                + "&body=" + encode(body));
    }

    /** Percent-encoding as RFC 3986/6068 expect it: a space is %20, never "+". */
    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
