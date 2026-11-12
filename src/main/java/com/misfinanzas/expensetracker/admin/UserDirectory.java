package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.ResetView;
import com.misfinanzas.expensetracker.admin.AdminAccountService.UserView;
import com.misfinanzas.expensetracker.domain.UserRole;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The pieces of the admin Users screen that need no database: the filters of the segmented control, the search,
 * the status tag of a row and the links that keep the admin's filter and search. Pure functions over
 * {@link UserView}, so the rules can be tested without a server.
 */
public final class UserDirectory {

    /** How long without signing in before an enabled account counts as inactive. */
    static final Duration INACTIVE_AFTER = Duration.ofDays(30);

    static final int MAX_QUERY_LENGTH = 254;

    /** Any number of up to 18 digits fits a long; a longer one cannot be an account id. */
    private static final int MAX_ID_DIGITS = 18;

    private static final String USERS = "/admin/users";

    private UserDirectory() {
    }

    /**
     * The segmented control. Every account is in exactly one of ACTIVE, INACTIVE and DISABLED: a disabled account
     * is DISABLED; an enabled one is INACTIVE when its last sign-in (or, if it never signed in, its creation) is
     * more than {@link #INACTIVE_AFTER} ago, and ACTIVE otherwise.
     */
    public enum Filter {
        ALL, ACTIVE, INACTIVE, DISABLED;

        /** The filter named in {@code ?filter=}; anything missing or unknown is {@link #ALL}. */
        public static Filter parse(String value) {
            if (value == null) {
                return ALL;
            }
            String wanted = value.strip().toUpperCase(Locale.ROOT);
            return Arrays.stream(values()).filter(filter -> filter.name().equals(wanted)).findFirst().orElse(ALL);
        }

        /** The value used in {@code ?filter=} and in the message keys. */
        public String param() {
            return name().toLowerCase(Locale.ROOT);
        }

        public boolean matches(UserView user, Instant now) {
            return switch (this) {
                case ALL -> true;
                case DISABLED -> !user.enabled();
                case INACTIVE -> user.enabled() && dormant(user, now);
                case ACTIVE -> user.enabled() && !dormant(user, now);
            };
        }

        private static boolean dormant(UserView user, Instant now) {
            Instant last = user.lastLoginAt() != null ? user.lastLoginAt() : user.createdAt();
            return last != null && last.isBefore(now.minus(INACTIVE_AFTER));
        }
    }

    /** The tag of a row; one per account, the first that applies in this order. */
    public enum Status {
        DISABLED, RESET_PENDING, ADMIN, ACTIVE;

        static Status of(UserView user, ResetView pendingReset) {
            if (!user.enabled()) {
                return DISABLED;
            }
            if (pendingReset != null) {
                return RESET_PENDING;
            }
            return user.role() == UserRole.ADMIN ? ADMIN : ACTIVE;
        }

        /** The CSS modifier of the tag: {@code admin-tag-<tag>}. */
        public String tag() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /** One account as the screen shows it: its tag, its initials and its pending reset link, if any. */
    public record Row(UserView user, Status status, String initials, ResetView pendingReset) {

        static Row of(UserView user, ResetView pendingReset) {
            return new Row(user, Status.of(user, pendingReset), UserDirectory.initials(user.email()), pendingReset);
        }

        /** Normal users get reset links; admins never do (the server refuses it too). */
        public boolean resettable() {
            return user.enabled() && user.role() == UserRole.USER;
        }
    }

    /** A filter of the segmented control and how many accounts it holds. */
    public record FilterCount(Filter filter, long count) {
    }

    /** The search term: trimmed, cut to {@value #MAX_QUERY_LENGTH} characters, empty when there is none. */
    static String normalize(String query) {
        String term = query == null ? "" : query.strip();
        return term.length() > MAX_QUERY_LENGTH ? term.substring(0, MAX_QUERY_LENGTH) : term;
    }

    /**
     * Whether an account matches the search: all digits is the exact account id, anything else a case-insensitive
     * fragment of the email. An empty term matches every account.
     */
    static boolean matches(UserView user, String term) {
        if (term.isEmpty()) {
            return true;
        }
        if (term.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return term.length() <= MAX_ID_DIGITS && user.id() == Long.parseLong(term);
        }
        return user.email().toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT));
    }

    /** Up to two letters from the part of the email before the {@code @}: "diego.g" gives "DG", "ana" gives "AN". */
    static String initials(String email) {
        String local = email == null ? "" : email.split("@", 2)[0];
        List<String> parts = Arrays.stream(local.split("[^\\p{L}\\p{N}]+")).filter(part -> !part.isEmpty()).toList();
        String letters;
        if (parts.size() >= 2) {
            letters = parts.get(0).substring(0, 1) + parts.get(1).substring(0, 1);
        } else if (parts.size() == 1) {
            letters = parts.get(0).substring(0, Math.min(2, parts.get(0).length()));
        } else {
            letters = "?";
        }
        return letters.toUpperCase(Locale.ROOT);
    }

    /**
     * The links of the screen, each keeping the current filter and search. Built here and encoded once, so the
     * template never assembles a query string.
     */
    public record Links(Filter filter, String query) {

        /** The list with the current filter and search and nothing selected. */
        public String list() {
            return url(filter, query, null);
        }

        /** The same list with one account's detail open. */
        public String select(long userId) {
            return url(filter, query, userId);
        }

        /** Another filter, keeping the search. */
        public String filter(Filter other) {
            return url(other, query, null);
        }

        /** The current filter with the search cleared. */
        public String withoutQuery() {
            return url(filter, "", null);
        }

        /** Whether the current filter must travel in a form (it is not the default). */
        public boolean hasFilter() {
            return filter != Filter.ALL;
        }

        public boolean hasQuery() {
            return !query.isEmpty();
        }

        private static String url(Filter filter, String query, Long selected) {
            StringBuilder url = new StringBuilder(USERS);
            if (filter != Filter.ALL) {
                append(url, "filter", filter.param());
            }
            if (!query.isEmpty()) {
                append(url, "q", query);
            }
            if (selected != null) {
                append(url, "selected", String.valueOf(selected));
            }
            return url.toString();
        }

        private static void append(StringBuilder url, String name, String value) {
            url.append(url.indexOf("?") < 0 ? '?' : '&').append(name).append('=')
                    .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
        }
    }
}
