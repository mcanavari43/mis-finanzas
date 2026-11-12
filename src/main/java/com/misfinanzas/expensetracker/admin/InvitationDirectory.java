package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.InvitationView;

import java.time.Instant;
import java.util.Locale;

/**
 * The pieces of the admin Invitations screen that need no database: the two filters, the search and the status of
 * an invitation. Pure functions over {@link InvitationView}, so the rules can be tested without a server.
 */
public final class InvitationDirectory {

    static final String PATH = "/admin/invitations";

    private InvitationDirectory() {
    }

    /** The segmented control: the invitations that still work (the default) or every one, history included. */
    public enum Filter {
        PENDING, ALL;

        /** {@code ?filter=all} is {@link #ALL}; anything else, missing included, is the default. */
        public static Filter parse(String value) {
            return AdminParams.isAll(value) ? ALL : PENDING;
        }

        /** The value of {@code ?filter=}; null for the default, which never travels. */
        public String param() {
            return this == ALL ? AdminParams.FILTER_ALL : null;
        }
    }

    /**
     * Where an invitation stands, the first that applies in this order: used (the person registered), revoked,
     * past its expiry, or still pending.
     */
    public enum Status {
        PENDING, ACCEPTED, EXPIRED, REVOKED;

        static Status of(InvitationView invitation, Instant now) {
            if (invitation.usedAt() != null) {
                return ACCEPTED;
            }
            if (invitation.revokedAt() != null) {
                return REVOKED;
            }
            return invitation.expiresAt().isAfter(now) ? PENDING : EXPIRED;
        }

        /** The CSS modifier of the tag: {@code admin-tag-<tag>}; the text is {@code admin.invitations.status.<NAME>}. */
        public String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** One invitation as the screen shows it. */
    public record InvitationRow(InvitationView invitation, Status status) {

        static InvitationRow of(InvitationView invitation, Instant now) {
            return new InvitationRow(invitation, Status.of(invitation, now));
        }

        /** Only a pending invitation can be regenerated or revoked. */
        public boolean pending() {
            return status == Status.PENDING;
        }
    }

    /** Whether an invitation matches the search: a case-insensitive fragment of its note. Empty matches all. */
    static boolean matches(InvitationView invitation, String term) {
        if (term.isEmpty()) {
            return true;
        }
        String wanted = term.toLowerCase(Locale.ROOT);
        return invitation.label() != null && invitation.label().toLowerCase(Locale.ROOT).contains(wanted);
    }

    static ListLinks links(Filter filter, String query) {
        return new ListLinks(PATH, filter.param(), query);
    }
}
