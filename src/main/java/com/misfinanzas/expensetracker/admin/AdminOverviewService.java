package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.ActivityView;
import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.ContactRequestService;
import com.misfinanzas.expensetracker.service.ContactRequestService.Row;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The numbers behind the admin "Inicio" page. Everything is an aggregate over account metadata (users, tokens,
 * contact requests and the audit trail), never over anyone's financial data ({@code AdminIsolationArchTest}).
 *
 * <p>There is no login history, only each account's last login, so "active" means "last login inside the range":
 * a person who signed in during both the range and the one before is counted only in the range. Counts for a range
 * and the equal range before it are over half-open windows {@code [from, to)} that end at "now".
 */
public class AdminOverviewService {

    /** The ranges the page offers, in days. Anything else falls back to {@link #DEFAULT_RANGE}. */
    public static final List<Integer> RANGES = List.of(7, 30, 90);
    public static final int DEFAULT_RANGE = 30;
    /** Accounts that have not signed in for this long are "dormant" (independent of the selected range). */
    public static final int DORMANT_DAYS = 30;
    public static final int WEEKS = 12;
    static final int ATTENTION_ROWS = 6;
    static final int RECENT_ACTIVITY = 5;
    static final Duration EXPIRING_SOON = Duration.ofHours(48);

    /** A count for the range and the same count for the range before it. */
    public record Kpi(long value, long previous) {

        public long delta() {
            return value - previous;
        }

        /** {@code up}, {@code down} or {@code flat}: a CSS class suffix and a message key suffix. */
        public String trend() {
            return delta() > 0 ? "up" : delta() < 0 ? "down" : "flat";
        }

        public long absDelta() {
            return Math.abs(delta());
        }
    }

    /**
     * Invitations created in the range that are settled (used, revoked or expired): how many were accepted. A pending
     * one could still go either way, so it is left out. {@code percent} is null when none is settled yet.
     */
    public record Conversion(long used, long resolved) {

        public boolean none() {
            return resolved == 0;
        }

        public Long percent() {
            return resolved == 0 ? null : Math.round(used * 100.0 / resolved);
        }
    }

    /** The sign-up funnel for the range; {@code width(n)} is the fill of a bar in a 0..100 track. */
    public record Funnel(long requests, long invitations, long accounts, long enteredOnce) {

        public long max() {
            return Math.max(1, Math.max(Math.max(requests, invitations), Math.max(accounts, enteredOnce)));
        }

        public int width(long n) {
            return n <= 0 ? 0 : (int) Math.max(1, Math.round(n * 100.0 / max()));
        }
    }

    /** One week of sign-ups; {@code start} is the Monday, in the viewer's zone. */
    public record Week(LocalDate start, int count, boolean current) {

        /** The bar height in a chart {@code chartHeight} tall whose tallest bar has {@code max} sign-ups. */
        public int barHeight(int max, int chartHeight) {
            if (count <= 0 || max <= 0) {
                return 0;
            }
            return Math.max(2, (int) Math.round(count * (double) chartHeight / max));
        }
    }

    public enum AttentionKind { REQUEST, INVITATION_EXPIRING, RESET }

    /**
     * One row of "Requiere tu atención". {@code title} is the requester's name, the invitation's note (null when it
     * has none) or the account's email; {@code channel} is the requester's chosen channel name (requests only).
     */
    public record Attention(AttentionKind kind, Long id, String title, String initials, Instant at, String channel) {

        public boolean request() {
            return kind == AttentionKind.REQUEST;
        }

        public boolean invitation() {
            return kind == AttentionKind.INVITATION_EXPIRING;
        }

        public boolean reset() {
            return kind == AttentionKind.RESET;
        }
    }

