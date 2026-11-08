package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.domain.ContactChannel;
import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.ContactRequestRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Stores the "Quiero usarla" requests from the public contact form and lets the admin answer, invite and
 * delete them. The web layer validates the form; this class only normalizes what it stores: blank optional
 * texts become {@code null}, the "which app" answer is kept only for {@link ContactMethod#OTHER_APP}, and
 * the language is either {@code es} or {@code it}.
 *
 * <p>The invitation sent in reply is issued by the admin code and only linked here. Its state is read
 * from the invitation itself every time: once the person registers with it, the request counts as handled
 * without registration knowing anything about requests.
 */
public class ContactRequestService {

    /** Where the invitation sent in reply to a request stands. */
    public enum InvitationState {
        /** No invitation was sent (or it was deleted with the admin who sent it). */
        NONE,
        PENDING,
        EXPIRED,
        REVOKED,
        /** The person registered with it; the request counts as handled. */
        ACCEPTED;

        /** True when the admin may send a (new) invitation for the request. */
        public boolean canInvite() {
            return this == NONE || this == EXPIRED || this == REVOKED;
        }
    }

    /** Time left on a pending invitation: whole hours, or minutes (rounded up) under one hour. */
    public record Remaining(long amount, boolean inMinutes) {

        public static Remaining between(Instant now, Instant expiresAt) {
            Duration left = Duration.between(now, expiresAt);
            if (left.compareTo(Duration.ofHours(1)) >= 0) {
                return new Remaining(left.toHours(), false);
            }
            return new Remaining(Math.max(1, (left.getSeconds() + 59) / 60), true);
        }
    }

    /** One request as the admin list shows it; {@code remaining} is set only for a pending invitation. */
    public record Row(ContactRequest request, InvitationState invitation, Remaining remaining) {

        public boolean handled() {
            return request.isHandled() || invitation == InvitationState.ACCEPTED;
        }

        /**
         * The first letters of the first two words of the name, for the avatar. Words are split on any
         * whitespace or space separator (tabs and no-break spaces too); each initial is one code point, upper-cased
         * as a code point so "ß" stays one letter and an emoji or other surrogate pair is never cut in half.
         */
        public String initials() {
            StringBuilder initials = new StringBuilder();
            int words = 0;
            for (String word : request.getName().split("[\\s\\p{Z}]+")) {
                if (!word.isEmpty() && words++ < 2) {
                    initials.appendCodePoint(Character.toUpperCase(word.codePointAt(0)));
                }
            }
            return initials.isEmpty() ? "?" : initials.toString();
        }
    }

    /** What a visitor sent, already trimmed and validated by the form. */
    public record Submission(String name, String contact, ContactChannel contactChannel,
                             Set<ContactMethod> currentMethods, String otherApp, String otherAppsFeedback, String wish) {

        public Submission {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(contact, "contact");
            Objects.requireNonNull(contactChannel, "contactChannel");
            Objects.requireNonNull(currentMethods, "currentMethods");
            if (currentMethods.isEmpty()) {
                throw new IllegalArgumentException("currentMethods must not be empty");
            }
            Objects.requireNonNull(wish, "wish");
        }

        /** No field values: they are personal data and must not reach a log line. */
        @Override
        public String toString() {
            return "Submission{currentMethods=" + currentMethods + "}";
        }
    }

    static final int LIST_LIMIT = 200;

    private final ContactRequestRepository requests;
    private static final Logger log = LoggerFactory.getLogger(ContactRequestService.class);

    private final AccountTokenRepository tokens;
    private final AccountAuditRecorder audit;
    private final Clock clock;

    public ContactRequestService(ContactRequestRepository requests, AccountTokenRepository tokens,
                                 AccountAuditRecorder audit, Clock clock) {
        this.requests = requests;
        this.tokens = tokens;
        this.audit = audit;
        this.clock = clock;
    }

    // submit() must not run inside an outer transaction: REQUEST_RECEIVED's isolation (a failed audit write never
    // rolls back the stored request) relies on the save having committed on its own.
    public ContactRequest submit(Submission submission, Locale locale) {
        String otherApp = submission.currentMethods().contains(ContactMethod.OTHER_APP)
                ? blankToNull(submission.otherApp()) : null;
        String language = locale != null && "it".equals(locale.getLanguage()) ? "it" : "es";
        ContactRequest saved = requests.save(new ContactRequest(submission.name(), submission.contact(),
                submission.contactChannel(), submission.currentMethods(), otherApp,
                blankToNull(submission.otherAppsFeedback()), submission.wish(), language, clock.instant()));
        recordReceived(saved);
        return saved;
    }

    /**
     * Audits the arrival (no actor: a visitor; the detail is a reference to the request, never the name). A failure here is logged and swallowed: the
     * request is already stored, and losing it over a log entry would be the worse outcome.
     */
    private void recordReceived(ContactRequest request) {
        try {
            audit.record(null, null, AuditAction.REQUEST_RECEIVED, AccountAuditRecorder.requestRef(request.getId()));
        } catch (RuntimeException e) {
            log.warn("The audit entry for a contact request could not be written ({})", e.getClass().getSimpleName());
        }
    }

    /**
     * The latest requests, newest first, with their invitation state. Requests whose invitation was accepted
     * are left out unless {@code includeAccepted}.
     */
    public List<Row> list(boolean includeAccepted) {
        return rows(includeAccepted ? requests.findTop200ByOrderByCreatedAtDescIdDesc()
                : requests.findNotAccepted(PageRequest.of(0, LIST_LIMIT)));
    }

    /** The latest open requests, newest first: not marked as answered and with no accepted invitation. */
    public List<Row> listOpen() {
        return rows(requests.findOpen(PageRequest.of(0, LIST_LIMIT)));
    }

    /** The newest {@code limit} open requests (see {@link #listOpen}); the admin home shows only a few. */
    public List<Row> latestOpen(int limit) {
        return rows(requests.findOpen(PageRequest.of(0, limit)));
    }

    /** How many requests arrived in {@code [from, to)}, answered or not. */
    public long countCreatedBetween(Instant from, Instant to) {
        return requests.countCreatedBetween(from, to);
    }

    private List<Row> rows(List<ContactRequest> found) {
        List<Long> invitationIds = found.stream().map(ContactRequest::getInvitationId).filter(Objects::nonNull)
                .toList();
        Map<Long, AccountToken> invitations = invitationIds.isEmpty() ? Map.of()
                : tokens.findByIdIn(invitationIds).stream()
                .collect(Collectors.toMap(AccountToken::getId, Function.identity()));
        Instant now = clock.instant();
        return found.stream().map(request -> row(request,
                request.getInvitationId() == null ? null : invitations.get(request.getInvitationId()), now)).toList();
    }

    /** The names on the requests with these ids, in one query; a deleted request has no entry. */
    public Map<Long, String> namesOf(java.util.Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return requests.findByIdIn(ids).stream()
                .collect(Collectors.toMap(ContactRequest::getId, ContactRequest::getName));
    }

    public Optional<Row> find(long id) {
        Instant now = clock.instant();
        return requests.findById(id).map(request -> row(request, request.getInvitationId() == null ? null
                : tokens.findByIdIn(List.of(request.getInvitationId())).stream().findFirst().orElse(null), now));
    }

    /** How many requests nobody has answered yet: not marked as answered and no accepted invitation. */
    public long openCount() {
        return requests.countOpen();
    }

    /**
     * Records that the invitation {@code invitationId} was sent in reply to the request, in one conditional
     * UPDATE: only if the request still exists and still points to {@code previousInvitationId} (null for a
     * first invitation). False when it was deleted or another invitation was linked meanwhile; the caller then
     * revokes the new invitation so no unclaimed link is left behind.
     */
    public boolean linkInvitation(long requestId, Long previousInvitationId, long invitationId) {
        int changed = previousInvitationId == null ? requests.linkFirstInvitation(requestId, invitationId)
                : requests.replaceInvitation(requestId, previousInvitationId, invitationId);
        return changed == 1;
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

    /** Deletes the request for good; its invitation, if any, is not touched. False when there was none. */
    public boolean delete(long id) {
        Optional<ContactRequest> request = requests.findById(id);
        request.ifPresent(requests::delete);
        return request.isPresent();
    }

    private static Row row(ContactRequest request, AccountToken invitation, Instant now) {
        InvitationState state = stateOf(invitation, now);
        Remaining remaining = state == InvitationState.PENDING
                ? Remaining.between(now, invitation.getExpiresAt()) : null;
        return new Row(request, state, remaining);
    }

    static InvitationState stateOf(AccountToken invitation, Instant now) {
        if (invitation == null) {
            return InvitationState.NONE;
        }
        if (invitation.getUsedAt() != null) {
            return InvitationState.ACCEPTED;
        }
        if (invitation.getRevokedAt() != null) {
            return InvitationState.REVOKED;
        }
        return invitation.getExpiresAt().isAfter(now) ? InvitationState.PENDING : InvitationState.EXPIRED;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
