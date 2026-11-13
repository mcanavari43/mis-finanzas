package com.misfinanzas.expensetracker.admin;

import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The request parameters the admin list screens share: {@code filter} (null or omitted for the screen's default),
 * {@code q} (the search) and {@code selected} (the id whose detail is open). The links and redirects add them in
 * this order and only when they are not the default, so a list with nothing chosen is the bare path.
 */
final class AdminParams {

    static final int MAX_QUERY_LENGTH = 254;

    /** The {@code ?filter=} value of the option that lists everything, on the screens whose default is narrower. */
    static final String FILTER_ALL = "all";

    private AdminParams() {
    }

    /** The id in {@code ?selected=}, or null when it is missing, not a number or not positive. */
    static Long parseId(String value) {
        if (value == null) {
            return null;
        }
        try {
            long id = Long.parseLong(value.strip());
            return id > 0 ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Whether {@code ?filter=} names {@link #FILTER_ALL} (trimmed, any case); anything else is the default. */
    static boolean isAll(String filter) {
        return filter != null && FILTER_ALL.equals(filter.strip().toLowerCase(Locale.ROOT));
    }

    /** The search term: trimmed, cut to {@value #MAX_QUERY_LENGTH} characters, empty when there is none. */
    static String normalizeQuery(String query) {
        String term = query == null ? "" : query.strip();
        return term.length() > MAX_QUERY_LENGTH ? term.substring(0, MAX_QUERY_LENGTH) : term;
    }

    /** A list link, each value encoded once; {@code filter} null is the default and {@code query} empty is none. */
    static String url(String path, String filter, String query, Long selected) {
        StringBuilder url = new StringBuilder(path);
        if (filter != null) {
            append(url, "filter", filter);
        }
        if (!query.isEmpty()) {
            append(url, "q", query);
        }
        if (selected != null) {
            append(url, "selected", String.valueOf(selected));
        }
        return url.toString();
    }

    /**
     * Back to a list after an action, keeping the filter, the search and the item the admin was looking at. The
     * values go through {@link RedirectAttributes#addAttribute}, so Spring encodes them; flash attributes stay
     * separate.
     */
    static String redirect(String path, String filter, String query, Long selected, RedirectAttributes redirect) {
        if (filter != null) {
            redirect.addAttribute("filter", filter);
        }
        if (!query.isEmpty()) {
            redirect.addAttribute("q", query);
        }
        if (selected != null) {
            redirect.addAttribute("selected", selected);
        }
        return "redirect:" + path;
    }

    private static void append(StringBuilder url, String name, String value) {
        url.append(url.indexOf("?") < 0 ? '?' : '&').append(name).append('=')
                .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
    }
}
