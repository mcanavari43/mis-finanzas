package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountAudit;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.repository.AccountAuditRepository;

import java.time.Clock;

/**
 * The one place that writes the audit trail. It lives in the service layer so that registration, password reset and
 * the contact form can record what happened without depending on admin code (the admin package may use it too, see
 * {@code AdminIsolationArchTest}). It joins the caller's transaction when there is one, so an event is recorded
 * together with the change it describes and rolled back with it.
 *
 * <p>Only short labels and names are recorded: the detail is cut to {@value AccountAudit#MAX_DETAIL_LENGTH}
 * characters and nothing here ever receives a token or a link.
 */
public class AccountAuditRecorder {

    private static final String SHARE_SEPARATOR = ": ";

    private final AccountAuditRepository audit;
    private final Clock clock;

    public AccountAuditRecorder(AccountAuditRepository audit, Clock clock) {
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * @param actorUserId  who acted, or null for a visitor with no account
     * @param targetUserId the account the event is about, or null
     * @param detail       a short label or name, or null; blank counts as none
     */
    public void record(Long actorUserId, Long targetUserId, AuditAction action, String detail) {
        audit.save(new AccountAudit(actorUserId, targetUserId, action, clip(detail), clock.instant()));
    }

    public void record(Long actorUserId, Long targetUserId, AuditAction action) {
        record(actorUserId, targetUserId, action, null);
    }

    /** The detail of an {@link AuditAction#INVITATION_SHARED} entry: the channel, then the invitation's note if any. */
    public static String shareDetail(String channel, String label) {
        String note = clip(label);
        return note == null ? channel : channel + SHARE_SEPARATOR + note;
    }

    /** The channel part of a share detail ({@code WHATSAPP: Ana} gives {@code WHATSAPP}); null when there is no detail. */
    public static String shareChannel(String detail) {
        if (detail == null || detail.isBlank()) {
            return null;
        }
        int at = detail.indexOf(SHARE_SEPARATOR);
        return at < 0 ? detail : detail.substring(0, at);
    }

    /** The note part of a share detail ({@code WHATSAPP: Ana} gives {@code Ana}); null when there is none. */
    public static String shareLabel(String detail) {
        if (detail == null) {
            return null;
        }
        int at = detail.indexOf(SHARE_SEPARATOR);
        return at < 0 ? null : detail.substring(at + SHARE_SEPARATOR.length());
    }

    private static String clip(String detail) {
        if (detail == null || detail.isBlank()) {
            return null;
        }
        String text = detail.strip();
        return text.length() <= AccountAudit.MAX_DETAIL_LENGTH ? text : text.substring(0, AccountAudit.MAX_DETAIL_LENGTH);
    }
}
