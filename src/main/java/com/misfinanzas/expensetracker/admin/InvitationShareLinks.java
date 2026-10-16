package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.ContactAddress;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Turns the free-text contact a visitor left on the "Quiero usarla" form into ready-made links the admin can
 * click to send an invitation: a WhatsApp chat with that number, or an email with subject and body filled in.
 * Nothing here sends anything; the links only open the admin's own WhatsApp or mail app.
 */
final class InvitationShareLinks {

    private InvitationShareLinks() {
    }

    /** The contact's phone number as digits; the rule lives in {@link ContactAddress#phoneDigits}. */
    static Optional<String> phoneDigits(String contact) {
        return ContactAddress.phoneDigits(contact);
    }

    /** The first email address in the contact; the rule lives in {@link ContactAddress#email}. */
    static Optional<String> email(String contact) {
        return ContactAddress.email(contact);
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
