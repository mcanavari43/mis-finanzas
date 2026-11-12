package com.misfinanzas.expensetracker.admin;

/**
 * The links of an admin list screen (requests, invitations), each keeping the current filter and search. Built
 * here and encoded once, so a template never assembles a query string.
 *
 * @param path   the screen, such as {@code /admin/requests}
 * @param filter the current filter's {@code ?filter=} value, or null for the screen's default
 * @param query  the normalized search, empty when there is none
 */
public record ListLinks(String path, String filter, String query) {

    /** The list with the current filter and search and nothing selected. */
    public String list() {
        return AdminParams.url(path, filter, query, null);
    }

    /** The same list with one item's detail open. */
    public String select(long id) {
        return AdminParams.url(path, filter, query, id);
    }

    /** Another filter (null for the default), keeping the search. */
    public String filter(String other) {
        return AdminParams.url(path, other, query, null);
    }

    /** The current filter with the search cleared. */
    public String withoutQuery() {
        return AdminParams.url(path, filter, "", null);
    }

    /** Whether the current filter must travel in a form (it is not the default). */
    public boolean hasFilter() {
        return filter != null;
    }

    public boolean hasQuery() {
        return !query.isEmpty();
    }
}
