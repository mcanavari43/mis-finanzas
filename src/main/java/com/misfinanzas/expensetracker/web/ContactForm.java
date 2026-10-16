package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.service.ContactRequestService.Submission;
import org.springframework.validation.Errors;

import java.util.regex.Pattern;

/**
 * Form-backing bean of the public "Quiero usarla" page. Every text is trimmed on binding, the textareas'
 * CRLF line breaks become LF (so the browser's maxlength and the server agree) and other control characters
 * except tabs are dropped (PostgreSQL refuses NUL in text), then
 * {@link #validate} applies the same limits as the {@code contact_request} columns.
 *
 * <p>{@code website} is the honeypot: hidden from people by CSS, but filled in by most bots.
 * {@link #toString()} prints no field values, which are personal data.
 */
public class ContactForm {

    private String name;
    private String contact;
    private String currentMethod;
    private String otherApp;
    private String otherAppsFeedback;
    private String wish;
    private String website;

    /** True when the honeypot field came back with anything in it. */
    public boolean isHoneypotFilled() {
        return website != null && !website.isEmpty();
    }

    /** The chosen option, or null when none (or an unknown value) was sent. */
    public ContactMethod method() {
        if (currentMethod == null) {
            return null;
        }
        try {
            return ContactMethod.valueOf(currentMethod);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public void validate(Errors errors) {
        required(errors, "name", name, ContactRequest.NAME_MAX);
        required(errors, "contact", contact, ContactRequest.CONTACT_MAX);
        if (method() == null) {
            errors.rejectValue("currentMethod", "contact.error.chooseOne");
        } else if (method() == ContactMethod.OTHER_APP) {
            maxLength(errors, "otherApp", otherApp, ContactRequest.OTHER_APP_MAX);
        }
        maxLength(errors, "otherAppsFeedback", otherAppsFeedback, ContactRequest.TEXT_MAX);
        required(errors, "wish", wish, ContactRequest.TEXT_MAX);
    }

    /** Only after {@link #validate} found nothing. */
    public Submission toSubmission() {
        return new Submission(name, contact, method(), otherApp, otherAppsFeedback, wish);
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

    public String getContact() {
        return contact;
    }

    public void setContact(String contact) {
        this.contact = clean(contact);
    }

    public String getCurrentMethod() {
        return currentMethod;
    }

    public void setCurrentMethod(String currentMethod) {
        this.currentMethod = clean(currentMethod);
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
        return "ContactForm{currentMethod=" + currentMethod + "}";
    }
}
