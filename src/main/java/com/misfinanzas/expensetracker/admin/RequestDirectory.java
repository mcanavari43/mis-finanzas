package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.service.ContactRequestService.InvitationState;
import com.misfinanzas.expensetracker.service.ContactRequestService.Row;

import java.util.Locale;

/**
 * The pieces of the admin Requests screen that need no database: the two filters, the search and the status tag
 * of a row. Pure functions over {@link Row}, so the rules can be tested without a server.
 */
public final class RequestDirectory {

    static final String PATH = "/admin/requests";

    private RequestDirectory() {
    }

    /** The segmented control: the open requests (the default) or every request. */
    public enum Filter {
        OPEN, ALL;

        /** {@code ?filter=all} is {@link #ALL}; anything else, missing included, is the default. */
        public static Filter parse(String value) {
            return AdminParams.isAll(value) ? ALL : OPEN;
        }

        /** The value of {@code ?filter=}; null for the default, which never travels. */
        public String param() {
            return this == ALL ? AdminParams.FILTER_ALL : null;
        }
    }

    /** The tag of a row. */
    public enum Status {
        OPEN, HANDLED, ACCEPTED;

        static Status of(Row row) {
            if (row.invitation() == InvitationState.ACCEPTED) {
                return ACCEPTED;
            }
            return row.handled() ? HANDLED : OPEN;
        }

        /** The CSS modifier of the tag: {@code admin-tag-<tag>}; the text is {@code admin.requests.status.<NAME>}. */
        public String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** One request as the table shows it. */
    public record RequestRow(Row row, Status status) {

        static RequestRow of(Row row) {
            return new RequestRow(row, Status.of(row));
        }
    }

    /**
     * Whether a request matches the search: a case-insensitive fragment of the person's name or of the contact they
     * left. An empty term matches every request.
     */
    static boolean matches(Row row, String term) {
        if (term.isEmpty()) {
            return true;
        }
        String wanted = term.toLowerCase(Locale.ROOT);
        return contains(row.request().getName(), wanted) || contains(row.request().getContact(), wanted);
    }

    private static boolean contains(String value, String wanted) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(wanted);
    }

    static ListLinks links(Filter filter, String query) {
        return new ListLinks(PATH, filter.param(), query);
    }
}
