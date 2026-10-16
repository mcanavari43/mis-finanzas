package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountAudit;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.repository.AccountAuditRepository;

import java.time.Clock;
import java.util.Optional;

/**
 * The one place that writes the audit trail. It lives in the service layer so that registration, password reset and
 * the contact form can record what happened without depending on admin code (the admin package may use it too, see
 * {@code AdminIsolationArchTest}). It joins the caller's transaction when there is one, so an event is recorded
 * together with the change it describes and rolled back with it.
 *
 * <p><b>The detail holds references, never copies of personal text.</b> A name or an invitation note typed by
 * someone is read from its own row when the Activity page is drawn, so deleting that row (a contact request, an
 * invitation, an account) also removes the name from Activity. The format is one of:
 * <ul>
 *   <li>{@code request:<id>}: a contact request ({@code contact_request.id}), for REQUEST_RECEIVED;</li>
 *   <li>{@code invitation:<id>}: an invitation ({@code account_token.id}), for INVITATION_ISSUED, _REVOKED and _USED;</li>
 *   <li>{@code invitation:<id>:<CHANNEL>}: the same plus the way it was shared (WHATSAPP, EMAIL, SHARE or COPY),
 *       for INVITATION_SHARED.</li>
 * </ul>
 * Build them with {@link #invitationRef}, {@link #requestRef} and {@link #sharedRef} and read them with
 * {@link #parse}. Nothing here ever receives a token or a link.
 */
public class AccountAuditRecorder {

    /** A parsed detail: what kind of row it points to, its id and, for a share, the channel (else null). */
    public record Reference(String kind, long id, String channel) {

        public boolean isInvitation() {
            return INVITATION.equals(kind);
        }

        public boolean isRequest() {
            return REQUEST.equals(kind);
        }
    }

    static final String INVITATION = "invitation";
    static final String REQUEST = "request";

    private final AccountAuditRepository audit;
    private final Clock clock;

    public AccountAuditRecorder(AccountAuditRepository audit, Clock clock) {
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * @param actorUserId  who acted, or null for a visitor with no account
     * @param targetUserId the account the event is about, or null
     * @param detail       a reference (see the class comment) or null; blank counts as none
     */
    public void record(Long actorUserId, Long targetUserId, AuditAction action, String detail) {
        audit.save(new AccountAudit(actorUserId, targetUserId, action, clip(detail), clock.instant()));
    }

    public void record(Long actorUserId, Long targetUserId, AuditAction action) {
        record(actorUserId, targetUserId, action, null);
    }

    public static String invitationRef(long invitationId) {
        return INVITATION + ":" + invitationId;
    }

    public static String requestRef(long requestId) {
        return REQUEST + ":" + requestId;
    }

    public static String sharedRef(long invitationId, String channel) {
        return invitationRef(invitationId) + ":" + channel;
    }

    /** The reference a detail holds; empty for no detail, an old free-text one or anything malformed. */
    public static Optional<Reference> parse(String detail) {
        if (detail == null) {
            return Optional.empty();
        }
        String[] parts = detail.split(":", -1);
        boolean shape = (parts.length == 2 && (INVITATION.equals(parts[0]) || REQUEST.equals(parts[0])))
                || (parts.length == 3 && INVITATION.equals(parts[0]) && !parts[2].isEmpty());
        if (!shape || parts[1].isEmpty() || parts[1].length() > 18 || !parts[1].chars().allMatch(c -> c >= '0' && c <= '9')) {
            return Optional.empty();
        }
        return Optional.of(new Reference(parts[0], Long.parseLong(parts[1]), parts.length == 3 ? parts[2] : null));
    }

    /**
     * Cuts to the column width on a code point boundary: a character outside the basic plane (an emoji) is two
     * Java chars and must never be split, which would store an invalid lone surrogate.
     */
    static String clip(String detail) {
        if (detail == null || detail.isBlank()) {
            return null;
        }
        String text = detail.strip();
        int max = AccountAudit.MAX_DETAIL_LENGTH;
        if (text.length() <= max) {
            return text;
        }
        int end = text.offsetByCodePoints(0, text.codePointCount(0, max));
        if (end > max) {
            end = text.offsetByCodePoints(end, -1);
        }
        return text.substring(0, end);
    }
}
