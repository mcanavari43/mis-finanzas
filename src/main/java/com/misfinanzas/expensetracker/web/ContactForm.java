package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.ContactAddress;
import com.misfinanzas.expensetracker.domain.ContactChannel;
import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.service.ContactRequestService.Submission;
import org.springframework.validation.Errors;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Form-backing bean of the public "Quiero usarla" page. Every text is trimmed on binding, the textareas'
 * CRLF line breaks become LF (so the browser's maxlength and the server agree) and other control characters
 * except tabs are dropped (PostgreSQL refuses NUL in text), then
 * {@link #validate} applies the same limits as the {@code contact_request} columns.
 *
 * <p>The visitor picks one {@link ContactChannel} and fills the matching input ({@code contactWhatsapp} or
 * {@code contactEmail}); only that one is validated and stored, normalized by {@link ContactAddress}. The
 * other input is ignored, but both are kept when the form comes back with an error.
 *
 * <p>{@code website} is the honeypot: hidden from people by CSS, but filled in by most bots.
 * {@link #toString()} prints no field values, which are personal data.
 */
public class ContactForm {

    private String name;
    private String contactChannel;
    private String contactWhatsapp;
    private String contactEmail;
    private List<String> currentMethods = new ArrayList<>();
    private String otherApp;
    private String otherAppsFeedback;
    private String wish;
    private String website;

    /** True when the honeypot field came back with anything in it. */
    public boolean isHoneypotFilled() {
        return website != null && !website.isEmpty();
    }

    /** The chosen channel, or null when none (or an unknown value) was sent. */
    public ContactChannel channel() {
        if (contactChannel == null) {
            return null;
        }
        try {
            return ContactChannel.valueOf(contactChannel);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The ticked options; blank entries and unknown values are not options. */
    public Set<ContactMethod> methods() {
        Set<ContactMethod> methods = EnumSet.noneOf(ContactMethod.class);
        for (String value : currentMethods) {
            try {
                methods.add(ContactMethod.valueOf(value));
            } catch (IllegalArgumentException e) {
                // Not an option of this form: ignored, so a tampered value counts as nothing chosen.
            }
        }
        return methods;
    }

    /** Whether the option is ticked; the page uses it to keep the ticks when the form comes back. */
    public boolean hasMethod(String name) {
        return currentMethods.contains(name);
    }

    public void validate(Errors errors) {
        required(errors, "name", name, ContactRequest.NAME_MAX);
        validateContact(errors);
        Set<ContactMethod> methods = methods();
        if (methods.isEmpty()) {
            errors.rejectValue("currentMethods", "contact.error.chooseOne");
        } else if (methods.contains(ContactMethod.NONE) && methods.size() > 1) {
            errors.rejectValue("currentMethods", "contact.error.noneExclusive");
        } else if (methods.contains(ContactMethod.OTHER_APP)) {
            maxLength(errors, "otherApp", otherApp, ContactRequest.OTHER_APP_MAX);
        }
        maxLength(errors, "otherAppsFeedback", otherAppsFeedback, ContactRequest.TEXT_MAX);
        required(errors, "wish", wish, ContactRequest.TEXT_MAX);
    }

    /** Only after {@link #validate} found nothing. */
    public Submission toSubmission() {
        return new Submission(name, normalizedContact().orElseThrow(), channel(), methods(), otherApp,
                otherAppsFeedback, wish);
    }

    private void validateContact(Errors errors) {
        ContactChannel channel = channel();
        if (channel == null) {
            errors.rejectValue("contactChannel", "contact.error.channel");
        } else if (normalizedContact().isEmpty()) {
            errors.rejectValue(channel == ContactChannel.WHATSAPP ? "contactWhatsapp" : "contactEmail",
                    channel == ContactChannel.WHATSAPP ? "contact.error.whatsapp" : "contact.error.email");
        }
    }

    /** The phone number or email address of the chosen channel as it is stored; empty when it is not valid. */
    private Optional<String> normalizedContact() {
        ContactChannel channel = channel();
        if (channel == ContactChannel.WHATSAPP) {
            return ContactAddress.normalizedPhone(contactWhatsapp);
        }
        if (channel == ContactChannel.EMAIL) {
            return ContactAddress.wholeEmail(contactEmail).filter(address -> address.length() <= ContactRequest.CONTACT_MAX);
        }
        return Optional.empty();
    }

    private static void required(Errors errors, String field, String value, int max) {
        if (value == null || value.isEmpty()) {
            errors.rejectValue(field, "contact.error.required");
        } else {
            maxLength(errors, field, value, max);
        }
    }

    private static void maxLength(Errors errors, String field, String value, int max) {
        if (value != null && value.length() > max) {
            errors.rejectValue(field, "contact.error.tooLong", new Object[] {max}, null);
        }
    }

    /** Control characters (NUL included) never reach the database; only line breaks and tabs are kept. */
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}&&[^\\n\\t]]");

    private static String clean(String value) {
        return value == null ? null : CONTROL.matcher(value.replace("\r\n", "\n")).replaceAll("").strip();
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = clean(name);
    }

    public String getContactChannel() {
        return contactChannel;
    }

    public void setContactChannel(String contactChannel) {
        this.contactChannel = clean(contactChannel);
    }

    public String getContactWhatsapp() {
        return contactWhatsapp;
    }

    public void setContactWhatsapp(String contactWhatsapp) {
        this.contactWhatsapp = clean(contactWhatsapp);
    }

    public String getContactEmail() {
        return contactEmail;
    }

    public void setContactEmail(String contactEmail) {
        this.contactEmail = clean(contactEmail);
    }

    public List<String> getCurrentMethods() {
        return currentMethods;
    }

    public void setCurrentMethods(List<String> currentMethods) {
        this.currentMethods = currentMethods == null ? new ArrayList<>()
                : currentMethods.stream().map(ContactForm::clean).filter(value -> value != null && !value.isEmpty())
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    public String getOtherApp() {
        return otherApp;
    }

    public void setOtherApp(String otherApp) {
        this.otherApp = clean(otherApp);
    }

    public String getOtherAppsFeedback() {
        return otherAppsFeedback;
    }

    public void setOtherAppsFeedback(String otherAppsFeedback) {
        this.otherAppsFeedback = clean(otherAppsFeedback);
    }

    public String getWish() {
        return wish;
    }

    public void setWish(String wish) {
        this.wish = clean(wish);
    }

    public String getWebsite() {
        return website;
    }

    public void setWebsite(String website) {
        this.website = clean(website);
    }

    @Override
    public String toString() {
        return "ContactForm{contactChannel=" + contactChannel + ", currentMethods=" + currentMethods + "}";
    }
}