    public record Overview(int rangeDays, long activeUsers, long enabledUsers, Kpi newUsers, Conversion invitations, long dormantUsers,
                           Funnel funnel, List<Week> weeks, List<Attention> attention, long attentionTotal,
                           List<ActivityView> recentActivity, long openRequests, List<String> openRequestNames) {

        public int weeksMax() {
            return weeks.stream().mapToInt(Week::count).max().orElse(0);
        }

        /** The weekly counts, oldest first, as text for the chart's accessible label. */
        public String weeklyCounts() {
            return weeks.stream().map(week -> String.valueOf(week.count())).collect(Collectors.joining(", "));
        }
    }

    private final UserRepository users;
    private final AccountTokenRepository tokens;
    private final AccountTokenService tokenService;
    private final ContactRequestService requests;
    private final AdminAccountService accounts;
    private final Clock clock;

    public AdminOverviewService(UserRepository users, AccountTokenRepository tokens,
                                AccountTokenService tokenService, ContactRequestService requests,
                                AdminAccountService accounts, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.tokenService = tokenService;
        this.requests = requests;
        this.accounts = accounts;
        this.clock = clock;
    }

    /** 7, 30 or 90; anything else (missing, malformed, other numbers) is {@value #DEFAULT_RANGE}. */
    public static int parseRange(String raw) {
        if (raw != null) {
            try {
                int days = Integer.parseInt(raw.strip());
                if (RANGES.contains(days)) {
                    return days;
                }
            } catch (NumberFormatException e) {
                // falls through to the default
            }
        }
        return DEFAULT_RANGE;
    }

    /** Everything the page shows for the range, with weeks laid out in {@code zone}. */
    public Overview overview(int rangeDays, ZoneId zone) {
        Instant now = clock.instant();
        Instant from = now.minus(Duration.ofDays(rangeDays));
        Instant previousFrom = from.minus(Duration.ofDays(rangeDays));

        // Only normal accounts: the admin looking at the page is not a user to count.
        long active = users.countActiveBetween(UserRole.USER, from, now);
        long enabled = users.countEnabled(UserRole.USER);
        Kpi created = new Kpi(users.countCreatedBetween(UserRole.USER, from, now),
                users.countCreatedBetween(UserRole.USER, previousFrom, from));
        Conversion conversion = new Conversion(
                tokens.countUsedCreatedBetween(TokenPurpose.INVITATION, from, now),
                tokens.countResolvedCreatedBetween(TokenPurpose.INVITATION, from, now, now));
        long dormant = users.countDormant(UserRole.USER, now.minus(Duration.ofDays(DORMANT_DAYS)));
        Funnel funnel = new Funnel(requests.countCreatedBetween(from, now),
                tokens.countCreatedBetween(TokenPurpose.INVITATION, from, now), created.value(),
                users.countCreatedBetweenWhoSignedIn(UserRole.USER, from, now));

        long openRequests = requests.openCount();
        List<Row> open = requests.latestOpen(ATTENTION_ROWS);
        List<AccountToken> expiring = tokens.findPendingExpiring(TokenPurpose.INVITATION, now,
                now.plus(EXPIRING_SOON));
        List<AccountToken> resets = tokenService.pendingPasswordResets();
        List<Attention> attention = attention(open, expiring, resets);
        long attentionTotal = openRequests + expiring.size() + resets.size();

        return new Overview(rangeDays, active, enabled, created, conversion, dormant, funnel, weeklySignups(now, zone),
                attention, attentionTotal, accounts.latestActivity(RECENT_ACTIVITY), openRequests,
                open.stream().limit(2).map(row -> row.request().getName()).toList());
    }

