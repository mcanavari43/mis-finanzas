package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.repository.ContactRequestRepository;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Stores the "Quiero usarla" requests from the public contact form and lets the admin answer and
 * delete them. The web layer validates the form; this class only normalizes what it stores: blank
 * optional texts become {@code null}, the "which app" answer is kept only for {@link ContactMethod#OTHER_APP},
 * and the language is either {@code es} or {@code it}. Absent in the demo profile.
 */
public class ContactRequestService {

    /** What a visitor sent, already trimmed and validated by the form. */
    public record Submission(String name, String contact, ContactMethod currentMethod, String otherApp,
                             String otherAppsFeedback, String wish) {

        public Submission {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(contact, "contact");
            Objects.requireNonNull(currentMethod, "currentMethod");
            Objects.requireNonNull(wish, "wish");
        }

        /** No field values: they are personal data and must not reach a log line. */
        @Override
        public String toString() {
            return "Submission{currentMethod=" + currentMethod + "}";
        }
    }

    private final ContactRequestRepository requests;
    private final Clock clock;

    public ContactRequestService(ContactRequestRepository requests, Clock clock) {
        this.requests = requests;
        this.clock = clock;
    }

    public ContactRequest submit(Submission submission, Locale locale) {
        String otherApp = submission.currentMethod() == ContactMethod.OTHER_APP
                ? blankToNull(submission.otherApp()) : null;
        String language = locale != null && "it".equals(locale.getLanguage()) ? "it" : "es";
        return requests.save(new ContactRequest(submission.name(), submission.contact(), submission.currentMethod(),
                otherApp, blankToNull(submission.otherAppsFeedback()), submission.wish(), language,
                clock.instant()));
    }

    /** The latest requests, newest first. */
    public List<ContactRequest> list() {
        return requests.findTop200ByOrderByCreatedAtDescIdDesc();
    }

    /** How many requests have not been marked as answered yet. */
    public long openCount() {
        return requests.countByHandledAtIsNull();
    }

    /**
     * Marks an open request as answered, or an answered one as open again.
     *
     * @return the new state ({@code true} = answered), or empty when there is no such request
     */
    public Optional<Boolean> toggleHandled(long id) {
        return requests.findById(id).map(request -> {
            request.setHandledAt(request.isHandled() ? null : clock.instant());
            return requests.save(request).isHandled();
        });
    }

    /** Deletes the request for good; false when there was no such request. */
    public boolean delete(long id) {
        Optional<ContactRequest> request = requests.findById(id);
        request.ifPresent(requests::delete);
        return request.isPresent();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