    private List<Attention> attention(List<Row> open, List<AccountToken> expiring, List<AccountToken> resets) {
        List<Attention> requestRows = new ArrayList<>();
        for (Row row : open) {
            var request = row.request();
            requestRows.add(new Attention(AttentionKind.REQUEST, request.getId(), request.getName(), row.initials(),
                    request.getCreatedAt(), request.getContactChannel() == null ? null
                    : request.getContactChannel().name()));
        }
        List<Attention> invitationRows = new ArrayList<>();
        for (AccountToken invitation : expiring) {
            invitationRows.add(new Attention(AttentionKind.INVITATION_EXPIRING, invitation.getId(),
                    invitation.getLabel(), initials(invitation.getLabel()), invitation.getExpiresAt(), null));
        }
        Map<Long, String> emails = new HashMap<>();
        if (!resets.isEmpty()) {
            users.findAllById(resets.stream().map(AccountToken::getUserId).distinct().toList())
                    .forEach(user -> emails.put(user.getId(), user.getEmail()));
        }
        List<Attention> resetRows = new ArrayList<>();
        for (AccountToken reset : resets) {
            String email = emails.get(reset.getUserId());
            resetRows.add(new Attention(AttentionKind.RESET, reset.getId(), email, initials(email),
                    reset.getExpiresAt(), null));
        }
        return select(requestRows, invitationRows, resetRows);
    }

    /**
     * Picks the {@value #ATTENTION_ROWS} rows to show so no kind starves another: up to 3 requests, then up to 2
     * expiring invitations, then the resets; free slots go to whatever is left (requests first), and the result
     * lists requests, then invitations, then resets.
     */
    static List<Attention> select(List<Attention> requests, List<Attention> invitations, List<Attention> resets) {
        int takeRequests = Math.min(requests.size(), 3);
        int takeInvitations = Math.min(invitations.size(), 2);
        int takeResets = Math.min(resets.size(), ATTENTION_ROWS - takeRequests - takeInvitations);
        int free = ATTENTION_ROWS - takeRequests - takeInvitations - takeResets;
        int moreRequests = Math.min(free, requests.size() - takeRequests);
        takeRequests += moreRequests;
        free -= moreRequests;
        int moreInvitations = Math.min(free, invitations.size() - takeInvitations);
        takeInvitations += moreInvitations;
        free -= moreInvitations;
        takeResets += Math.min(free, resets.size() - takeResets);
        List<Attention> rows = new ArrayList<>(requests.subList(0, takeRequests));
        rows.addAll(invitations.subList(0, takeInvitations));
        rows.addAll(resets.subList(0, takeResets));
        return rows;
    }

    private List<Week> weeklySignups(Instant now, ZoneId zone) {
        LocalDate thisMonday = now.atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        Instant since = thisMonday.minusWeeks(WEEKS - 1L).atStartOfDay(zone).toInstant();
        return bucketWeeks(users.findCreatedAtSince(UserRole.USER, since), thisMonday, zone);
    }

    /**
     * Buckets creation instants into the {@value #WEEKS} Monday-first weeks that end with the week of
     * {@code thisMonday}, by calendar day in {@code zone}; instants outside the window are ignored.
     */
    static List<Week> bucketWeeks(List<Instant> createdAt, LocalDate thisMonday, ZoneId zone) {
        LocalDate first = thisMonday.minusWeeks(WEEKS - 1L);
        int[] counts = new int[WEEKS];
        for (Instant instant : createdAt) {
            long week = ChronoUnit.DAYS.between(first, instant.atZone(zone).toLocalDate());
            if (week >= 0) {
                int index = (int) (week / 7);
                if (index < WEEKS) {
                    counts[index]++;
                }
            }
        }
        List<Week> weeks = new ArrayList<>(WEEKS);
        for (int i = 0; i < WEEKS; i++) {
            weeks.add(new Week(first.plusWeeks(i), counts[i], i == WEEKS - 1));
        }
        return weeks;
    }

    /** First letters of the first two words of a name, note or email ("diego.g@x.com" is "DG"); "?" when blank. */
    static String initials(String text) {
        if (text == null || text.isBlank()) {
            return "?";
        }
        StringBuilder initials = new StringBuilder();
        int words = 0;
        for (String word : text.strip().split("[\\s@._-]+")) {
            if (!word.isEmpty() && words++ < 2) {
                initials.appendCodePoint(Character.toUpperCase(word.codePointAt(0)));
            }
        }
        return initials.isEmpty() ? "?" : initials.toString();
    }
}
